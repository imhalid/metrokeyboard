package com.metrokeyboard.engine.tinyfixen

/** One change English tinyfix would make: [from, to) of the checked text. */
class EnFix(
    val from: Int,
    val to: Int,
    val original: String,
    val replacement: String,
    val kind: Kind,
    val confidence: Double,
) {
    /** SPELLING: the word isn't a word. CONTEXT: a real word that doesn't fit the words around it. */
    enum class Kind { SPELLING, CONTEXT }
}

/**
 * English tinyfix: autocorrect that reads both sides of a word. Spelling mistakes ("recieve") come from the word list
 * and a keyboard-aware edit cost; real words in the wrong place ("form" for "from") from a 2 MB model that reads the
 * words around each word.
 *
 * This package (engine/tinyfixen/) is a Kotlin port of tinyfix by Caleb Fahlgren (github.com/cfahlgren1/tinyfix, MIT)
 * and of its model by paperweight (huggingface.co/paperweight/tinyfix, MIT), kept apart from the Turkish tinyfix-tr
 * engine (engine/tinyfix/), which has another author. See assets/tinyfix-en/NOTICE.txt. The port follows
 * src/index.ts: the same words are checked in the same order, each against the text with the fixes so far made.
 * Not thread-safe.
 */
class EnglishTinyfix(private val fixer: Fixer, private val wrongWord: WrongWordChecker?) {
    /**
     * The fixes for [text], in order, never overlapping.
     * [range]: only words inside it are checked (the rest is still read as context).
     * [skip]: words the caller never wants touched (another language, words the user kept). The words right next to
     * one are left alone too: they would be judged in a sentence the user has just rejected ("to tired" after
     * undoing "too tired" must not turn "tired" into "tried").
     * [knownWord]: words the caller's own dictionary knows: not looked up as misspellings, but still judged against
     * the sentence ("form" is a word, and may still be a wrong one).
     */
    fun check(
        text: String,
        range: IntRange? = null,
        kinds: Set<EnFix.Kind> = setOf(EnFix.Kind.SPELLING, EnFix.Kind.CONTEXT),
        skip: (String) -> Boolean = { false },
        knownWord: (String) -> Boolean = { false },
    ): List<EnFix> {
        val rangeFrom = range?.first ?: 0
        val rangeTo = if (range == null) text.length else range.last + 1
        val wantsSpelling = EnFix.Kind.SPELLING in kinds
        val checker = if (EnFix.Kind.CONTEXT in kinds) wrongWord else null
        val code = codeRanges(text)
        val fixes = ArrayList<EnFix>()
        // the text up to the word being checked with the fixes so far made: a later word is judged against corrected
        // text, as it would be while typing
        var fixedSoFar = ""
        var consumed = 0
        val matches = WORD.findAll(text).toList()
        val skipped = BooleanArray(matches.size) { skip(matches[it].value) }
        for ((index, match) in matches.withIndex()) {
            val original = match.value
            val from = match.range.first
            val to = from + original.length
            if (to <= rangeFrom) continue
            if (from >= rangeTo) break
            if (code.any { (s, e) -> from < e && to > s }) continue
            // a letter of another alphabet next to it (the "ok" in "çok"): not an English word
            if (touchesOtherLetters(text, from, to)) continue
            if (fixer.wasUndone(original) || NOT_PROSE.containsMatchIn(tokenAround(text, from, to))) continue
            if (skipped[index] || skipped.getOrElse(index - 1) { false } || skipped.getOrElse(index + 1) { false }) continue

            val before = (fixedSoFar + text.substring(consumed, from)).takeLast(CONTEXT_BEFORE)
            var correction = if (wantsSpelling) fixer.correct(before, original, knownWord) else null
            if (correction == null && checker != null) {
                val lineEnd = text.indexOf('\n', to)
                val after = text.substring(to, minOf(if (lineEnd == -1) text.length else lineEnd, to + CONTEXT_AFTER))
                correction = checker.check(before, original, after)
            }
            if (correction == null || correction.replacement == original) continue
            fixes += EnFix(
                from, to, original, correction.replacement,
                if (correction.usedContext) EnFix.Kind.CONTEXT else EnFix.Kind.SPELLING,
                correction.confidence.coerceIn(0.0, 1.0),
            )
            fixedSoFar = (fixedSoFar + text.substring(consumed, from)).takeLast(CONTEXT_BEFORE) + correction.replacement
            consumed = to
        }
        return fixes
    }

