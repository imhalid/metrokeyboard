package com.metrokeyboard.engine

import com.metrokeyboard.engine.tinyfix.KnownMisspellings
import com.metrokeyboard.engine.tinyfix.Lexicon
import com.metrokeyboard.engine.tinyfix.Turkish
import com.metrokeyboard.engine.tinyfix.TurkishAutocorrect
import com.metrokeyboard.engine.tinyfix.TurkishAutocorrect.Fix
import com.metrokeyboard.engine.tinyfix.TurkishAutocorrect.FixKind
import com.metrokeyboard.engine.tinyfix.TurkishAutocorrect.PriorTypo
import com.metrokeyboard.engine.tinyfix.context.ContextScorer
import com.metrokeyboard.engine.tinyfix.morphology.TurkishMorphology
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * The keyboard's side of tinyfix-tr, the Turkish spelling engine (engine/tinyfix/, a Kotlin port of
 * github.com/imhalid/tinyfix-tr): rules for Turkish letters, apostrophes, de/da/ki/mi, joined and
 * split words, known misspellings and typos, a morphological analyser that knows every inflected
 * form, and an optional sentence-context model.
 *
 * The engine and its caches are not thread-safe, so every call goes through one lock. The keyboard
 * calls it from the UI thread (one word at space, ~0.5 ms on a desktop JVM), the suggestion thread,
 * the engine worker (sentence passes with the context model, tens to hundreds of ms on a phone) and
 * the spell checker's binder threads. Callers on the UI thread pass a short [waitMs] and get null
 * when the engine is busy: the keyboard then falls back to its own dictionary for that word.
 */