    /** never change this word again (the user undid a fix, or it is their own word) */
    fun ignore(word: String) = fixer.rememberUndo(word)

    fun unignore(word: String) = fixer.forget(word)

    fun clearIgnored() = fixer.forgetAll()

    /** is [word] a word to the spelling list (or one the user keeps) */
    fun isKnown(word: String) = fixer.isKnown(word)

    val hasModel get() = wrongWord != null

    /** a model setting: "balanced" (default) or "careful" (fewer wrong changes, fewer wrong words fixed) */
    var careful: Boolean
        get() = wrongWord?.settings === WrongWordSettings.CAREFUL
        set(v) { wrongWord?.settings = if (v) WrongWordSettings.CAREFUL else WrongWordSettings.BALANCED }

    companion object {
        /** sure enough to change a misspelled word, with the model helping to choose (as in offlinepage.app) */
        const val SPELLING_MIN_CONFIDENCE = 0.55
        /** the model reads 16 words back, so this is plenty */
        private const val CONTEXT_BEFORE = 600
        private const val CONTEXT_AFTER = 200

        private val WORD = Regex("[A-Za-z']+")
        private val FENCED_CODE = Regex("```[\\s\\S]*?(?:```|$)")
        private val INLINE_CODE = Regex("`[^`\\n]*(?:`|$)", RegexOption.MULTILINE)
        /** parts of a web address, an email, a path, a tag or an identifier: not prose */
        private val NOT_PROSE = Regex("[@/\\\\_#\\d]|\\.\\w")

        private fun codeRanges(text: String): List<Pair<Int, Int>> =
            (FENCED_CODE.findAll(text) + INLINE_CODE.findAll(text)).map { it.range.first to it.range.last + 1 }.toList()

        /** the run of non-space characters around a word: "john@form.com" for the "form" inside it */
        private fun tokenAround(text: String, from: Int, to: Int): String {
            var start = from
            while (start > 0 && !text[start - 1].isWhitespace()) start--
            var end = to
            while (end < text.length && !text[end].isWhitespace()) end++
            return text.substring(start, end)
        }

        private fun touchesOtherLetters(text: String, from: Int, to: Int): Boolean {
            val a = text.getOrNull(from - 1)
            val b = text.getOrNull(to)
            return (a != null && a.isLetter() && a.code > 127) || (b != null && b.isLetter() && b.code > 127)
        }

        /** applies [fixes] (as [check] returns them) to [text] */
        fun apply(text: String, fixes: List<EnFix>): String {
            var result = text
            for (f in fixes.sortedByDescending { it.from }) {
                require(text.substring(f.from, f.to) == f.original) { "fix of \"${f.original}\" at ${f.from} doesn't match the text" }
                result = result.substring(0, f.from) + f.replacement + result.substring(f.to)
            }
            return result
        }

        /**
         * Builds the engine from the files of huggingface.co/paperweight/tinyfix: [words] is words.txt, [onnx] the
         * model (null: spelling only), then its vocabulary and confusions.
         */
        fun load(words: String, onnx: ByteArray?, vocab: String?, confusions: String?, careful: Boolean = false): EnglishTinyfix {
            val list = Fixer.parseWordList(words)
            val trie = WordTrie(list.map { it.word })
            if (onnx == null || vocab == null) return EnglishTinyfix(Fixer(list, trie), null)
            val checker = WrongWordChecker(
                OnnxWrongWordModel.load(onnx),
                vocab.lines().filter { it.isNotEmpty() },
                confusions.orEmpty().lines().filter { it.isNotEmpty() },
                if (careful) WrongWordSettings.CAREFUL else WrongWordSettings.BALANCED,
            )
            val fixer = Fixer(list, trie, checker, FixerWeights(0.5, 0.25, 10.0, SPELLING_MIN_CONFIDENCE))
            return EnglishTinyfix(fixer, checker)
        }
    }
}