class Tinyfix(
    private val engine: TurkishAutocorrect,
    private val lexicon: Lexicon,
    private val morphology: TurkishMorphology?,
) {
    /** internal: tests hold it from another thread to stand for a busy engine */
    internal val lock = ReentrantLock()

    /** the sentence-context model; null until loaded (or when turned off) */
    @Volatile var contextModel: ContextScorer? = null
        set(v) {
            withLock(LONG_WAIT) {
                engine.contextScorer = v
                field = v
            }
        }

    /** words added to the ignore list by [ignore], so a reset can take them out again */
    private val ignored = HashSet<String>()

    /** What tinyfix says about the word at the end of a window. */
    class WordResult(
        /** fixes for the word, possibly reaching back into the committed text (a join); sorted, not overlapping */
        val fixes: List<Fix>,
        /** the word is a Turkish word to the morphology (any inflection) or one the user keeps */
        val valid: Boolean,
        /** ranked suggestions when tinyfix flags the word (only with [wordResult] `flags = true`) */
        val suggestions: List<String> = emptyList(),
    )

    private inline fun <T> withLock(waitMs: Long, block: () -> T): T? {
        if (!lock.tryLock(waitMs, TimeUnit.MILLISECONDS)) return null
        try {
            applyIgnoreChanges()
            return block()
        } finally {
            lock.unlock()
        }
    }

    /** ignore-list changes wait here while the engine is busy, so the UI thread never blocks on them */
    private val ignoreChanges = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, Boolean>>()

    private fun applyIgnoreChanges() {
        while (true) {
            val (word, add) = ignoreChanges.poll() ?: return
            if (add) {
                if (!engine.isIgnored(word)) {
                    engine.ignore(word)
                    ignored += word
                }
            } else if (word.isEmpty()) {
                for (w in ignored) engine.unignore(w)
                ignored.clear()
            } else {
                engine.unignore(word)
                ignored.remove(word)
            }
        }
    }

    private fun changeIgnored(word: String, add: Boolean) {
        ignoreChanges += word to add
        // applied now if the engine is free, else by the next call
        withLock(0) {}
    }

    /**
     * The word [wordStart, end) at the end of [window] (the sentence so far, then the word): fixes
     * that end at the end of the window or lie inside the word. Null when the engine stayed busy
     * for [waitMs].
     */
    fun wordResult(window: String, wordStart: Int, sentenceRules: Boolean, flags: Boolean = false, waitMs: Long = SHORT_WAIT): WordResult? =
        withLock(waitMs) {
            val word = window.substring(wordStart)
            val forWord = engine.check(window, wordStart, window.length, kinds(sentenceRules))
                .filter { it.to == window.length || it.from >= wordStart }.mapNotNull { withoutSentenceCap(window, it) }
            val valid = isValidLocked(word)
            // flags without the sentence rules: a sentence-start capital would hide the word's flag
            val suggestions = if (flags && forWord.isEmpty() && !valid) {
                engine.inspect(window, wordStart, window.length, BASE_KINDS).flags.firstOrNull { it.to == window.length }?.suggestions.orEmpty()
            } else emptyList()
            WordResult(forWord, valid, suggestions)
        }

    /** [word] is known to the morphology (or kept by the user); false when the engine is busy */
    fun isValid(word: String, waitMs: Long = SHORT_WAIT): Boolean = withLock(waitMs) { isValidLocked(word) } ?: false

    private fun isValidLocked(word: String): Boolean {
        val w = word.trim()
        if (w.isEmpty()) return false
        if (engine.isIgnored(w)) return true
        val lower = Turkish.lowerTr(w)
        return morphology?.isWord(lower) ?: (lexicon.count(lower) >= KNOWN_COUNT)
    }

    /**
     * The whole-sentence pass: [window] with the context model when one is loaded and [context] is
     * on (else the rules alone, which still see the words on both sides). Waits for the lock.
     */
    fun sentenceFixes(window: String, priorTypos: List<PriorTypo>, sentenceRules: Boolean, context: Boolean): List<Fix> =
        withLock(LONG_WAIT) {
            val useContext = context && engine.hasContext
            engine.check(window, kinds = kinds(sentenceRules), context = useContext, priorTypoOriginals = if (useContext) priorTypos else emptyList())
                .mapNotNull { withoutSentenceCap(window, it) }
        }.orEmpty()

    /**
     * Fixes and flagged words of a text (the spell checker); null when busy. The sentence rules
     * only add names and abbreviations here (see [withoutSentenceCap]).
     */
    fun inspect(text: String, sentenceRules: Boolean, waitMs: Long = LONG_WAIT): TurkishAutocorrect.InspectResult? =
        withLock(waitMs) {
            val base = engine.inspect(text, kinds = BASE_KINDS)
            if (!sentenceRules) return@withLock base
            val taken = base.fixes.map { it.from until it.to } + base.flags.map { it.from until it.to }
            val names = engine.check(text, kinds = WITH_SENTENCE_RULES)
                .filter { it.kind == FixKind.NOKTALAMA && taken.none { r -> it.from <= r.last && r.first < it.to } }
                .mapNotNull { withoutSentenceCap(text, it) }
            TurkishAutocorrect.InspectResult((base.fixes + names).sortedBy { it.from }, base.flags)
        }

    /** [phrase] (dictated) after [before]: the phrase with the fixes that lie inside it */
    fun fixPhrase(before: String, phrase: String, sentenceRules: Boolean, waitMs: Long = SHORT_WAIT): String {
        if (phrase.isBlank()) return phrase
        val window = before + phrase
        val inside = withLock(waitMs) {
            engine.check(window, before.length, window.length, kinds(sentenceRules))
                .filter { it.from >= before.length }.mapNotNull { withoutSentenceCap(window, it) }
        } ?: return phrase
        if (inside.isEmpty()) return phrase
        return TurkishAutocorrect.applyFixes(window, inside).substring(before.length)
    }

    /** a word or span the user wants left alone: never corrected or flagged again (until [unignore]); never blocks */
    fun ignore(word: String) {
        if (word.isNotBlank()) changeIgnored(word, true)
    }

    fun unignore(word: String) {
        if (word.isNotBlank()) changeIgnored(word, false)
    }

    /** forgets every [ignore]d word (the personal dictionary was cleared) */
    fun clearIgnored() = changeIgnored("", false)

    /**
     * Sentence rules capitalise the first word of the text (also inside another fix: "herkez" ->
     * "Herkes"). The keyboard's own sentence caps decide that (they follow the field and the
     * user's setting), so the capital is taken out again; names and abbreviations keep theirs
     * ("ankaraya" -> "Ankara'ya", "nato" -> "NATO"). Null when nothing else is left of the fix.
     * Call with the lock held (the lexicon caches lookups).
     */
    private fun withoutSentenceCap(window: String, fix: Fix): Fix? {
        val o = fix.original
        val r = fix.replacement
        if (o.isEmpty() || r.isEmpty() || !o[0].isLowerCase() || !r[0].isUpperCase()) return fix
        if (window.substring(0, fix.from).any { !it.isWhitespace() && it !in OPENING }) return fix
        val end = r.indexOfFirst { !it.isLetter() }.let { if (it < 0) r.length else it }
        val first = r.substring(0, end)
        if (Turkish.isAllUpper(first) || lexicon.capitalShare(Turkish.lowerTr(first)) >= NAME_SHARE) return fix
        val lowered = Turkish.lowerTr(r.substring(0, 1)) + r.substring(1)
        return if (lowered == o) null else fix.copy(replacement = lowered)
    }

    companion object {
        /** UI-thread callers wait at most this long for the lock */
        const val SHORT_WAIT = 20L
        /** background callers */
        const val LONG_WAIT = 5_000L
        /** without a morphology, a word this common in the lexicon counts as known */
        private const val KNOWN_COUNT = 50.0
        private const val OPENING = "\"'“‘«(["
        /** a word written with a capital this often is a name */
        private const val NAME_SHARE = 0.5

        private val BASE_KINDS = setOf(FixKind.TURKCE_KARAKTER, FixKind.KESME, FixKind.BITISIK_AYRI, FixKind.YAZIM)
        private val WITH_SENTENCE_RULES = BASE_KINDS + FixKind.NOKTALAMA

        /** contractions are never offered; sentence rules (names, abbreviations, punctuation) when asked for */
        fun kinds(sentenceRules: Boolean) = if (sentenceRules) WITH_SENTENCE_RULES else BASE_KINDS

        fun load(lexicon: ByteBuffer, morphology: ByteBuffer, knownTsv: String): Tinyfix {
            val lex = Lexicon.fromBinary(lexicon)
            val morph = TurkishMorphology.fromBinary(morphology)
            return Tinyfix(TurkishAutocorrect(lex, KnownMisspellings.fromTsv(knownTsv), morph), lex, morph)
        }

        private val URL_LIKE = Regex("""(?i)(://|^www\.|@|\p{L}[./_#\\]\p{L}|\d)""")

        /**
         * A run of non-blank characters that is (part of) an address, handle, path or code: never
         * corrected, whatever the word inside looks like.
         */
        fun isCodeLike(token: String): Boolean = token.contains('`') || URL_LIKE.containsMatchIn(token)
    }
}
