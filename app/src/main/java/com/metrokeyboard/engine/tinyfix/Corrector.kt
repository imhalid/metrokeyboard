package com.metrokeyboard.engine.tinyfix

import com.metrokeyboard.engine.tinyfix.Turkish.ALPHABET
import com.metrokeyboard.engine.tinyfix.Turkish.areNearKeys
import com.metrokeyboard.engine.tinyfix.Turkish.hasTurkishMarks
import com.metrokeyboard.engine.tinyfix.Turkish.isAllUpper
import com.metrokeyboard.engine.tinyfix.Turkish.isUpperInitial
import com.metrokeyboard.engine.tinyfix.Turkish.lowerTr
import com.metrokeyboard.engine.tinyfix.Turkish.markVariants
import com.metrokeyboard.engine.tinyfix.Turkish.matchCase
import com.metrokeyboard.engine.tinyfix.Turkish.stripMarksIn
import com.metrokeyboard.engine.tinyfix.Turkish.upperTr
import com.metrokeyboard.engine.tinyfix.context.ContextCounts
import com.metrokeyboard.engine.tinyfix.context.ContextFeatures
import com.metrokeyboard.engine.tinyfix.context.ContextKind
import com.metrokeyboard.engine.tinyfix.context.ContextQuery
import com.metrokeyboard.engine.tinyfix.context.ContextScorer
import com.metrokeyboard.engine.tinyfix.context.NameCandidateMeta
import com.metrokeyboard.engine.tinyfix.context.TypoCandidateMeta
import com.metrokeyboard.engine.tinyfix.morphology.FuzzyCost
import com.metrokeyboard.engine.tinyfix.morphology.FuzzyMorphCandidate
import com.metrokeyboard.engine.tinyfix.morphology.MorphAnalysis
import com.metrokeyboard.engine.tinyfix.morphology.TurkishMorphology
import com.metrokeyboard.engine.tinyfix.rules.ProperNames
import com.metrokeyboard.engine.tinyfix.rules.TurkishRules
import com.metrokeyboard.engine.tinyfix.rules.TurkishRules.ALSO
import com.metrokeyboard.engine.tinyfix.rules.TurkishRules.FINITE
import com.metrokeyboard.engine.tinyfix.rules.TurkishRules.QUESTION
import com.metrokeyboard.engine.tinyfix.rules.TurkishRules.followsHarmony
import com.metrokeyboard.engine.tinyfix.rules.TurkishRules.isVoicelessFinal
import com.metrokeyboard.engine.tinyfix.rules.TurkishRules.sameHighVowels

/**
 * Tells whether a lowercase form is a real Turkish word (corrector.ts WordValidator). Optional TS methods return
 * null here when not supported. [TurkishMorphology] is wrapped by [MorphologyValidator].
 */
interface WordValidator {
    fun isWord(form: String): Boolean
    fun analyze(form: String): List<MorphAnalysis>? = null
    fun priorCount(form: String): Double? = null
    /** TS `morphology.priorCount` present. */
    val supportsPriorCount: Boolean get() = false
    /** TS `morphology.fuzzySearch` present. */
    val supportsFuzzySearch: Boolean get() = false
    fun fuzzySearch(form: String, maxEdits: Int, maxResults: Int): List<FuzzyMorphCandidate> = emptyList()
}

class MorphologyValidator(val morphology: TurkishMorphology) : WordValidator {
    override fun isWord(form: String): Boolean = morphology.isWord(form)
    override fun analyze(form: String): List<MorphAnalysis> = morphology.analyze(form)
    override fun priorCount(form: String): Double = morphology.priorCount(form)
    override val supportsPriorCount: Boolean get() = true
    override val supportsFuzzySearch: Boolean get() = true
    override fun fuzzySearch(form: String, maxEdits: Int, maxResults: Int): List<FuzzyMorphCandidate> =
        morphology.fuzzySearch(form, maxEdits, maxResults)
}

/** A token of the text: a word ([isWord]: starts with a letter), a whitespace run or one other character. */
data class Token(val text: String, val start: Int, val end: Int, val isWord: Boolean)

/** What the corrector knows about where a word sits (corrector.ts WordContext). */
class WordContext(
    val atSentenceStart: Boolean,
    /** The rest of the text uses Turkish letters, so the writer has them on the keyboard. */
    val textHasMarks: Boolean,
    /** A question mark comes later in the same sentence. */
    val questionAhead: Boolean,
    /** Lowercased previous word when separated by a single space (its corrected form if changed). */
    val prevWord: String? = null,
    val prevIsName: Boolean? = null,
    val prevCapitalized: Boolean? = null,
    val nextIsolated: Boolean? = null,
    val sentenceHasAsciiTurkish: Boolean? = null,
)

/** Why an untouched word was flagged: rejected by morphology and unseen, or very rare next to a much stronger word. */
enum class FlagReason(val id: String) { INVALID("invalid"), RARE("rare") }

/** A suspicious word left untouched by auto-fix, with up to 5 ranked suggestions (corrector.ts SpellFlag). */
class SpellFlag(val start: Int, val end: Int, val original: String, val suggestions: List<String>, val reason: FlagReason)

/** Options of correct()/inspect() (corrector.ts CorrectOptions). */
class CorrectOptions(
    /** [start, end) ranges whose Turkish letters were put there by autocorrect, not typed by the user. */
    val autoMarked: List<IntArray> = emptyList(),
    /** Spans an earlier core pass rewrote as typos, with what was typed (`original`); used by the context pass only. */
    val priorTypoOriginals: List<Correction> = emptyList(),
)

/** The decision of [Corrector.check] for one word. */
class WordFix(val replacement: String, val kind: CandidateKind, val margin: Double, val joinsNext: Boolean)

class CorrectResult(val text: String, val corrections: List<Correction>, val flags: List<SpellFlag> = emptyList())

/** A typo/marks candidate for the context pass (corrector.ts typoCandidatesFor). */
class TypoCandidate(
    val text: String,
    val kind: CandidateKind,
    val margin: Double,
    val threshold: Double,
    val slipCost: Double,
    val isMarkVariant: Boolean,
)

/**
 * Port of tinyfix-tr src/corrector.ts, synchronous core path: correct(), inspect()'s corrections, runCorePass,
 * check(), candidates() and the split/apostrophe/join/known rules. Not thread-safe (lexicon/morphology caches).
 *
 * Also inspect()'s flags (detectFlag / rankedSuggestionsFor) and the context-model pass (correctAsync / inspectAsync
 * as the synchronous [correctWithContext] / [inspectWithContext]: runAsyncPass, contestedSpans, name pass).
 */
class Corrector(
    private val lexicon: Lexicon,
    var settings: Settings = Settings.CAREFUL,
    private val known: KnownMisspellings? = null,
    private val morphology: WordValidator? = null,
) {
    constructor(lexicon: Lexicon, settings: Settings, known: KnownMisspellings?, morphology: TurkishMorphology) :
        this(lexicon, settings, known, MorphologyValidator(morphology) as WordValidator)

    private class Candidate(
        val text: String,
        val kind: CandidateKind,
        val score: Double,
        val base: Double,
        val joinsNext: Boolean,
        var threshold: Double? = null,
        val slipCost: Double? = null,
    ) {
        val margin: Double get() = score - base
    }

    /** corrector.ts `found` map + `add` closure of candidates(). */
    private inner class Found(private val word: String, private val typedScore: Double) {
        val map = LinkedHashMap<String, Candidate>()

        private fun bar(kind: CandidateKind, threshold: Double?): Double = threshold ?: settings.threshold[kind]

        fun add(text: String, kind: CandidateKind, score: Double, base: Double = typedScore, threshold: Double? = null, slipCost: Double? = null) {
            if (!score.isFinite() || !base.isFinite() || text == word) return
            val existing = map[text]
            val sameKind = existing?.kind == kind
            if (existing == null || score - base > existing.margin) {
                val keepBar = sameKind && existing != null && bar(existing.kind, existing.threshold) < bar(kind, threshold)
                map[text] = Candidate(text, kind, score, base, false, if (keepBar) existing!!.threshold else threshold, slipCost)
            } else if (sameKind && bar(kind, threshold) < bar(existing.kind, existing.threshold)) {
                existing.threshold = threshold
            }
        }
    }

    /** A word the lexicon has rarely or never seen, but that Turkish suffix rules accept ("getirsek", "kitabımı"). */
    private fun isRealWord(word: String): Boolean = morphology?.isWord(word) ?: false

    private fun hasFrontLocative(stem: String): Boolean =
        (isRealWord(stem + "de") && isRealWord(stem + "den")) || (isRealWord(stem + "te") && isRealWord(stem + "ten"))

    private fun hasBackLocative(stem: String): Boolean =
        (isRealWord(stem + "da") && isRealWord(stem + "dan")) || (isRealWord(stem + "ta") && isRealWord(stem + "tan"))

    private fun isDerivedLanguageStem(stem: String): Boolean {
        if (stem.length < 5 || !CA_END.containsMatchIn(stem)) return false
        val analyses = morphology?.analyze(stem)
        if (analyses.isNullOrEmpty()) return false
        return analyses.any { analysis ->
            analysis.morphemes.contains("Equ") && analysis.stem != stem && lexicon.capitalShare(analysis.stem) >= 0.45
        }
    }

    private fun isBlockedApostropheStem(stem: String, allowPlaceHead: Boolean = false): Boolean {
        if (morphology != null) {
            if (TurkishRules.hasBlockedApostropheStem(stem, true, allowPlaceHead)) return true
            return isDerivedLanguageStem(stem)
        }
        return TurkishRules.hasBlockedApostropheStem(stem, false, allowPlaceHead)
    }

    private fun isBareNominalRoot(word: String): Boolean {
        val analyses = morphology?.analyze(word)
        if (analyses.isNullOrEmpty()) return false
        return analyses.any { a ->
            (a.pos == "Noun" || a.pos == "Adj" || a.pos == "Adv") &&
                (a.morphemes.isEmpty() || (a.morphemes.size == 1 && a.morphemes[0] == "A3sg"))
        }
    }

    private fun isVerbFormOf(word: String, auxStem: String): Boolean {
        val analyses = morphology?.analyze(word)
        if (analyses.isNullOrEmpty()) return false
        return analyses.any { a -> a.pos == "Verb" && a.stem == auxStem }
    }

    private fun isFiniteVerb(word: String): Boolean {
        val analyses = morphology?.analyze(word)
        if (analyses.isNullOrEmpty()) return false
        return analyses.any { a ->
            a.pos == "Verb" && a.morphemes.any { it in FINITE_VERB_MORPHEMES } && !a.morphemes.any { it in NON_FINITE_DERIVATIONS }
        }
    }

    private fun isInflectedApostropheStem(stem: String): Boolean {
        val analyses = morphology?.analyze(stem)
        if (analyses.isNullOrEmpty()) return false
        val hasBareRoot = analyses.any { it.morphemes.isEmpty() || (it.morphemes.size == 1 && it.morphemes[0] == "A3sg") }
        if (hasBareRoot) return false
        return analyses.all { analysis ->
            if (analysis.morphemes.any { it in BLOCKED_STEM_MORPHEMES }) true
            else analysis.stem != stem && lexicon.capitalShare(analysis.stem) >= 0.45
        }
    }

    private fun isSafeUnseenMarkVariant(word: String, candidate: String, context: WordContext): Boolean {
        val analyses = morphology?.analyze(candidate) ?: return true
        if (analyses.isEmpty()) return false
        var hasNewConsonantMark = false
        for (i in candidate.indices) {
            val ch = candidate[i]
            if (ch != word.getOrNull(i) && (ch == 'ç' || ch == 'ğ' || ch == 'ş')) {
                hasNewConsonantMark = true
                break
            }
        }
        return analyses.any { analysis ->
            if (analysis.morphemes.contains("Zero") && analysis.morphemes.any { it in NOMINAL_PERSONAL_AGREEMENT }) {
                return@any false
            }
            val lemma = if (analysis.pos == "Verb") analysis.stem + (if (followsHarmony(analysis.stem, "a")) "mak" else "mek") else analysis.stem
            if (lexicon.count(lemma) < 5 || lexicon.capitalShare(lemma) >= 0.5) return@any false
            val stemChanged = jsSlice(word, 0, analysis.stem.length) != jsSlice(candidate, 0, analysis.stem.length)
            if (context.textHasMarks && analysis.pos != "Verb" && !stemChanged && !hasNewConsonantMark) return@any false
            true
        }
    }

    private fun withSentenceRules(
        text: String,
        corrections: List<Correction>,
        collectAmbig: MutableList<AmbigCandidateQuery>? = null,
        preDecidedAmbig: Map<Int, String>? = null,
    ): List<Correction> {
        val disambiguateAmbig: ((AmbigCandidateQuery) -> String?)? =
            if (preDecidedAmbig != null) { q -> preDecidedAmbig[q.start] } else null
        return SentenceRules.applySentenceRules(
            text,
            corrections,
            { lower -> isRealWord(lower) || lexicon.exactCount(lower) >= 20 },
            { lower, common -> known?.nameFor(lower, if (common) 1500.0 else 0.0) },
            { lower -> morphology?.analyze(lower)?.map { lowerTr(it.stem) } },
            SentenceResources(
                known = known,
                capitalShare = { lexicon.capitalShare(it) },
                count = { lexicon.count(it) },
                pair = { a, b -> lexicon.pair(a, b) },
                isMorphWord = { isRealWord(it) },
                disambiguateAmbig = disambiguateAmbig,
                collectAmbig = collectAmbig,
            ),
        )
    }

    private fun isLowercaseProperForSentence(word: String, typed: String, context: WordContext): Boolean {
        val known = known
        if (!settings.sentenceCase || known == null || !known.hasProperData) return false
        if (typed != word || word.contains('\'')) return false
        val prevWord = context.prevWord
        if (!prevWord.isNullOrEmpty() && !ProperNames.splitHonorific(word)?.suffix.isNullOrEmpty()) {
            if (known.nameEntry(prevWord) != null || known.givenNameFor(prevWord) != null ||
                known.ambigNameFor(prevWord) != null || context.prevCapitalized == true
            ) {
                return true
            }
        }
        if (!isRealWord(word)) {
            if (word.length >= 4) {
                for (cut in minOf(word.length - 1, 8) downTo 2) {
                    val base = word.substring(0, cut)
                    val suf = word.substring(cut)
                    if (known.acronymFor(base) != null && ProperNames.isPhonologicallyValidProperSuffix(base, suf, acronym = true)) {
                        return true
                    }
                }
            }
            for (cut in word.length - 1 downTo 3) {
                val base = word.substring(0, cut)
                val suf = word.substring(cut)
                if (!ProperNames.PROPER_INFLECTIONAL_SUFFIX_RE.containsMatchIn(suf)) continue
                if ((known.nameEntry(base) != null || known.givenNameFor(base) != null || known.ambigNameFor(base) != null) &&
                    ProperNames.isPhonologicallyValidProperSuffix(base, suf)
                ) {
                    return true
                }
            }
            if (context.prevWord == "ince" && word.startsWith("memed")) return true
        }
        return false
    }

    /** Returns the corrected text and the list of changes made. */
    fun correct(text: String, options: CorrectOptions = CorrectOptions()): CorrectResult {
        val result = runCorePass(text, options, false)
        return CorrectResult(result.text, result.corrections)
    }

    /** Like correct(), plus flags for suspicious untouched words with up to 5 ranked suggestions. */
    fun inspect(text: String, options: CorrectOptions = CorrectOptions()): CorrectResult = runCorePass(text, options, true)

    /**
     * Like [correct], but contested real-word ambiguities ("bende" / "ben de", "oldu" / "öldü", "sevgimi" / "sevgi mi")
     * and ambiguous/contested typo candidates ("yllar" -> "yıllar"/"yollar", "hber" -> "her"/"haber") are scored in
     * sentence context by [scorer] (corrector.ts correctAsync, synchronous here: one to two batched scorer calls).
     */
    fun correctWithContext(text: String, scorer: ContextScorer, options: CorrectOptions = CorrectOptions()): CorrectResult {
        val result = runContextPass(text, scorer, options, false)
        return CorrectResult(result.text, result.corrections)
    }

    /** Like [inspect], using [scorer] both to resolve ambiguities and to re-rank flag suggestions (inspectAsync). */
    fun inspectWithContext(text: String, scorer: ContextScorer, options: CorrectOptions = CorrectOptions()): CorrectResult =
        runContextPass(text, scorer, options, true)

    private fun runCorePass(text: String, options: CorrectOptions, collectFlags: Boolean): CorrectResult {
        val tokens = tokenize(text)
        val corrections = ArrayList<Correction>()
        val flags = ArrayList<SpellFlag>()
        val evidence = stripMarksIn(text, options.autoMarked)
        val textHasMarks = hasTurkishMarks(evidence)
        val (asciiTyped, sentenceOf) = asciiEvidence(tokenize(evidence))
        var atSentenceStart = true
        var prevWord: String? = null
        var prevIsName = false
        var prevCapitalized = false
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            if (!token.isWord) {
                if (token.text in SENTENCE_END || token.text.contains('\n')) atSentenceStart = true
                else if (DIGIT.containsMatchIn(token.text)) atSentenceStart = false
                if (token.text != " ") {
                    prevWord = null
                    prevIsName = false
                    prevCapitalized = false
                }
                index++
                continue
            }
            val next = nextWord(tokens, index)
            val sameSentenceAscii = asciiTyped.any { other -> other != index && sentenceOf[other] == sentenceOf[index] }
            val sentenceHasAsciiTurkish = !textHasMarks && sameSentenceAscii
            val context = WordContext(
                atSentenceStart = atSentenceStart,
                textHasMarks = textHasMarks &&
                    hasTurkishMarks(evidence.substring(0, token.start) + evidence.substring(token.end)) &&
                    !sameSentenceAscii,
                questionAhead = questionAhead(tokens, index),
                prevWord = prevWord,
                prevIsName = prevIsName,
                prevCapitalized = prevCapitalized,
                nextIsolated = if (next != null) isIsolated(tokens, next.second) else false,
                sentenceHasAsciiTurkish = sentenceHasAsciiTurkish,
            )
            atSentenceStart = false
            if (!isIsolated(tokens, index)) {
                prevWord = null
                prevIsName = false
                prevCapitalized = false
                index++
                continue
            }
            val fix = check(token.text, context, next?.first?.text)
            if (fix == null) {
                if (collectFlags) {
                    val flag = detectFlag(token, context, next?.first?.text)
                    if (flag != null) flags.add(flag)
                }
                prevWord = lowerTr(token.text)
                prevIsName = !context.atSentenceStart && isUpperInitial(token.text)
                prevCapitalized = isUpperInitial(token.text)
                index++
                continue
            }
            val end = if (fix.joinsNext && next != null) next.first.end else token.end
            corrections.add(Correction(token.start, end, text.substring(token.start, end), fix.replacement, fix.kind, fix.margin))
            val trailing = lastSpaceWord(fix.replacement)
            prevWord = lowerTr(trailing)
            prevIsName = !(context.atSentenceStart && !fix.replacement.contains(' ')) && isUpperInitial(trailing)
            prevCapitalized = isUpperInitial(trailing)
            if (fix.joinsNext && next != null) index = next.second
            index++
        }
        val finalCorrections = if (settings.sentenceCase) withSentenceRules(text, corrections) else corrections
        val output = StringBuilder()
        var cursor = 0
        for (correction in finalCorrections) {
            output.append(text, cursor, correction.start).append(correction.replacement)
            cursor = correction.end
        }
        output.append(text, cursor, text.length)
        return CorrectResult(output.toString(), finalCorrections, flags)
    }

    // ------------------------------------------------------------------------------------------------ context pass

    private enum class Direction { MARKS, SPLIT, JOIN, TYPO }

    private enum class TypoMode { OVERRIDE, AMBIGUOUS, RESCUE }

    /** A place where the typed span and other readings compete, for the context model (runAsyncPass `pending`). */
    private class PendingOption(
        val start: Int,
        val end: Int,
        val typed: String,
        /** Text currently in text[start, end) (differs from [typed] only for priorTypoOriginals). */
        val surfaceOriginal: String,
        val alternatives: List<String>,
        val kind: ContextKind,
        val direction: Direction,
        val asciiContext: Boolean,
        val typedHasMarks: Boolean,
        val typoMode: TypoMode? = null,
        val coreReplacement: String? = null,
        val typoMeta: List<TypoCandidateMeta>? = null,
    ) {
        fun overlaps(c: Correction): Boolean = start < c.end && c.start < end
    }

    private val lexiconCounts = object : ContextCounts {
        override fun count(form: String): Double = lexicon.count(form)
        override fun pair(first: String, second: String): Double = lexicon.pair(first, second)
    }

    /**
     * Flag re-ranking exposes the morphological generative prior for unseen/rare valid candidates ("düzenlemiyor") so
     * corpus sparsity doesn't bias feature slots 0..2 (runAsyncPass priorAwareLexicon).
     */
    private val priorAwareCounts = object : ContextCounts {
        override fun count(form: String): Double {
            val raw = lexicon.count(form)
            if (raw >= 20 || form.contains('\'') || !isRealWord(form)) return raw
            return maxOf(raw, Js.round(effectiveCount(form, false)))
        }

        override fun pair(first: String, second: String): Double = lexicon.pair(first, second)
    }

    private val isWordFn: ((String) -> Boolean)? = morphology?.let { m -> { form: String -> m.isWord(form) } }
    private val analyzeFn: ((String) -> List<MorphAnalysis>?)? = morphology?.let { m -> { form: String -> m.analyze(form) } }

    private fun features(
        candidates: List<String>,
        kind: ContextKind,
        asciiContext: Boolean,
        counts: ContextCounts = lexiconCounts,
        typoMeta: List<TypoCandidateMeta>? = null,
        nameMeta: List<NameCandidateMeta>? = null,
    ): List<DoubleArray> = ContextFeatures.build(candidates, kind, asciiContext, counts, isWordFn, analyzeFn, typoMeta, nameMeta)

    /**
     * Left/right context of [spanStart, spanEnd) with the given fixes applied, so ASCII/multi-typo sentences give the
     * context model clean neighbours (runAsyncPass contextSlice / finalContextSlice).
     */
    private fun contextSlice(text: String, fixes: List<Correction>, spanStart: Int, spanEnd: Int): Pair<String, String> {
        val leftFrom = maxOf(0, spanStart - 180)
        val rightTo = minOf(text.length, spanEnd + 150)
        if (fixes.isEmpty()) return Pair(text.substring(leftFrom, spanStart), text.substring(spanEnd, rightTo))
        val left = StringBuilder()
        var cur = leftFrom
        for (d in fixes) {
            if (d.end <= leftFrom) continue
            if (d.start >= spanStart) break
            if (d.start < cur || d.end > spanStart) continue
            left.append(text, cur, d.start).append(d.replacement)
            cur = d.end
        }
        left.append(text, cur, spanStart)
        val right = StringBuilder()
        cur = spanEnd
        for (d in fixes) {
            if (d.end <= spanEnd) continue
            if (d.start >= rightTo) break
            if (d.start < cur || d.end > rightTo) continue
            right.append(text, cur, d.start).append(d.replacement)
            cur = d.end
        }
        right.append(text, cur, rightTo)
        return Pair(left.toString(), right.toString())
    }

    private fun overlaps(a: Correction, b: Correction): Boolean = a.start < b.end && b.start < a.end

    /** corrector.ts runAsyncPass. Always makes the same scorer calls as TypeScript (also with no queries). */
    private fun runContextPass(text: String, scorer: ContextScorer, options: CorrectOptions, collectFlags: Boolean): CorrectResult {
        val tokens = tokenize(text)
        val evidence = stripMarksIn(text, options.autoMarked)
        val textHasMarks = hasTurkishMarks(evidence)
        val (asciiTyped, sentenceOf) = asciiEvidence(tokenize(evidence))
        val priorTypoByStart = LinkedHashMap<Int, Correction>()
        for (item in options.priorTypoOriginals) priorTypoByStart[item.start] = item
        val decided = ArrayList<Correction>()
        val pending = ArrayList<PendingOption>()
        var atSentenceStart = true
        var prevWord: String? = null
        var prevIsName = false
        var prevCapitalized = false
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            if (!token.isWord) {
                if (token.text in SENTENCE_END || token.text.contains('\n')) atSentenceStart = true
                else if (DIGIT.containsMatchIn(token.text)) atSentenceStart = false
                if (token.text != " ") {
                    prevWord = null
                    prevIsName = false
                    prevCapitalized = false
                }
                index++
                continue
            }
            val next = nextWord(tokens, index)
            val context = wordContext(text, evidence, textHasMarks, asciiTyped, sentenceOf, tokens, index, next,
                atSentenceStart, prevWord, prevIsName, prevCapitalized)
            atSentenceStart = false
            if (!isIsolated(tokens, index)) {
                prevWord = null
                prevIsName = false
                prevCapitalized = false
                index++
                continue
            }
            pending.addAll(contestedSpans(token, next?.first, context))
            val fix = check(token.text, context, next?.first?.text)
            val asciiContext = !context.textHasMarks || context.sentenceHasAsciiTurkish == true

            // Re-evaluate a word previously rewritten as a typo during live typing (pause-pass override).
            val priorTypo = priorTypoByStart[token.start]
            if (priorTypo != null && priorTypo.end == token.end && fix == null) {
                val typoCands = typoCandidatesFor(priorTypo.original, context, next?.first?.text, 7)
                if (typoCands.size >= 2) {
                    val alts = typoCands.map { c ->
                        if (c.kind == CandidateKind.TYPO) matchCase(priorTypo.original, c.text) else keepCase(priorTypo.original, c.text)
                    }
                    if (alts.any { alt -> lowerTr(alt) == lowerTr(token.text) }) {
                        pending.add(PendingOption(token.start, token.end, priorTypo.original, token.text, alts, ContextKind.TYPO,
                            Direction.TYPO, asciiContext, hasTurkishMarks(priorTypo.original), TypoMode.OVERRIDE, token.text,
                            typoMetaOf(typoCands)))
                    }
                }
            }

            // Contested or rescued typo candidates for invalid/rare words.
            val typoCands = typoCandidatesFor(token.text, context, next?.first?.text, 7)
            if (typoCands.isNotEmpty()) {
                val word = lowerTr(token.text)
                val typedCount = lexicon.count(word)
                val alts = typoCands.map { c -> if (c.kind == CandidateKind.TYPO) matchCase(token.text, c.text) else keepCase(token.text, c.text) }
                val meta = typoMetaOf(typoCands)
                if (fix != null && !fix.joinsNext && typoCands.size >= 2 && fix.kind == CandidateKind.TYPO &&
                    alts.any { alt -> lowerTr(alt) == lowerTr(fix.replacement) }
                ) {
                    pending.add(PendingOption(token.start, token.end, token.text, token.text, alts, ContextKind.TYPO, Direction.TYPO,
                        asciiContext, hasTurkishMarks(word), TypoMode.OVERRIDE, fix.replacement, meta))
                } else if (fix == null) {
                    val top = typoCands[0]
                    if (typoCands.size >= 2 && (top.margin >= top.threshold || (typedCount == 0.0 && top.margin >= 0))) {
                        pending.add(PendingOption(token.start, token.end, token.text, token.text, alts, ContextKind.TYPO, Direction.TYPO,
                            asciiContext, hasTurkishMarks(word), TypoMode.AMBIGUOUS, null, meta))
                    } else if (typedCount == 0.0 && token.text == word && top.margin >= -0.5) {
                        pending.add(PendingOption(token.start, token.end, token.text, token.text, alts, ContextKind.TYPO, Direction.TYPO,
                            asciiContext, hasTurkishMarks(word), TypoMode.RESCUE, null, meta))
                    }
                }
            }

            if (fix == null) {
                prevWord = lowerTr(token.text)
                prevIsName = !context.atSentenceStart && isUpperInitial(token.text)
                prevCapitalized = isUpperInitial(token.text)
                index++
                continue
            }
            val end = if (fix.joinsNext && next != null) next.first.end else token.end
            decided.add(Correction(token.start, end, text.substring(token.start, end), fix.replacement, fix.kind, fix.margin))
            val trailing = lastSpaceWord(fix.replacement)
            prevWord = lowerTr(trailing)
            prevIsName = !(context.atSentenceStart && !fix.replacement.contains(' ')) && isUpperInitial(trailing)
            prevCapitalized = isUpperInitial(trailing)
            if (fix.joinsNext && next != null) index = next.second
            index++
        }

        val scores = scorer.score(pending.map { option ->
            val candidates = listOf(option.typed) + option.alternatives
            val (left, right) = contextSlice(text, decided, option.start, option.end)
            ContextQuery(left, right, candidates, features(candidates, option.kind, option.asciiContext, typoMeta = option.typoMeta))
        })

        val typoOverrideBar = settings.contextTypoOverride ?: 2.5
        val typoAmbigGap = settings.contextTypoAmbigGap ?: 1.5
        val typoAmbigVsTyped = settings.contextTypoAmbigVsTyped ?: 2.5
        val typoRescueBar = settings.contextTypoRescue ?: 4.5

        // 1. Keep core fixes, allowing (a) contextVeto on count-based join/split, and (b) a high-confidence context
        //    switch between competing valid typo candidates ("hber": core "her" -> context "haber").
        val kept = ArrayList<Correction>()
        for (fix in decided) {
            if (fix.kind == CandidateKind.JOIN || fix.kind == CandidateKind.SPLIT) {
                val idx = pending.indexOfFirst { option ->
                    option.kind != ContextKind.TYPO && option.start == fix.start && option.end == fix.end &&
                        option.alternatives.any { alt -> lowerTr(alt) == lowerTr(fix.replacement) }
                }
                if (idx != -1) {
                    val row = scores[idx]
                    val option = pending[idx]
                    val alternative = option.alternatives.indexOfFirst { alt -> lowerTr(alt) == lowerTr(fix.replacement) }
                    if (row[alternative + 1] - row[0] <= -settings.contextVeto) continue
                }
                kept.add(fix)
                continue
            }
            val overrideIdx = pending.indexOfFirst { option ->
                option.kind == ContextKind.TYPO && option.typoMode == TypoMode.OVERRIDE && option.start == fix.start && option.end == fix.end
            }
            if (overrideIdx != -1) {
                val option = pending[overrideIdx]
                val row = scores[overrideIdx]
                val coreAltIdx = option.alternatives.indexOfFirst { alt -> lowerTr(alt) == lowerTr(fix.replacement) }
                if (coreAltIdx != -1) {
                    var bestAlt = coreAltIdx
                    for (i in option.alternatives.indices) if (row[i + 1] > row[bestAlt + 1]) bestAlt = i
                    val delta = row[bestAlt + 1] - row[coreAltIdx + 1]
                    if (bestAlt != coreAltIdx && delta >= typoOverrideBar) {
                        kept.add(Correction(fix.start, fix.end, fix.original, option.alternatives[bestAlt], CandidateKind.CONTEXT, delta))
                        continue
                    }
                }
            }
            kept.add(fix)
        }

        // 2. Where no core fix touches a span (or for priorTypoOriginals in pause-pass), apply confident context decisions.
        val offsets = settings.contextOffsets
        fun thresholdFor(option: PendingOption): Double {
            val base = settings.threshold.context
            if (offsets == null) return base
            if (option.kind == ContextKind.MARKS) {
                if (option.asciiContext) return base + (offsets.marksAscii ?: 0.0)
                return base + (if (option.typedHasMarks) offsets.marksMarkedOnMarked ?: 3.0 else offsets.marksMarked ?: 1.5)
            }
            val split = option.direction == Direction.SPLIT
            if (option.kind == ContextKind.DE_DA) return base + (if (split) offsets.deDaSplit ?: 0.0 else offsets.deDaJoin ?: 0.0)
            if (option.kind == ContextKind.KI) return base + (if (split) offsets.kiSplit ?: 0.0 else offsets.kiJoin ?: 0.0)
            return base + (if (split) offsets.miSplit ?: 0.0 else offsets.miJoin ?: 0.0)
        }
        val judged = ArrayList<Correction>()
        pending.forEachIndexed { idx, option ->
            if (decided.any { fix -> option.overlaps(fix) }) return@forEachIndexed
            val row = scores[idx]
            if (option.kind == ContextKind.TYPO) {
                if (option.typoMode == TypoMode.OVERRIDE && option.coreReplacement != null) {
                    // Pause-pass override for a priorTypoOriginals span not touched in this pass.
                    val coreAltIdx = option.alternatives.indexOfFirst { alt -> lowerTr(alt) == lowerTr(option.coreReplacement) }
                    if (coreAltIdx == -1) return@forEachIndexed
                    var bestAlt = coreAltIdx
                    for (i in option.alternatives.indices) if (row[i + 1] > row[bestAlt + 1]) bestAlt = i
                    val delta = row[bestAlt + 1] - row[coreAltIdx + 1]
                    if (bestAlt != coreAltIdx && delta >= typoOverrideBar) {
                        judged.add(Correction(option.start, option.end, option.surfaceOriginal, option.alternatives[bestAlt], CandidateKind.CONTEXT, delta))
                    }
                    return@forEachIndexed
                }
                var best = 1
                var second = -1
                for (i in 2 until row.size) {
                    if (row[i] > row[best]) {
                        second = best
                        best = i
                    } else if (second == -1 || row[i] > row[second]) {
                        second = i
                    }
                }
                val vsTyped = row[best] - row[0]
                val gap = if (second != -1) row[best] - row[second] else Double.POSITIVE_INFINITY
                if (option.typoMode == TypoMode.AMBIGUOUS) {
                    if (vsTyped >= typoAmbigVsTyped && gap >= typoAmbigGap) {
                        judged.add(Correction(option.start, option.end, option.surfaceOriginal, option.alternatives[best - 1],
                            CandidateKind.CONTEXT, minOf(vsTyped, gap)))
                    }
                } else if (option.typoMode == TypoMode.RESCUE) {
                    if (vsTyped >= typoRescueBar && gap >= typoAmbigGap) {
                        judged.add(Correction(option.start, option.end, option.surfaceOriginal, option.alternatives[best - 1],
                            CandidateKind.CONTEXT, vsTyped))
                    }
                }
                return@forEachIndexed
            }
            var best = 1
            for (i in 2 until row.size) if (row[i] > row[best]) best = i
            val margin = row[best] - row[0]
            if (margin >= thresholdFor(option)) {
                judged.add(Correction(option.start, option.end, option.surfaceOriginal, option.alternatives[best - 1], CandidateKind.CONTEXT, margin))
            }
        }
        val all = (kept + judged).sortedWith { a, b -> if (a.start != b.start) a.start.compareTo(b.start) else jsCompare(b.margin - a.margin) }
        var corrections: List<Correction> = ArrayList<Correction>().also { list ->
            for (fix in all) if (list.none { done -> overlaps(done, fix) }) list.add(fix)
        }
        if (settings.sentenceCase) {
            val known = known
            corrections = if (scorer.supportsNameContext && known != null && known.hasProperData) {
                nameContextPass(text, corrections, scorer, !textHasMarks)
            } else {
                withSentenceRules(text, corrections)
            }
        }
        val output = StringBuilder()
        var cursor = 0
        for (correction in corrections) {
            output.append(text, cursor, correction.start).append(correction.replacement)
            cursor = correction.end
        }
        output.append(text, cursor, text.length)
        val finalText = output.toString()
        if (!collectFlags) return CorrectResult(finalText, corrections)
        return CorrectResult(finalText, corrections, contextFlags(text, tokens, evidence, textHasMarks, asciiTyped, sentenceOf, corrections, scorer))
    }

    private fun typoMetaOf(cands: List<TypoCandidate>): List<TypoCandidateMeta> =
        listOf(TypoCandidateMeta(0.0, 0.0, false)) + cands.map { c -> TypoCandidateMeta(c.margin, c.slipCost, c.isMarkVariant) }

    /** The WordContext both token loops of the context pass build (same as runCorePass). */
    private fun wordContext(
        text: String,
        evidence: String,
        textHasMarks: Boolean,
        asciiTyped: List<Int>,
        sentenceOf: IntArray,
        tokens: List<Token>,
        index: Int,
        next: Pair<Token, Int>?,
        atSentenceStart: Boolean,
        prevWord: String?,
        prevIsName: Boolean,
        prevCapitalized: Boolean,
    ): WordContext {
        val token = tokens[index]
        val sameSentenceAscii = asciiTyped.any { other -> other != index && sentenceOf[other] == sentenceOf[index] }
        return WordContext(
            atSentenceStart = atSentenceStart,
            textHasMarks = textHasMarks &&
                hasTurkishMarks(evidence.substring(0, token.start) + evidence.substring(token.end)) &&
                !sameSentenceAscii,
            questionAhead = questionAhead(tokens, index),
            prevWord = prevWord,
            prevIsName = prevIsName,
            prevCapitalized = prevCapitalized,
            nextIsolated = if (next != null) isIsolated(tokens, next.second) else false,
            sentenceHasAsciiTurkish = !textHasMarks && sameSentenceAscii,
        )
    }

    /** Sentence rules with ambiguous proper names (Ayşe/ayşe-like) decided by the context model ("name" queries). */
    private fun nameContextPass(text: String, corrections: List<Correction>, scorer: ContextScorer, asciiCtx: Boolean): List<Correction> {
        val collectAmbig = ArrayList<AmbigCandidateQuery>()
        val pass1 = withSentenceRules(text, corrections, collectAmbig = collectAmbig)
        if (collectAmbig.isEmpty()) return pass1
        val nameScores = scorer.score(collectAmbig.map { q ->
            val candidates = listOf(q.commonCand, q.properCand)
            val stemCapShare = lexicon.capitalShare(q.base)
            var aposShare = 0.0
            if (q.suffix.isNotEmpty()) {
                val cApos = lexicon.count("${q.base}'${q.suffix}")
                val cJoin = lexicon.count("${q.base}${q.suffix}")
                aposShare = cApos / (cApos + cJoin + 1)
            }
            val meta = listOf(
                NameCandidateMeta(false, stemCapShare, aposShare, q.isGiven, q.atStart),
                NameCandidateMeta(true, stemCapShare, aposShare, q.isGiven, q.atStart),
            )
            ContextQuery(q.leftRaw, q.rightRaw, candidates, features(candidates, ContextKind.NAME, asciiCtx, nameMeta = meta))
        })
        val preDecidedAmbig = LinkedHashMap<Int, String>()
        val nameBar = settings.contextNameThreshold ?: 2.5
        for (i in collectAmbig.indices) {
            val q = collectAmbig[i]
            val row = nameScores.getOrNull(i)
            if (row == null || row.size < 2) continue
            val margin = row[1] - row[0]
            if (q.hadApostrophe) {
                if (margin >= 1.5) preDecidedAmbig[q.start] = q.properCand
                else if (-margin >= 2.0) preDecidedAmbig[q.start] = q.commonCand
            } else {
                // At sentence start, an overwhelmingly common inflected lowercase Turkish noun ("Savaşa gitme", where
                // "savaşa" has high frequency and <=5% cap share) needs a stronger margin to split with apostrophe.
                var effBar = nameBar
                if (q.atStart && q.suffix.isNotEmpty()) {
                    val wholeLow = "${q.base}${q.suffix}"
                    if (lexicon.count(wholeLow) >= 1000 && lexicon.capitalShare(wholeLow) <= 0.05) effBar = nameBar + 1.5
                }
                if (margin >= effBar) preDecidedAmbig[q.start] = q.properCand
            }
        }
        return if (preDecidedAmbig.isNotEmpty()) withSentenceRules(text, corrections, preDecidedAmbig = preDecidedAmbig) else pass1
    }

    /** Flags for every suspicious token left untouched, multi-suggestion ones re-ranked in sentence context. */
    private fun contextFlags(
        text: String,
        tokens: List<Token>,
        evidence: String,
        textHasMarks: Boolean,
        asciiTyped: List<Int>,
        sentenceOf: IntArray,
        corrections: List<Correction>,
        scorer: ContextScorer,
    ): List<SpellFlag> {
        class RawFlag(val detected: DetectedFlag, val asciiContext: Boolean)

        val rawFlags = ArrayList<RawFlag>()
        var fAtStart = true
        var fPrevWord: String? = null
        var fPrevIsName = false
        var fPrevCapitalized = false
        var corrIdx = 0
        for (index in tokens.indices) {
            val token = tokens[index]
            if (!token.isWord) {
                if (token.text in SENTENCE_END || token.text.contains('\n')) fAtStart = true
                else if (DIGIT.containsMatchIn(token.text)) fAtStart = false
                if (token.text != " ") {
                    fPrevWord = null
                    fPrevIsName = false
                    fPrevCapitalized = false
                }
                continue
            }
            while (corrIdx < corrections.size && corrections[corrIdx].end <= token.start) corrIdx++
            val overlappingCorr = if (corrIdx < corrections.size && corrections[corrIdx].start < token.end &&
                token.start < corrections[corrIdx].end
            ) corrections[corrIdx] else null
            val next = nextWord(tokens, index)
            val ctx = wordContext(text, evidence, textHasMarks, asciiTyped, sentenceOf, tokens, index, next,
                fAtStart, fPrevWord, fPrevIsName, fPrevCapitalized)
            fAtStart = false
            if (overlappingCorr != null) {
                val trailing = lastSpaceWord(overlappingCorr.replacement)
                fPrevWord = lowerTr(trailing)
                fPrevIsName = !(ctx.atSentenceStart && !overlappingCorr.replacement.contains(' ')) && isUpperInitial(trailing)
                fPrevCapitalized = isUpperInitial(trailing)
                continue
            }
            if (!isIsolated(tokens, index)) {
                fPrevWord = null
                fPrevIsName = false
                fPrevCapitalized = false
                continue
            }
            val detected = detectFlagDetailed(token, ctx, next?.first?.text)
            if (detected != null) rawFlags.add(RawFlag(detected, !ctx.textHasMarks || ctx.sentenceHasAsciiTurkish == true))
            fPrevWord = lowerTr(token.text)
            fPrevIsName = !ctx.atSentenceStart && isUpperInitial(token.text)
            fPrevCapitalized = isUpperInitial(token.text)
        }

        // Re-rank multi-suggestion flags in sentence context using a single batched context-model call.
        val flags = rawFlags.map { it.detected.flag }.toMutableList()
        val targets = rawFlags.indices.filter { rawFlags[it].detected.flag.suggestions.size >= 2 }
        if (targets.isNotEmpty()) {
            val flagScores = scorer.score(targets.map { i ->
                val entry = rawFlags[i]
                val flag = entry.detected.flag
                val candidates = listOf(flag.original) + flag.suggestions
                val (left, right) = contextSlice(text, corrections, flag.start, flag.end)
                ContextQuery(left, right, candidates,
                    features(candidates, ContextKind.TYPO, entry.asciiContext, priorAwareCounts, typoMeta = entry.detected.meta))
            })
            for ((t, i) in targets.withIndex()) {
                val entry = rawFlags[i]
                val flag = entry.detected.flag
                val row = flagScores.getOrNull(t)
                if (row == null || row.size != flag.suggestions.size + 1) continue
                // Sentence context score plus the core linguistic/edit-cost score (including case-voice agreement).
                val ranked = flag.suggestions.mapIndexed { idx, sugg ->
                    Pair(sugg, row[idx + 1] + 0.65 * (entry.detected.coreScores.getOrNull(idx) ?: 0.0))
                }.sortedWith { a, b -> jsCompare(b.second - a.second) }
                flags[i] = SpellFlag(flag.start, flag.end, flag.original, ranked.map { it.first }, flag.reason)
            }
        }
        return flags
    }

    /** Places where the typed span and another real-word reading compete, for the context model to judge. */
    private fun contestedSpans(token: Token, next: Token?, context: WordContext): List<PendingOption> {
        val typed = token.text
        val word = lowerTr(typed)
        if (isAllUpper(typed) || typed.length < 2 || (isUpperInitial(typed) && !context.atSentenceStart) ||
            typed.substring(1) != jsSliceFrom(word, 1)
        ) {
            return emptyList()
        }
        fun known(form: String): Boolean = lexicon.count(form) >= settings.contextWord
        val asciiContext = !context.textHasMarks || context.sentenceHasAsciiTurkish == true
        val typedHasMarks = hasTurkishMarks(word)
        val nextLow = if (next != null) lowerTr(next.text) else ""
        val spans = ArrayList<PendingOption>()
        fun span(end: Int, spanTyped: String, alternative: List<String>, kind: ContextKind, direction: Direction, ascii: Boolean) {
            spans.add(PendingOption(token.start, end, spanTyped, spanTyped, alternative, kind, direction, ascii, typedHasMarks))
        }

        // "oldu" / "öldü", "uç" / "üç": real words that differ only in Turkish marks (question particle harmony is deterministic).
        if (known(word) && !word.contains('\'') && !QUESTION.containsMatchIn(word)) {
            val variants = markVariants(word)
                .filter { known(it) }
                .sortedWith { a, b -> jsCompare(lexicon.count(b) - lexicon.count(a)) }
                .take(3)
                .map { keepCase(typed, it) }
            if (variants.isNotEmpty()) span(token.end, typed, variants, ContextKind.MARKS, Direction.MARKS, asciiContext)
        }

        // "bende" / "ben de", "evdeki" / "evde ki", "sevgimi" / "sevgi mi": a real word that could be two. Never split
        // TDK-fixed SOMBAHCEMI words ("oysaki", "illaki"), never split locative -te/-ta into conjunction de/da, never
        // split Xde before another "de/da" ("bende de").
        if (known(word) && word.length >= 4 && !word.contains('\'')) {
            val stem = word.substring(0, word.length - 2)
            val tail = word.substring(word.length - 2)
            val splitForm = listOf("${typed.substring(0, typed.length - 2)} ${typed.substring(typed.length - 2)}")
            if ((tail == "de" || tail == "da") && nextLow != "de" && nextLow != "da" && known(stem) && followsHarmony(stem, tail.substring(1))) {
                span(token.end, typed, splitForm, ContextKind.DE_DA, Direction.SPLIT, false)
            } else if (tail == "ki" && word !in FIXED_KI_WORDS && stem !in TurkishRules.SOMBAHCEMI_KI && known(stem)) {
                span(token.end, typed, splitForm, ContextKind.KI, Direction.SPLIT, false)
            } else if (MI_TAIL.containsMatchIn(tail) && stem.length >= 3 && known(stem) && followsHarmony(stem, tail.substring(1))) {
                span(token.end, typed, splitForm, ContextKind.MI, Direction.SPLIT, false)
            }
        }

        // "ben de" / "bende", "kitap da" / "kitapta", "evde ki" / "evdeki", "sevgi mi" / "sevgimi": two words that could be one.
        if (next != null && !isUpperInitial(next.text) && !isAllUpper(next.text) && !word.contains('\'') && known(word)) {
            val second = nextLow
            val joinedTyped = "$typed ${next.text}"
            if (second == "de" || second == "da") {
                val gluedD = word + second
                val gluedT = if (isVoicelessFinal(word)) word + (if (second == "de") "te" else "ta") else ""
                val glued = if (known(gluedD)) gluedD else if (gluedT.isNotEmpty() && known(gluedT)) gluedT else ""
                if (glued.isNotEmpty()) span(next.end, joinedTyped, listOf(keepCase(typed, glued)), ContextKind.DE_DA, Direction.JOIN, false)
            } else if (second == "ki" && known(word + "ki")) {
                span(next.end, joinedTyped, listOf(typed + next.text), ContextKind.KI, Direction.JOIN, false)
            } else if (QUESTION.containsMatchIn(second) && word !in TurkishRules.MUSIC_NOTES && known(word + second)) {
                span(next.end, joinedTyped, listOf(typed + next.text), ContextKind.MI, Direction.JOIN, false)
            }
        }
        return spans
    }

    /**
     * True when [word] is a productive, harmonized nominal inflection of a corpus-attested noun/loanword root missing
     * from Zemberek's static dictionary ("özgeçmişimi", "tripodlar"). corrector.ts isAttestedOovInflection.
     */
    private fun isAttestedOovInflection(word: String): Boolean {
        if (morphology == null || word.length < 6) return false
        for (cut in word.length - 1 downTo 4) {
            val root = word.substring(0, cut)
            val suffix = word.substring(cut)
            if (!OOV_NOMINAL_SUFFIX.containsMatchIn(suffix)) continue
            if (lexicon.exactCount(root) < 12 || lexicon.capitalShare(root) >= 0.5) continue
            if (isRealWord(root)) continue
            if (suffix.startsWith("d") && isVoicelessFinal(root)) continue
            if (suffix.startsWith("t") && !isVoicelessFinal(root)) continue
            val firstSuffixVowel = suffix.firstOrNull { it in VOWELS }
            if (firstSuffixVowel != null && !followsHarmony(root, firstSuffixVowel.toString())) continue
            val checkCore = if (suffix.endsWith("ki")) suffix.substring(0, suffix.length - 2) else suffix
            var prevV = root
            var harmOk = true
            for (ch in checkCore) {
                if (ch in VOWELS) {
                    if (!followsHarmony(prevV, ch.toString())) {
                        harmOk = false
                        break
                    }
                    prevV = ch.toString()
                }
            }
            if (harmOk) return true
        }
        return false
    }

    /** Detects whether an untouched token should be flagged (corrector.ts detectFlag). */
    private fun detectFlag(token: Token, context: WordContext, nextTyped: String?): SpellFlag? =
        detectFlagDetailed(token, context, nextTyped)?.flag

    /** detectFlagDetailed's result: the flag plus the context-model meta of its suggestions (typed word first). */
    internal class DetectedFlag(val flag: SpellFlag, val meta: List<TypoCandidateMeta>, val coreScores: List<Double>)

    /**
     * Procedural misspelling detector for words not auto-fixed by check() (corrector.ts detectFlagDetailed):
     * `invalid` (rejected by morphology and unseen) vs `rare` (rejected by morphology, very rare, close to a much
     * stronger valid word).
     */
    internal fun detectFlagDetailed(token: Token, context: WordContext, nextTyped: String?): DetectedFlag? {
        val typed = token.text
        if (isAllUpper(typed) || typed.length < 2) return null
        val word = lowerTr(typed)
        if (word.contains('\'')) return null
        if (typed.substring(1) != jsSliceFrom(word, 1)) return null
        val capitalized = isUpperInitial(typed)
        if (capitalized && !context.atSentenceStart) return null
        if (knownFix(typed, word, context, nextTyped) === KEEP) return null

        val hasMorph = morphology != null
        if (hasMorph && isRealWord(word)) return null

        val typedCount = lexicon.count(word)
        if (typedCount >= 50) return null
        val capShare = lexicon.capitalShare(word)
        if (capitalized && typedCount >= 2 && capShare >= 0.45) return null
        val typedLowerCount = Js.round(typedCount * (1 - capShare))
        if (!hasMorph && (typedCount > 0 || capitalized)) return null

        val ranked = rankedSuggestionsFor(typed, word, context, typedCount, nextTyped)
        val top = ranked.firstOrNull()

        if (typedCount == 0.0 && hasMorph && isAttestedOovInflection(word)) {
            val strongComp = top != null && top.morphValid && top.editCost <= 0.85 && top.effCount >= 50
            if (!strongComp) return null
        }

        if (typedCount == 0.0) {
            if (capitalized) {
                if (top == null) return null
                val plausibleAtStart = top.kind == CandidateKind.SPLIT || top.kind == CandidateKind.APOSTROPHE ||
                    (
                        top.morphValid && lexicon.capitalShare(top.text) < 0.8 &&
                            (
                                (top.editCost <= 1.2 && top.effCount >= 1) ||
                                    (top.editCost <= 1.75 && top.effCount >= 5) ||
                                    (top.editCost <= 1.95 && top.effCount >= 50)
                                )
                        )
                if (!plausibleAtStart) return null
            } else {
                val hasCloseTurkish = top != null && (
                    top.kind == CandidateKind.SPLIT || top.kind == CandidateKind.MARKS ||
                        (
                            top.morphValid && (
                                (top.editCost <= 1.75 && (top.effCount >= 0.5 || top.obsCount >= 1)) ||
                                    (top.editCost <= 1.9 && top.obsCount >= 15 && hasTurkishMarks(word))
                                )
                            )
                    )
                if (!hasCloseTurkish) {
                    if (FOREIGN_LETTER.containsMatchIn(word) || FOREIGN_TAXONOMIC_SUFFIX.containsMatchIn(word)) return null
                    if (ranked.isEmpty()) return null
                }
            }
            return flagOf(token, typed, ranked, FlagReason.INVALID)
        }

        if (top == null) return null
        if (capitalized) {
            val hugeAtStart = top.morphValid && lexicon.capitalShare(top.text) < 0.5 && top.editCost <= 0.85 &&
                top.effCount >= maxOf(500.0, typedCount * 200)
            if (!hugeAtStart) return null
        } else {
            if (lexicon.capitalShare(top.text) >= 0.5) return null
            val effectiveTyped = maxOf(typedLowerCount, 1.0)
            val isStrongSplit = top.kind == CandidateKind.SPLIT && top.effCount >= maxOf(80.0, effectiveTyped * 20)
            val isCloseTypo = ranked.take(3).any { cand ->
                cand.morphValid && lexicon.capitalShare(cand.text) < 0.5 &&
                    (
                        (cand.editCost <= 1.25 && cand.effCount >= maxOf(if (typedCount <= 3) 45.0 else 80.0, effectiveTyped * 18)) ||
                            (typedCount <= 3 && cand.editCost <= 1.65 && cand.effCount >= 200)
                        )
            }
            if (!isStrongSplit && !isCloseTypo) return null
        }

        val nextLower = if (!nextTyped.isNullOrEmpty() && !isAllUpper(nextTyped)) lowerTr(nextTyped) else null
        if (typedCount >= 5 && word.length <= 3) {
            if (!context.prevWord.isNullOrEmpty() && lexicon.pair(context.prevWord, word) > 0) return null
            if (nextLower != null && lexicon.pair(word, nextLower) > 0) return null
        }
        return flagOf(token, typed, ranked, FlagReason.RARE)
    }

    private fun flagOf(token: Token, typed: String, ranked: List<RankedSuggestion>, reason: FlagReason): DetectedFlag {
        val selected = ranked.take(5)
        val meta = ArrayList<TypoCandidateMeta>(selected.size + 1)
        meta.add(TypoCandidateMeta(0.0, 0.0, false))
        for (c in selected) meta.add(TypoCandidateMeta(c.rankScore, c.editCost, c.isMarkVariant))
        return DetectedFlag(
            SpellFlag(token.start, token.end, typed, selected.map { it.display }, reason),
            meta,
            selected.map { it.rankScore },
        )
    }

    /** One ranked suggestion of [rankedSuggestionsFor]. */
    internal class RankedSuggestion(
        val text: String,
        val display: String,
        val kind: CandidateKind,
        val editCost: Double,
        val obsCount: Double,
        val effCount: Double,
        val morphValid: Boolean,
        val rankScore: Double,
        val isMarkVariant: Boolean,
    )

    private class PoolItem(
        val text: String,
        val kind: CandidateKind,
        val editCost: Double,
        var foldedEdits: Int,
        val morphValid: Boolean,
        val obsCount: Double,
        val effCount: Double,
    )

    /**
     * Builds and ranks suggestions for a suspicious word (corrector.ts rankedSuggestionsFor): rule candidates,
     * short-word edits, 1-edit then 2-edit mark-folded fuzzy morphological search, direct 1-edit lexicon matches;
     * scored by effective count, keyboard edit cost, bigram support and accusative/passive agreement.
     */
    internal fun rankedSuggestionsFor(typed: String, word: String, context: WordContext, typedCount: Double, nextTyped: String?): List<RankedSuggestion> {
        val foldedWord = foldTr(word)
        val nextLower = if (!nextTyped.isNullOrEmpty() && !isAllUpper(nextTyped)) lowerTr(nextTyped) else null
        val prevIsAcc = if (!context.prevWord.isNullOrEmpty()) isUnambiguousAccusative(context.prevWord) else false

        val pool = LinkedHashMap<String, PoolItem>()

        fun consider(candText: String, kind: CandidateKind, editCost: Double, knownMorphValid: Boolean?, foldedEdits: Int = 1) {
            if (candText.isEmpty() || candText == word) return
            val isMulti = candText.contains(' ')
            if (!isMulti) {
                if (!ANY_VOWEL.containsMatchIn(candText)) return
                if (typed == word && lexicon.capitalShare(candText) >= 0.65) return
            }
            val existing = pool[candText]
            if (existing != null && existing.editCost <= editCost) {
                if (foldedEdits < existing.foldedEdits) existing.foldedEdits = foldedEdits
                return
            }
            val morphValid = knownMorphValid ?: if (isMulti) {
                candText.split(' ').all { p -> isRealWord(p) || QUESTION.containsMatchIn(p) || ALSO.containsMatchIn(p) || p == "ki" }
            } else {
                morphology != null && isRealWord(candText)
            }
            val obsCount: Double
            val effCount: Double
            if (isMulti) {
                val parts = candText.split(' ')
                val p1 = parts[0]
                val p2 = parts.getOrNull(1)
                // TS destructures `[p1, p2]`; a missing p2 is `undefined` (never happens for split candidates).
                val pairC = if (p2 == null) 0.0 else lexicon.pair(p1, p2)
                val minC = minOf(lexicon.exactCount(p1), if (p2 == null) 0.0 else lexicon.exactCount(p2))
                obsCount = maxOf(pairC, minC)
                effCount = maxOf(pairC, minOf(effectiveCount(p1, false), maxOf(if (p2 == null) 0.0 else lexicon.count(p2), 50.0)))
            } else {
                obsCount = lexicon.exactCount(candText)
                effCount = if (morphValid) effectiveCount(candText, false) else obsCount
            }
            if (obsCount < 1 && (!morphValid || (morphology?.supportsPriorCount == true && effCount < 0.03))) return
            pool[candText] = PoolItem(candText, kind, editCost, foldedEdits, morphValid, obsCount, effCount)
        }

        // 1. Existing rule/lexicon candidates.
        for (c in candidates(word, typed, context, typedCount, nextTyped)) {
            if (c.joinsNext) continue
            var fe = 1
            val ec = when (c.kind) {
                CandidateKind.SPLIT -> 0.85
                CandidateKind.APOSTROPHE -> 0.75
                else -> {
                    if (foldTr(c.text) == foldedWord) fe = 0
                    FuzzyCost.turkishEditCost(word, c.text)
                }
            }
            consider(c.text, c.kind, ec, null, fe)
        }

        // 2. Short 3-letter words: swaps, insertions and near-key substitutions to valid Turkish words.
        if (word.length == 3 && morphology != null) {
            for (swap in listOf("" + word[1] + word[0] + word[2], "" + word[0] + word[2] + word[1])) {
                if (isRealWord(swap)) consider(swap, CandidateKind.TYPO, FuzzyCost.turkishEditCost(word, swap), true, 1)
            }
            for (i in 0..3) {
                val before = word.substring(0, i)
                val after = word.substring(i)
                for (ch in ALPHABET) {
                    val ins = before + ch + after
                    if (lexicon.exactCount(ins) >= 20 && isRealWord(ins)) {
                        consider(ins, CandidateKind.TYPO, FuzzyCost.turkishEditCost(word, ins), true, 1)
                    }
                }
            }
            for (i in 0 until 3) {
                val at = word[i]
                for (ch in ALPHABET) {
                    if (ch != at && (areNearKeys(ch.toString(), at.toString()) || (ch in VOWELS && at in VOWELS))) {
                        val sub = word.substring(0, i) + ch + word.substring(i + 1)
                        if (lexicon.exactCount(sub) >= 20 && isRealWord(sub)) {
                            consider(sub, CandidateKind.TYPO, FuzzyCost.turkishEditCost(word, sub), true, 1)
                        }
                    }
                }
            }
        }

        // 3./4. 1-edit, then 2-edit mark-folded morphological search.
        val fuzzy = morphology
        if (fuzzy != null && fuzzy.supportsFuzzySearch && word.length >= 4 && word.length <= 28) {
            for (f in fuzzy.fuzzySearch(word, 1, 30)) {
                consider(f.word, if (f.foldedEdits == 0) CandidateKind.MARKS else CandidateKind.TYPO, f.editCost, true, f.foldedEdits)
            }
            var veryStrongD1 = 0
            var cleanTranspositionD1 = 0
            for (item in pool.values) {
                if (item.morphValid && item.foldedEdits <= 1) {
                    if (item.editCost <= 1.1 && item.effCount >= 120) veryStrongD1++
                    if (item.editCost <= 0.75 && item.effCount >= 1) cleanTranspositionD1++
                }
            }
            if ((veryStrongD1 == 0 || (pool.size < 2 && cleanTranspositionD1 == 0)) && word.length >= 4 && word.length <= 18) {
                for (f in fuzzy.fuzzySearch(word, 2, 40)) consider(f.word, CandidateKind.TYPO, f.editCost, true, f.foldedEdits)
            }
        }

        // 5. Direct 1-edit lexicon matches for low-count words.
        if (word.length >= 4 && pool.size < 3) {
            for ((cand, slip) in oneEdit(word, true)) {
                val c = lexicon.exactCount(cand)
                if (c >= 5) consider(cand, CandidateKind.TYPO, minOf(slip, FuzzyCost.turkishEditCost(word, cand)), null, 1)
            }
        }

        val scored = ArrayList<RankedSuggestion>(pool.size)
        for (item in pool.values) {
            val isMulti = item.text.contains(' ')
            var pairBonus = 0.0
            if (!isMulti) {
                if (!context.prevWord.isNullOrEmpty() && lexicon.pair(context.prevWord, item.text) > 0) pairBonus += 1.2
                if (nextLower != null && lexicon.pair(item.text, nextLower) > 0) pairBonus += 1.0
            }
            val morphPenalty = if (item.morphValid) 0.0 else -1.8
            val voicePenalty = if (prevIsAcc && !isMulti && item.morphValid && isPurelyPassiveVerb(item.text)) -1.6 else 0.0
            val extraEditPenalty = if (item.foldedEdits >= 2) 1.8 else 0.0
            val rankScore = log(item.effCount) - 3.6 * item.editCost - extraEditPenalty + pairBonus + morphPenalty + voicePenalty
            val display = if (item.kind == CandidateKind.TYPO) matchCase(typed, item.text) else keepCase(typed, item.text)
            scored.add(
                RankedSuggestion(
                    item.text, display, item.kind, item.editCost, item.obsCount, item.effCount, item.morphValid, rankScore,
                    !isMulti && foldTr(item.text) == foldedWord,
                ),
            )
        }
        scored.sortWith { a, b ->
            val r = jsCompare(b.rankScore - a.rankScore)
            if (r != 0) r else jsCompare(a.editCost - b.editCost)
        }
        val seenDisplay = HashSet<String>()
        val deduped = ArrayList<RankedSuggestion>()
        for (s in scored) {
            if (!seenDisplay.add(s.display)) continue
            deduped.add(s)
        }
        return deduped
    }

    /** Typo/marks candidates of an invalid word for the context pass (corrector.ts typoCandidatesFor). */
    fun typoCandidatesFor(typed: String, context: WordContext, nextTyped: String? = null, maxCandidates: Int = 7): List<TypoCandidate> {
        if (morphology == null || isAllUpper(typed) || typed.length < 4) return emptyList()
        val word = lowerTr(typed)
        if (word.contains('\'') || typed.substring(1) != jsSliceFrom(word, 1)) return emptyList()
        if (isUpperInitial(typed) && !context.atSentenceStart) return emptyList()
        if (isRealWord(word)) return emptyList()
        val listed = knownFix(typed, word, context, nextTyped)
        if (listed != null) return emptyList()
        val typedCount = lexicon.count(word)
        val rareInvalidSlip = typed == word && typedCount < 50 && lexicon.capitalShare(word) < 0.5
        if (typedCount >= settings.knownWord && !rareInvalidSlip) return emptyList()

        val cands = candidates(word, typed, context, typedCount, nextTyped)
        val foldedWord = foldTr(word)
        val valid = ArrayList<TypoCandidate>()
        for (c in cands) {
            if (c.kind != CandidateKind.TYPO && c.kind != CandidateKind.MARKS) continue
            if (c.text.contains(' ') || !isRealWord(c.text) || lexicon.exactCount(c.text) < 1) continue
            val invalidTyped = c.kind == CandidateKind.TYPO && typedCount == 0.0 && typed == word
            val threshold = c.threshold ?: (if (invalidTyped) settings.typoInvalidThreshold else settings.threshold[c.kind])
            valid.add(TypoCandidate(c.text, c.kind, c.margin, threshold, c.slipCost ?: 0.0, foldTr(c.text) == foldedWord))
        }
        valid.sortWith { a, b -> jsCompare(b.margin - a.margin) }
        return valid.take(maxCandidates)
    }

    private fun asciiEvidence(tokens: List<Token>): Pair<List<Int>, IntArray> {
        val asciiTyped = ArrayList<Int>()
        val sentenceOf = IntArray(tokens.size)
        var sentence = 0
        tokens.forEachIndexed { index, token ->
            if (!token.isWord) {
                if (token.text in SENTENCE_END || token.text.contains('\n')) sentence++
                sentenceOf[index] = sentence
                return@forEachIndexed
            }
            sentenceOf[index] = sentence
            val word = lowerTr(token.text)
            if (hasTurkishMarks(word) || lexicon.count(word) >= settings.knownWord || isRealWord(word)) return@forEachIndexed
            if (markVariants(word).any { variant -> lexicon.count(variant) >= ASCII_EVIDENCE_COUNT }) asciiTyped.add(index)
        }
        return Pair(asciiTyped, sentenceOf)
    }

    /** The next word when only a single space separates it from this one: (token, index). */
    private fun nextWord(tokens: List<Token>, index: Int): Pair<Token, Int>? {
        val space = tokens.getOrNull(index + 1)
        val word = tokens.getOrNull(index + 2)
        if (space?.text == " " && word?.isWord == true) return Pair(word, index + 2)
        return null
    }

    private fun questionAhead(tokens: List<Token>, index: Int): Boolean {
        for (ahead in index + 1 until tokens.size) {
            val text = tokens[ahead].text
            if (text == "?") return true
            if (text in SENTENCE_END || text.contains('\n')) return false
        }
        return false
    }

    /** Words glued to "@", "/", digits or dots between letters are parts of addresses, handles or code. */
    private fun isIsolated(tokens: List<Token>, index: Int): Boolean {
        val before = tokens.getOrNull(index - 1)?.text ?: " "
        val after = tokens.getOrNull(index + 1)?.text ?: " "
        val afterNext = tokens.getOrNull(index + 2)
        if (GLUE.containsMatchIn(before) || GLUE.containsMatchIn(after)) return false
        if (ANY_LETTER.containsMatchIn(before) || ANY_LETTER.containsMatchIn(after)) return false
        if (after == "." && afterNext?.isWord == true) {
            if (!settings.sentenceCase) return false
            val cur = tokens[index]
            val curLow = lowerTr(cur.text)
            val nextLow = lowerTr(afterNext.text)
            val prevDot = before == "." || tokens.getOrNull(index - 2)?.text == "."
            val nextDot = tokens.getOrNull(index + 3)?.text == "."
            if (prevDot || nextDot || cur.text.length < 2 || afterNext.text.length < 2 ||
                curLow in SentenceRules.ABBREVIATIONS || nextLow in SentenceRules.NOT_A_SENTENCE_START
            ) {
                return false
            }
            return true
        }
        return true
    }

    /** Decides on one word, optionally joined with the next. Returns null to leave it alone. */
    fun check(typed: String, context: WordContext, nextTyped: String? = null): WordFix? {
        if (isAllUpper(typed) || typed.length < 2) return null
        val word = lowerTr(typed)
        if (isLowercaseProperForSentence(word, typed, context)) return null
        val typedCount = lexicon.count(word)
        when (val listed = knownFix(typed, word, context, nextTyped)) {
            KEEP -> return null
            null -> {}
            else -> return listed
        }
        val pronoun = pronounAlso(typed, word, nextTyped)
        if (pronoun != null) return pronoun
        val candidates = candidates(word, typed, context, typedCount, nextTyped).toMutableList()

        if (!nextTyped.isNullOrEmpty() && !isAllUpper(nextTyped) && !isUpperInitial(nextTyped) &&
            !(isUpperInitial(typed) && !context.atSentenceStart)
        ) {
            val joined = joinCandidate(word, lowerTr(nextTyped), typed, context.nextIsolated ?: true)
            if (joined != null) candidates.add(joined)
        }
        if (candidates.isEmpty()) return null
        candidates.sortWith { first, second -> jsCompare(second.margin - first.margin) }
        val best = candidates[0]
        val runnerUp = candidates.firstOrNull { it.text != best.text }
        val margin = best.margin
        val invalidTyped =
            best.kind == CandidateKind.TYPO && morphology != null && typedCount == 0.0 && typed == word && !isRealWord(word)
        val threshold = best.threshold ?: (if (invalidTyped) settings.typoInvalidThreshold else settings.threshold[best.kind])
        if (margin < threshold) return null
        if (runnerUp != null && margin - runnerUp.margin < settings.ambiguity) return null
        if (best.kind == CandidateKind.MARKS && !context.prevWord.isNullOrEmpty() &&
            TurkishRules.isAuxiliaryOl(context.prevWord, word, best.text)
        ) {
            return null
        }
        val original = if (best.joinsNext) "$typed $nextTyped" else typed
        val replacement = if (best.kind == CandidateKind.TYPO) matchCase(typed, best.text) else keepCase(original, best.text)
        return WordFix(replacement, best.kind, margin, best.joinsNext)
    }

    /** "bende geldim" -> "ben de geldim": pronoun + "de" followed by a finite verb of the same person. */
    private fun pronounAlso(typed: String, word: String, nextTyped: String?): WordFix? {
        val person = PRONOUN_DE[word]
        if (person == null || nextTyped.isNullOrEmpty() || morphology == null || (isUpperInitial(nextTyped) && !isUpperInitial(typed))) return null
        val analyses = morphology.analyze(lowerTr(nextTyped)) ?: return null
        val finite = analyses.filter { a ->
            a.pos == "Verb" && a.morphemes.any { it in FINITE_VERB_MORPHEMES } && !a.morphemes.contains("Zero")
        }
        if (!finite.any { it.morphemes.lastOrNull() == person }) return null
        if (analyses.any { a -> a.morphemes.lastOrNull() == "A3sg" && a.morphemes.any { it in FINITE_VERB_MORPHEMES } }) return null
        return WordFix("${typed.substring(0, typed.length - 2)} ${typed.substring(typed.length - 2)}", CandidateKind.SPLIT, 5.0, false)
    }

    /** A listed misspelling wins over everything else when the fix is clearly more common than what was typed. */
    private fun knownFix(typed: String, word: String, context: WordContext, nextTyped: String?): WordFix? {
        val known = known
        if (known == null || (isUpperInitial(typed) && !context.atSentenceStart)) return null
        val next = if (!nextTyped.isNullOrEmpty() && !isUpperInitial(nextTyped)) lowerTr(nextTyped) else null
        var best: WordFix? = null
        val fixes = known.find(word, next, lexicon, !context.textHasMarks)
        if (!settings.contractions && fixes.any { it.contraction && !it.joinsNext }) return KEEP
        for (fix in fixes) {
            if (fix.contraction && !settings.contractions) continue
            val base = if (fix.joinsNext) log(lexicon.pair(word, next!!)) else log(lexicon.count(word))
            val margin = log(fix.count) - settings.cost.known - base
            if (margin < settings.threshold.known || (best != null && best.margin >= margin)) continue
            val original = if (fix.joinsNext) "$typed $nextTyped" else typed
            best = WordFix(keepCase(original, fix.text), if (fix.contraction) CandidateKind.CONTRACTION else CandidateKind.KNOWN, margin, fix.joinsNext)
        }
        return best
    }

    private fun candidates(word: String, typed: String, context: WordContext, typedCount: Double, nextTyped: String?): List<Candidate> {
        val cost = settings.cost
        val knownWord = settings.knownWord
        val knownMarked = settings.knownMarked
        val markedOverride = settings.markedOverride
        val typedScore = log(typedCount)
        val found = Found(word, typedScore)
        val capitalized = isUpperInitial(typed)
        val isName = capitalized && !context.atSentenceStart
        val realTyped = isRealWord(word)
        val hasApostrophe = word.contains('\'')
        val apostropheAt = if (hasApostrophe) word.indexOf('\'') else -1
        val wordStem = if (hasApostrophe) word.substring(0, apostropheAt) else ""
        val wordSuffix = if (hasApostrophe) word.substring(apostropheAt + 1) else ""

        val realMarked = context.textHasMarks && realTyped
        val relaxStrict = morphology != null && typed == word && !realTyped && typedCount < 70 && lexicon.capitalShare(word) < 0.55
        val strict = context.textHasMarks && (realTyped || (typedCount >= knownMarked && !relaxStrict))
        val override = if (realMarked) markedOverride + 0.5 else markedOverride

        val variants = markVariants(word)
        val filterInvalidMarks = morphology != null && !isName && !strict && !realTyped && !hasApostrophe &&
            variants.any { variant -> lexicon.count(variant) > 0 && isRealWord(variant) }

        val forms = ArrayList<String>(variants.size + 1).apply { add(word); addAll(variants) }
        val typedLowerCount = Js.round(typedCount * (1 - lexicon.capitalShare(word)))
        var morphParticleHit = false
        var strongAsciiMarkHit = false
        for (form in forms) {
            val markCost = if (form == word) 0.0 else cost.marks
            if (form != word) {
                var blockMark = false
                var sameApostropheStem = false
                if (hasApostrophe) {
                    val formQuote = form.indexOf('\'')
                    val formStem = jsSlice(form, 0, formQuote)
                    val formSuffix = form.substring(formQuote + 1)
                    sameApostropheStem = formStem == wordStem
                    val onlyLeadingCapitalI = typed[0] == 'I' && wordStem.getOrNull(0) == 'ı' && formStem.getOrNull(0) == 'i' &&
                        jsSliceFrom(wordStem, 1) == jsSliceFrom(formStem, 1)
                    if (context.textHasMarks && !sameApostropheStem && !onlyLeadingCapitalI &&
                        (lexicon.count(wordStem) >= knownMarked || isRealWord(wordStem))
                    ) {
                        blockMark = true
                    }
                    if (!blockMark && formSuffix != wordSuffix) {
                        val isInverseStem = morphology != null && hasFrontLocative(formStem) && !hasBackLocative(formStem)
                        if (!TurkishRules.isHarmoniousApostropheMarkChange(formStem, wordSuffix, formSuffix, isInverseStem)) {
                            blockMark = true
                        }
                    }
                }
                if (!blockMark && !(filterInvalidMarks && !isRealWord(form))) {
                    val count = lexicon.count(form)
                    val score = log(count) - cost.marks
                    val formValid = morphology != null && isRealWord(form)
                    if (count > 0 && (!strict || score - typedScore >= override)) {
                        val suffixOnlyApostrophe = hasApostrophe && typedCount == 0.0 && !strict && count >= 7 && sameApostropheStem
                        var threshold: Double? = if (suffixOnlyApostrophe) maxOf(1.5, settings.threshold.marks - 1.0) else null
                        if (threshold == null && !context.textHasMarks && context.sentenceHasAsciiTurkish == true && !realTyped) {
                            if (typed == word && formValid && word.length >= 3 && count >= 10) {
                                threshold = maxOf(0.7, settings.threshold.marks - 1.8)
                            } else if (typedCount == 0.0 && count >= 5 &&
                                (!capitalized || !hasApostrophe || sameApostropheStem || lexicon.capitalShare(form) >= 0.5)
                            ) {
                                threshold = maxOf(1.2, settings.threshold.marks - 1.3)
                            }
                        }
                        found.add(form, CandidateKind.MARKS, score, typedScore, threshold)
                        if (!strict && typed == word && lexicon.capitalShare(word) >= 0.5 && formValid) {
                            val candLower = Js.round(count * (1 - lexicon.capitalShare(form)))
                            if (candLower >= 10) {
                                found.add(form, CandidateKind.MARKS, log(candLower) - cost.marks, log(typedLowerCount), threshold)
                            }
                        }
                        if (!context.textHasMarks && !realTyped && formValid &&
                            score - typedScore >= (threshold ?: settings.threshold.marks)
                        ) {
                            strongAsciiMarkHit = true
                        }
                    }
                }
                if (strict) continue
            }
            val hit = addSplits(form, context, markCost, isName, capitalized, found)
            if (form == word && hit) morphParticleHit = true
            if (!form.contains('\'')) {
                if (isName) {
                    addApostrophes(form, word, typedCount, typedScore, markCost, false, context.prevIsName ?: false,
                        context.prevCapitalized ?: false, context.prevWord, found)
                } else if (capitalized && context.atSentenceStart) {
                    addApostrophes(form, word, typedCount, typedScore, markCost, true, false, false, null, found)
                }
            }
        }

        // Unique morphologically valid mark restoration for unseen/rare lowercase invalid words.
        if (morphology != null && !capitalized && !strict && !realTyped && !hasApostrophe && typedCount < 5 &&
            word.length >= 6 && variants.size <= 128
        ) {
            val validVariants = variants.filter { isRealWord(it) }
            val uniqueThreshold = maxOf(1.5, settings.threshold.marks - 1.0)
            if (validVariants.size == 1) {
                val only = validVariants[0]
                val vCount = lexicon.count(only)
                if (vCount > 0) {
                    val score = if (typedCount == 0.0) maxOf(log(vCount), 2.5) - cost.marks else log(vCount) - cost.marks
                    found.add(only, CandidateKind.MARKS, score, typedScore, uniqueThreshold)
                } else if (typedCount == 0.0 && word.length >= 8 && !hasTurkishMarks(word) && isSafeUnseenMarkVariant(word, only, context)) {
                    found.add(only, CandidateKind.MARKS, 2.5 - cost.marks, typedScore, uniqueThreshold)
                }
            } else if (typedCount == 0.0 && word.length >= 7 && validVariants.size > 1) {
                val seenValid = validVariants.filter { lexicon.count(it) >= 3 }
                if (seenValid.size == 1) {
                    val only = seenValid[0]
                    val vCount = lexicon.count(only)
                    found.add(only, CandidateKind.MARKS, maxOf(log(vCount), 2.5) - cost.marks, typedScore, uniqueThreshold)
                }
            }
        }

        // Unambiguous internal vowel disharmony inside an apostrophe suffix ("Ukrayna'sinda" -> "Ukrayna'sında").
        if (hasApostrophe && typedCount == 0.0 && !strict) {
            val fixedSuffix = TurkishRules.fixDisharmoniousApostropheSuffix(word)
            if (fixedSuffix != null) {
                found.add(fixedSuffix, CandidateKind.MARKS, maxOf(log(lexicon.count(fixedSuffix)), 3.0) - cost.marks, typedScore,
                    maxOf(1.5, settings.threshold.marks - 1.0))
            }
        }

        // Standalone question particle harmony in ASCII-typed sentences ("var mi" -> "var mı").
        if (!context.textHasMarks && !context.prevWord.isNullOrEmpty() && context.prevIsName != true && context.prevWord.length >= 2) {
            addQuestionHarmony(word, context, typedScore, nextTyped, found)
        }

        // All-caps acronyms or mixed-case brands glued to a Turkish suffix ("HEXIMden" -> "HEXIM'den").
        if (typedCount < 10 && !realTyped && !hasApostrophe) {
            val acronym = TurkishRules.matchAcronymApostrophe(typed)
            if (acronym != null) {
                val prefixLower = lowerTr(acronym.prefix)
                if (lexicon.count(prefixLower) < 500 || lexicon.capitalShare(prefixLower) >= 0.5 ||
                    (morphology != null && !isRealWord(prefixLower))
                ) {
                    found.add(acronym.withMark, CandidateKind.APOSTROPHE,
                        maxOf(3.5, typedScore + settings.threshold.apostrophe + 0.6) - cost.apostrophe, typedScore)
                }
            }
        }

        val hasInternalUpper = typed.substring(1) != jsSliceFrom(word, 1)
        val hasPassingMark = found.map.values.any { cand ->
            cand.kind == CandidateKind.MARKS && cand.margin >= (cand.threshold ?: settings.threshold.marks)
        }
        if (morphology != null && typedCount == 0.0 && !realTyped && !isName && !hasApostrophe && !hasInternalUpper &&
            !morphParticleHit && !strongAsciiMarkHit && !hasPassingMark
        ) {
            if (word.length >= 6) addQuestionParticleTypoSplits(word, context, typedScore, found)
            if (word.length >= 10) addTwoWordGluedSplits(word, typedScore, found)
        }

        // Short 3-letter typo recovery ("bne" -> "ben", "ane" -> "anne").
        if (morphology != null && word.length == 3 && !realTyped && !isName && !hasApostrophe && !hasInternalUpper &&
            !morphParticleHit && !strongAsciiMarkHit && typedCount <= 120 &&
            (typed == word || (context.atSentenceStart && lexicon.capitalShare(word) < 0.5)) &&
            !variants.any { v -> lexicon.exactCount(v) >= 50 && isRealWord(v) }
        ) {
            addShortWordTypos(word, context, typedCount, typedScore, typedLowerCount, nextTyped, found)
        }

        // Slips of the fingers, only for rare or unseen words that aren't names.
        val rareInvalidSlip = morphology != null && typed == word && typedCount < 50 && !realTyped && lexicon.capitalShare(word) < 0.5
        if ((typedCount < knownWord || rareInvalidSlip) && word.length >= 4 && !isName && !hasApostrophe && !hasInternalUpper &&
            !realTyped && !morphParticleHit && !strongAsciiMarkHit
        ) {
            val qMatch = UNSPLIT_QUESTION.find(word)
            val unsplitQuestion = qMatch != null &&
                followsHarmony(qMatch.groupValues[1], qMatch.groupValues[2][1].toString()) &&
                sameHighVowels(qMatch.groupValues[2]) &&
                isRealWord(qMatch.groupValues[1]) &&
                lexicon.count(qMatch.groupValues[1]) >= 5
            if (!unsplitQuestion) {
                val unseenLowerInvalid = morphology != null && typedCount == 0.0 && typed == word
                val prevIsAcc = if (unseenLowerInvalid && !context.prevWord.isNullOrEmpty()) isUnambiguousAccusative(context.prevWord) else false
                for ((text, slipCost) in oneEdit(word, unseenLowerInvalid)) {
                    var count = lexicon.exactCount(text)
                    if (unseenLowerInvalid && settings.typoStemShare > 0 && text.length >= 7 && isRealWord(text)) {
                        count = maxOf(count, stemCount(text) * settings.typoStemShare)
                    }
                    val morphValid = morphology != null && (if (count >= 1) isRealWord(text) else false)
                    if (unseenLowerInvalid && morphValid && word.length >= 8 && count >= 10 && slipCost <= 1.25) {
                        count = maxOf(count, effectiveCount(text, autofix = true))
                    }
                    if (count < 1) continue
                    if (typedCount >= knownWord && (count < 200 * typedCount || !isRealWord(text))) continue
                    if (!ANY_VOWEL.containsMatchIn(text)) continue
                    if (typed == word && lexicon.capitalShare(text) >= 0.6) continue
                    val morphPenalty = if (morphology != null && !morphValid) 1.5 else 0.0
                    val voicePenalty = if (prevIsAcc && morphValid && isPurelyPassiveVerb(text)) 1.4 else 0.0
                    var threshold: Double? = null
                    if (unseenLowerInvalid && morphValid && word.length >= 7 && slipCost <= 1.25 && count >= 20) {
                        threshold = 0.6
                    }
                    found.add(text, CandidateKind.TYPO, log(count) - cost.typo - slipCost - morphPenalty - voicePenalty, typedScore, threshold, slipCost)
                }
                val fuzzy = if (unseenLowerInvalid && word.length >= 8) morphology else null
                if (fuzzy != null && fuzzy.supportsFuzzySearch) {
                    val hasPassing1 = found.map.values.any { cand -> cand.margin >= (cand.threshold ?: settings.threshold[cand.kind]) }
                    if (!hasPassing1) {
                        for (f in fuzzy.fuzzySearch(word, 1, 15)) {
                            if (f.editCost > 1.25) continue
                            if (lexicon.capitalShare(f.word) >= 0.6) continue
                            val marksChanged = foldTr(f.word) != f.word && foldTr(word) != f.word && f.word.length == word.length
                            if (marksChanged && f.editCost > 1.1) continue
                            val eff = effectiveCount(f.word, autofix = true)
                            if (eff < 20) continue
                            val voicePenalty = if (prevIsAcc && isPurelyPassiveVerb(f.word)) 1.4 else 0.0
                            val threshold = if (word.length >= 9 && eff >= 28) 0.6 else 1.5
                            found.add(f.word, CandidateKind.TYPO, log(eff) - cost.typo - f.editCost - voicePenalty, typedScore, threshold, f.editCost)
                        }
                    }
                }
                if (unseenLowerInvalid && word.length >= 6) {
                    val hasPassing = found.map.values.any { cand -> cand.margin >= (cand.threshold ?: settings.threshold[cand.kind]) }
                    if (!hasPassing) addDoubleVowelDrops(word, typedScore, found)
                }
            }
        }
        return ArrayList(found.map.values)
    }

    /** Strict 3-letter typo recovery ("bne" -> "ben", "ane" -> "anne"). */
    private fun addShortWordTypos(
        word: String,
        context: WordContext,
        typedCount: Double,
        typedScore: Double,
        typedLowerCount: Double,
        nextTyped: String?,
        found: Found,
    ) {
        val nextLower = if (!nextTyped.isNullOrEmpty() && !isAllUpper(nextTyped)) lowerTr(nextTyped) else null
        if (!context.prevWord.isNullOrEmpty() && lexicon.pair(context.prevWord, word) > 0) return
        if (!nextLower.isNullOrEmpty() && lexicon.pair(word, nextLower) > 0) return

        val edits = LinkedHashMap<String, Double>()
        fun put(cand: String, slip: Double) {
            if (cand != word && (edits[cand] ?: Double.POSITIVE_INFINITY) > slip) edits[cand] = slip
        }
        val swaps = linkedSetOf("${word[1]}${word[0]}${word[2]}", "${word[0]}${word[2]}${word[1]}")
        for (swap in swaps) put(swap, 0.7)
        for (i in 0..word.length) {
            val before = word.substring(0, i)
            val after = word.substring(i)
            val prev = word.getOrNull(i - 1)
            val at = word.getOrNull(i)
            for (letter in ALPHABET) {
                val isDouble = letter == prev || letter == at
                val slip = if (i == 0) (if (isDouble) 1.8 else 2.3) else if (isDouble) 0.8 else 1.2
                put(before + letter + after, slip)
            }
        }
        if (typedCount == 0.0) {
            for (i in word.indices) {
                val at = word[i]
                for (letter in ALPHABET) {
                    if (letter != at && areNearKeys(letter.toString(), at.toString())) {
                        put(word.substring(0, i) + letter + word.substring(i + 1), if (i == 0) 2.0 else 1.0)
                    }
                }
            }
        }

        val cost = settings.cost
        val base = minOf(typedScore, log(typedLowerCount))
        for ((cand, slip) in edits) {
            val count = lexicon.exactCount(cand)
            val minCount = if (cand in swaps) minOf(1500.0, settings.shortSwapMinCount) else 1500.0
            val ratio = if (cand in swaps && settings.shortSwapMinCount < 1500) 20.0 else 50.0
            if (count < minCount || count < typedCount * ratio) continue
            if (lexicon.capitalShare(cand) >= 0.5 || !isRealWord(cand)) continue
            val pairBonus = if ((!context.prevWord.isNullOrEmpty() && lexicon.pair(context.prevWord, cand) > 0) ||
                (!nextLower.isNullOrEmpty() && lexicon.pair(cand, nextLower) > 0)
            ) 0.8 else 0.0
            found.add(cand, CandidateKind.TYPO, log(count) - cost.typo - slip + pairBonus, base, 1.5)
        }
    }

    /** Recovers glued question particles with a 1-edit slip ("biliyormusunm?" -> "biliyor musun?"). */
    private fun addQuestionParticleTypoSplits(word: String, context: WordContext, typedScore: Double, found: Found) {
        val cost = settings.cost
        for (cut in 3..word.length - 3) {
            val first = word.substring(0, cut)
            val second = word.substring(cut)
            if (second[0] != 'm' || second.length < 3 || second.length > 10 || QUESTION.containsMatchIn(second)) continue
            val firstCount = lexicon.exactCount(first)
            if (firstCount < 10 || lexicon.capitalShare(first) >= 0.5 || !isRealWord(first)) continue
            val qEdits = LinkedHashMap<String, Double>()
            fun putQ(cand: String, slip: Double) {
                if (cand.length >= 2 && (qEdits[cand] ?: Double.POSITIVE_INFINITY) > slip) qEdits[cand] = slip
            }
            for (i in 1 until second.length) {
                val at = second[i]
                val prev = second.getOrNull(i - 1)
                val next = second.getOrNull(i + 1)
                val nearExtra = (prev != null && (at == prev || areNearKeys(at.toString(), prev.toString()))) ||
                    (next != null && (at == next || areNearKeys(at.toString(), next.toString())))
                if (nearExtra) putQ(second.substring(0, i) + second.substring(i + 1), 0.9)
                if (next != null) putQ(second.substring(0, i) + next + at + jsSliceFrom(second, i + 2), 0.7)
                for (ch in "ıiuümnsyzdrke") {
                    if (ch != at && areNearKeys(ch.toString(), at.toString())) putQ(second.substring(0, i) + ch + second.substring(i + 1), 0.9)
                    putQ(second.substring(0, i) + ch + second.substring(i), 1.0)
                }
            }
            for ((cand, slip) in qEdits) {
                val checks = ArrayList<String>().apply { add(cand) }
                if (!context.textHasMarks && !hasTurkishMarks(cand)) {
                    for (v in markVariants(cand, 16)) checks.add(v)
                }
                for (q in checks) {
                    if (QUESTION.containsMatchIn(q) && sameHighVowels(q) && followsHarmony(first, q[1].toString()) &&
                        (context.questionAhead || q.length >= 4)
                    ) {
                        val markPen = if (q == cand) 0.0 else cost.marks
                        found.add("$first $q", CandidateKind.SPLIT, log(firstCount) - cost.split - slip - markPen, typedScore, 2.5)
                    }
                }
            }
        }
    }

    private class GluedPart(val text: String, val count: Double, val marked: Boolean)

    /** Resolves one half of a long glued two-word error (optionally restoring missing Turkish marks). */
    private fun resolveGluedPart(part: String): GluedPart? {
        if (part.length < 4) return null
        if (isRealWord(part)) {
            val count = lexicon.exactCount(part)
            if (count >= 100 && lexicon.capitalShare(part) < 0.45) return GluedPart(part, count, false)
        }
        var bestText: String? = null
        var bestCount = 0.0
        var secondBest = 0.0
        for (v in markVariants(part, 128)) {
            val c = lexicon.exactCount(v)
            if (c < 100 || lexicon.capitalShare(v) >= 0.45 || !isRealWord(v)) continue
            if (bestText == null || c > bestCount) {
                if (bestText != null) secondBest = maxOf(secondBest, bestCount)
                bestText = v
                bestCount = c
            } else {
                secondBest = maxOf(secondBest, c)
            }
        }
        if (bestText != null && (secondBest == 0.0 || bestCount >= secondBest * 10)) return GluedPart(bestText, bestCount, true)
        return null
    }

    /** Splits two glued words ("yapmıyorsunanlamadim" -> "yapmıyorsun anlamadım"). */
    private fun addTwoWordGluedSplits(word: String, typedScore: Double, found: Found) {
        val cost = settings.cost
        for (cut in 4..word.length - 4) {
            val tail = word.substring(cut)
            if (tail.length % 2 == 0 && tail.substring(0, tail.length / 2) == tail.substring(tail.length / 2)) continue
            val left = resolveGluedPart(word.substring(0, cut)) ?: continue
            val right = resolveGluedPart(word.substring(cut)) ?: continue
            if (!isFiniteVerb(left.text) && !isFiniteVerb(right.text) && lexicon.pair(left.text, right.text) < 5) continue
            val markPen = (if (left.marked) cost.marks else 0.0) + (if (right.marked) cost.marks else 0.0)
            val score = minOf(log(left.count), log(right.count)) - cost.split - markPen - 0.8
            found.add("${left.text} ${right.text}", CandidateKind.SPLIT, score, typedScore, 2.5)
        }
    }

    /** Cautious 2-vowel-drop recovery ("gelyorm" -> "geliyorum"). */
    private fun addDoubleVowelDrops(word: String, typedScore: Double, found: Found) {
        val gaps = ArrayList<Int>()
        for (i in 1 until word.length) {
            if (word[i - 1] !in VOWELS && word[i] !in VOWELS) gaps.add(i)
        }
        if (gaps.size < 2 || gaps.size > 5) return
        val cost = settings.cost
        for (a in gaps.indices) {
            val p1 = gaps[a]
            for (b in a + 1 until gaps.size) {
                val p2 = gaps[b]
                val s0 = word.substring(0, p1)
                val s1 = word.substring(p1, p2)
                val s2 = word.substring(p2)
                for (v1 in DROP_VOWELS) {
                    for (v2 in DROP_VOWELS) {
                        val cand = s0 + v1 + s1 + v2 + s2
                        val count = lexicon.exactCount(cand)
                        if (count < 50 || lexicon.capitalShare(cand) >= 0.5 || !isRealWord(cand)) continue
                        found.add(cand, CandidateKind.TYPO, log(count) - cost.typo - 0.8, typedScore, 1.5, 0.8)
                    }
                }
            }
        }
    }

    /** Restores "mi/mu/misin/..." marks from the preceding word's vowels in ASCII-typed sentences. */
    private fun addQuestionHarmony(word: String, context: WordContext, typedScore: Double, nextTyped: String?, found: Found) {
        val prev = context.prevWord
        if (prev.isNullOrEmpty() || prev in TurkishRules.MUSIC_NOTES || !QUESTION.containsMatchIn(word)) return
        if (!nextTyped.isNullOrEmpty() && lowerTr(nextTyped) in TurkishRules.MUSIC_AFTER) return
        val prevValid = if (morphology != null) isRealWord(prev) else lexicon.count(prev) >= 5
        if (!prevValid || lexicon.capitalShare(prev) >= 0.55) return
        val frontLoc = hasFrontLocative(prev)
        val backLoc = hasBackLocative(prev)
        if (frontLoc && backLoc) return
        val lexFront = lexicon.count(prev + "de") + lexicon.count(prev + "te")
        val lexBack = lexicon.count(prev + "da") + lexicon.count(prev + "ta")
        val isInverse = frontLoc || (morphology == null && lexFront >= 3 && lexFront > lexBack)
        val target = TurkishRules.harmonizeQuestionParticle(word, prev, isInverse) ?: return
        val typedPair = lexicon.pair(prev, word)
        val targetPair = lexicon.pair(prev, target)
        if (typedPair > 0 && typedPair >= targetPair) return
        val hasClue = context.questionAhead || QUESTION.find(word)?.groups?.get(2) != null || targetPair > 0
        if (!hasClue) return
        found.add(target, CandidateKind.MARKS, typedScore + maxOf(settings.threshold.marks, 3.0), typedScore)
    }

    /** "birsey" -> "bir şey" from the pair count; "geldinmi", "arenasıda", "diyorki" from grammar and stem. */
    private fun addSplits(form: String, context: WordContext, markCost: Double, isName: Boolean, capitalized: Boolean, found: Found): Boolean {
        val cost = settings.cost
        val glued = lexicon.count(form)
        val formIsReal = morphology != null && isRealWord(form)
        val isProperAtStart = capitalized && lexicon.capitalShare(form) >= 0.5
        var morphParticleHit = false
        for (cut in 2..form.length - 2) {
            val first = form.substring(0, cut)
            val second = form.substring(cut)
            if (second.contains('\'') || second in TurkishRules.NEVER_ALONE) continue
            val pair = lexicon.pair(first, second)
            val foreignProperSplit = isName && morphology != null && (!isRealWord(first) || !isRealWord(second))
            if (pair > 0 && !foreignProperSplit) found.add("$first $second", CandidateKind.SPLIT, log(pair) - cost.split - markCost)
            if (first.contains('\'')) {
                if (glued == 0.0 && !formIsReal && lexicon.count(first) > 0) {
                    val quoteIdx = first.indexOf('\'')
                    val suf = first.substring(quoteIdx + 1)
                    if (second == "ki" && COPULA_SUFFIX.containsMatchIn(suf)) {
                        found.add("$first $second", CandidateKind.SPLIT, maxOf(log(lexicon.count(first)), 3.2) - cost.split - markCost)
                    } else if (ALSO.containsMatchIn(second) && followsHarmony(first, second[1].toString()) && CASE_SUFFIX.containsMatchIn(suf)) {
                        found.add("$first $second", CandidateKind.SPLIT, maxOf(log(lexicon.count(first)), 3.2) - cost.split - markCost)
                    } else {
                        val q = QUESTION.find(second)
                        if (q != null && followsHarmony(first, q.groupValues[1][1].toString()) && sameHighVowels(second) &&
                            (context.questionAhead || q.groups[2] != null)
                        ) {
                            found.add("$first $second", CandidateKind.SPLIT, maxOf(log(lexicon.count(first)), 3.2) - cost.split - markCost)
                        }
                    }
                }
                continue
            }
            // TDK: Noun + etmek compound verbs without sound change are written separately ("farkettim" -> "fark ettim").
            if (!formIsReal && !isName && !isProperAtStart && morphology != null &&
                (second.startsWith("et") || second.startsWith("ed")) &&
                first !in TurkishRules.JOINED_ETMEK_STEMS &&
                ((second.length >= 4 && (first.length >= 4 || first in TurkishRules.SEPARATE_ETMEK_SHORT)) ||
                    (second == "et" && first in TurkishRules.SEPARATE_ETMEK_BARE_IMPERATIVE)) &&
                lexicon.count(first) >= 50 &&
                lexicon.capitalShare(first) < 0.5 &&
                isBareNominalRoot(first) &&
                isVerbFormOf(second, "et")
            ) {
                val base = log(glued)
                val targetScore = maxOf(log(lexicon.count(first)), base + settings.threshold.split + cost.split + 0.1)
                found.add("$first $second", CandidateKind.SPLIT, targetScore - cost.split - markCost, base)
                morphParticleHit = true
                continue
            }
            if (formIsReal || glued >= settings.knownMarked || first.length < 3) continue
            val stem = lexicon.count(first)
            val morphProven = morphology != null && isRealWord(first)

            val question = QUESTION.find(second)
            if (question != null && followsHarmony(first, question.groupValues[1][1].toString()) && sameHighVowels(second)) {
                val hasQuestionClue = context.questionAhead || question.groups[2] != null
                if (hasQuestionClue) {
                    if (morphProven && (stem > 0 || first.length >= 6) && (!isName || lexicon.capitalShare(first) < 0.5) && !isProperAtStart) {
                        val score = (if (glued == 0.0) maxOf(log(stem), 3.2) else log(stem)) - cost.split - markCost
                        found.add("$first $second", CandidateKind.SPLIT, score)
                        if (first.length >= 4) morphParticleHit = true
                    } else if (stem > 0 && !isName) {
                        found.add("$first $second", CandidateKind.SPLIT, log(stem) - cost.split - markCost - 1)
                    }
                } else if (morphProven && !isName && !isProperAtStart && first.length >= 4 && glued < settings.knownWord &&
                    stem > 0 && lexicon.capitalShare(first) < 0.5
                ) {
                    found.add("$first $second", CandidateKind.SPLIT, log(stem) - cost.split - markCost)
                    morphParticleHit = true
                }
                continue
            }

            if (ALSO.containsMatchIn(second) && followsHarmony(first, second[1].toString()) && !isName && !isProperAtStart) {
                if (capitalized && isDerivedLanguageStem(first)) continue
                val voicingTypo = morphology != null && isVoicelessFinal(first) && isRealWord(first + (if (second == "de") "te" else "ta"))
                val inverseHarmonyTypo = morphology != null && second == "da" && hasFrontLocative(first)
                val collapsed = TurkishRules.collapsedDoubledLocative(first, second)
                val doubledLocativeTypo = collapsed != null &&
                    lexicon.count(collapsed) >= 20 &&
                    lexicon.count(collapsed) >= maxOf(stem, 1.0) * 10 &&
                    (morphology == null || isRealWord(collapsed))
                if (voicingTypo || inverseHarmonyTypo || doubledLocativeTypo) continue
                if (morphProven && (stem > 0 || first.length >= 6)) {
                    val score = (if (glued == 0.0) maxOf(log(stem), 3.2) else log(stem)) - cost.split - markCost
                    val impossibleVerbGlue = glued > 0 && glued < settings.knownMarked &&
                        ((pair >= 5 && pair >= glued * 3) || (stem >= glued * 4 && VERB_GLUE_END.containsMatchIn(first)))
                    val threshold = if (impossibleVerbGlue) maxOf(0.7, settings.threshold.split - 1.8) else null
                    found.add("$first $second", CandidateKind.SPLIT, score, threshold = threshold)
                    if (first.length >= 4) morphParticleHit = true
                } else if ((stem > 0 && TurkishRules.NO_LOCATIVE_AFTER.containsMatchIn(first)) ||
                    (morphology != null && glued == 0.0 && first.length >= 8 && LARI_END.containsMatchIn(first))
                ) {
                    val score = if (morphology != null && glued == 0.0 &&
                        ((stem >= 3 && TurkishRules.STRONG_NO_LOCATIVE_AFTER.containsMatchIn(first)) ||
                            (first.length >= 8 && LARI_END.containsMatchIn(first)))
                    ) {
                        maxOf(log(stem), 3.2) - cost.split - markCost
                    } else {
                        log(stem) - cost.split - markCost - 1
                    }
                    found.add("$first $second", CandidateKind.SPLIT, score)
                }
                continue
            }

            if (second == "ki" && first.length >= 4 && !isName && !isProperAtStart) {
                if (morphProven && (stem > 0 || first.length >= 6)) {
                    val score = (if (glued == 0.0) maxOf(log(stem), 3.2) else log(stem)) - cost.split - markCost
                    found.add("$first $second", CandidateKind.SPLIT, score)
                    morphParticleHit = true
                } else if (stem > 0 && FINITE.containsMatchIn(first)) {
                    found.add("$first $second", CandidateKind.SPLIT, log(stem) - cost.split - markCost - 1)
                }
            }
        }
        return morphParticleHit
    }

    /** "Ankaraya" -> "Ankara'ya" when the form is seen, or when "ankara" is a name and "ya" a suffix that takes one. */
    private fun addApostrophes(
        form: String,
        word: String,
        typedCount: Double,
        typedScore: Double,
        markCost: Double,
        atSentenceStart: Boolean,
        prevIsName: Boolean,
        prevCapitalized: Boolean,
        prevWord: String?,
        found: Found,
    ) {
        val cost = settings.cost
        val minName = settings.minName
        val hasMorph = morphology != null
        val formCount = if (form == word) typedCount else lexicon.count(form)
        val typedCaps = Js.round(typedCount * lexicon.capitalShare(word))
        val realWord = isRealWord(word)
        for (cut in 2 until form.length) {
            val stem = form.substring(0, cut)
            val suffix = form.substring(cut)
            val withMark = "$stem'$suffix"
            val seen = lexicon.count(withMark)
            val placeHead = !atSentenceStart && prevCapitalized && TurkishRules.isPlaceApostropheHead(stem, prevWord)
            var blockedCached: Boolean? = null
            val isBlocked = {
                blockedCached ?: (isBlockedApostropheStem(stem, placeHead) || (!placeHead && isInflectedApostropheStem(stem))).also { blockedCached = it }
            }
            val wordTail = jsSliceFrom(word, cut)
            if (placeHead && markCost == 0.0 && suffix == wordTail && TurkishRules.isValidPlaceApostrophe(stem, suffix)) {
                val markCap = if (seen > 0) lexicon.capitalShare(withMark) else 0.0
                val seenCaps = Js.round(seen * markCap)
                if (seen >= 5 && markCap >= 0.65 && seenCaps >= typedCaps * 3) {
                    found.add(withMark, CandidateKind.APOSTROPHE,
                        maxOf(log(seenCaps), log(typedCaps) + settings.threshold.apostrophe + 0.5) - cost.apostrophe,
                        log(typedCaps), maxOf(1.5, settings.threshold.apostrophe - 1.0))
                    continue
                }
                if (seen == 0.0 && typedCaps == 0.0) {
                    found.add(withMark, CandidateKind.APOSTROPHE, settings.threshold.apostrophe + 0.5, 0.0)
                    continue
                }
            }
            if (seen > 0) {
                val markCap = lexicon.capitalShare(withMark)
                val stemCap = lexicon.capitalShare(stem)
                if (atSentenceStart) {
                    if (markCap >= 0.7 && stemCap >= 0.55 && stem !in TurkishRules.TIME_NAMES_NO_START_APOSTROPHE && !isBlocked()) {
                        found.add(withMark, CandidateKind.APOSTROPHE, log(seen) - cost.apostrophe - markCost, typedScore)
                    }
                    continue
                }
                if (markCost == 0.0 || !isBlocked()) {
                    var threshold: Double? = null
                    if (suffix == wordTail && markCap >= 0.8 && typedCount == 0.0 && seen >= 7 && !isBlocked()) {
                        threshold = maxOf(1.5, settings.threshold.apostrophe - 1.0)
                    } else if (!realWord && suffix == wordTail && markCap >= 0.8 && typedCount > 0 && typedCount <= 5 &&
                        seen >= 8 && seen >= typedCount * 4 && lexicon.count(stem) >= 20 && stemCap >= 0.55 && !isBlocked()
                    ) {
                        threshold = maxOf(1.2, settings.threshold.apostrophe - 1.3)
                    }
                    found.add(withMark, CandidateKind.APOSTROPHE, log(seen) - cost.apostrophe - markCost, typedScore, threshold)
                }
                val seenCaps = Js.round(seen * markCap)
                if (seenCaps >= 10 && seenCaps / seen >= 0.5 && stemCap >= 0.5 && !isBlocked()) {
                    val honorificThreshold = if (prevIsName && stem in TurkishRules.HONORIFIC_TITLES) {
                        maxOf(1.2, settings.threshold.apostrophe - 1.3)
                    } else null
                    found.add(withMark, CandidateKind.APOSTROPHE, log(seenCaps) - cost.apostrophe - markCost, log(typedCaps), honorificThreshold)
                }
            }
            if (atSentenceStart) continue
            val effectiveUnseen = formCount == 0.0 || (formCount <= 2 && !realWord && seen >= 7)
            if (!effectiveUnseen || stem.length < 3 || suffix != wordTail) continue
            val stemCount = lexicon.count(stem)
            if (stemCount < 5 || !TurkishRules.isValidGenericApostrophe(stem, suffix, hasMorph) || isBlocked()) continue
            val share = lexicon.capitalShare(stem)
            if (stemCount >= minName) {
                if (suffix.length >= 2 && share >= 0.58) {
                    found.add(withMark, CandidateKind.APOSTROPHE, log(stemCount) - cost.apostrophe - markCost - 0.2, typedScore)
                } else if (suffix.length == 1 && share >= 0.75) {
                    found.add(withMark, CandidateKind.APOSTROPHE, log(stemCount) - cost.apostrophe - markCost - 1.2, typedScore)
                } else if (hasMorph && !realWord && !isRealWord(stem) && stem.length >= 4 && stemCount >= 25 && share >= 0.2 && suffix.length >= 3) {
                    found.add(withMark, CandidateKind.APOSTROPHE, log(stemCount) - cost.apostrophe - markCost - 0.2, typedScore)
                }
            } else if (hasMorph && formCount == 0.0 && !realWord && !isRealWord(stem) && stem.length >= 4 && share >= 0.55 && suffix.length >= 2) {
                val firstSuffixVowel = suffix.firstOrNull { it in VOWELS }
                if (suffix.length >= 3 || firstSuffixVowel == null || followsHarmony(stem, firstSuffixVowel.toString())) {
                    found.add(withMark, CandidateKind.APOSTROPHE, maxOf(log(stemCount), 3.2) - cost.apostrophe - markCost - 0.2, typedScore)
                }
            }
        }
    }

    /** "hiç bir" -> "hiçbir", "oysa ki" -> "oysaki", "ev de" -> "evde", "vaz geçtim" -> "vazgeçtim", "ann e" -> "anne". */
    private fun joinCandidate(word: String, next: String, typed: String = word, nextIsolated: Boolean = true): Candidate? {
        if (word.contains('\'') || next.contains('\'')) return null
        if (morphology != null && typed == word && nextIsolated && next !in TurkishRules.JOIN_SECOND && !QUESTION.containsMatchIn(next)) {
            val wInvalid = !isRealWord(word)
            val nInvalid = !isRealWord(next)
            if ((wInvalid || (nInvalid && next.length >= 2)) && (next.length >= 2 || wInvalid)) {
                val joined = word + next
                if (joined.length >= 4 && lexicon.capitalShare(joined) < 0.5 && isRealWord(joined)) {
                    val count = lexicon.exactCount(joined)
                    val pair = lexicon.pair(word, next)
                    if (count >= 50 && count >= maxOf(pair, 1.0) * 50) {
                        val wLower = Js.round(lexicon.count(word) * (1 - lexicon.capitalShare(word)))
                        val nLower = Js.round(lexicon.count(next) * (1 - lexicon.capitalShare(next)))
                        if ((!wInvalid || wLower * 5 < count) && (!nInvalid || nLower * 5 < count)) {
                            return Candidate(joined, CandidateKind.JOIN, log(count) - settings.cost.join, log(pair), true, 2.5)
                        }
                    }
                }
            }
        }
        val verbRules = TurkishRules.COMPOUND_VERB_JOINS[word]
        if (verbRules != null && morphology != null) {
            for (rule in verbRules) {
                val startsAux = next.startsWith(rule.auxStem) || (rule.auxStem == "et" && next.startsWith("ed"))
                if (!startsAux || !isVerbFormOf(next, rule.auxStem)) continue
                val joined = rule.prefix + next
                if (!isRealWord(joined)) continue
                val pair = lexicon.pair(word, next)
                if (if (rule.strictZeroPair) pair > 0 else pair > 5) continue
                val count = lexicon.count(joined)
                if (count == 0.0) continue
                return Candidate(joined, CandidateKind.JOIN,
                    maxOf(log(count), log(pair) + settings.threshold.join + 0.5) - settings.cost.join, log(pair), true)
            }
        }
        if (word == "her" && next != "hangi" && next != "kes") return null
        if (word !in TurkishRules.JOIN_FIRST && next !in TurkishRules.JOIN_SECOND) return null
        val joined = word + next
        val count = lexicon.count(joined)
        if (count == 0.0) return null
        if (lexicon.capitalShare(joined) >= 0.5) return null
        val isSombahcemi = next == "ki" && word in TurkishRules.SOMBAHCEMI_KI
        if (morphology != null && isRealWord(word) && !isRealWord(joined) && !isSombahcemi) return null
        if (ALSO.containsMatchIn(next)) {
            if (isVoicelessFinal(word) || POSSESSIVE_GENITIVE_END.containsMatchIn(word)) return null
            if (morphology == null && !followsHarmony(word, next[1].toString())) return null
        }
        if ((next == "te" || next == "ta") && word in TurkishRules.TE_TA_SKIP) return null
        val pair = lexicon.pair(word, next)
        val extra = if (ALSO.containsMatchIn(next)) settings.deDaJoinCost else 0.0
        var threshold: Double? = null
        if (isSombahcemi && pair == 0.0) {
            threshold = maxOf(1.0, settings.threshold.join - 1.5)
        } else if (next == "ki" && DA_END.containsMatchIn(word) && pair <= 1 && (morphology == null || isRealWord(joined))) {
            threshold = maxOf(1.8, settings.threshold.join - 0.7)
        } else if ((next == "te" || next == "ta") && pair == 0.0 &&
            (if (morphology != null) isRealWord(joined) else isVoicelessFinal(word))
        ) {
            threshold = maxOf(2.0, settings.threshold.join - 0.5)
        }
        return Candidate(joined, CandidateKind.JOIN, log(count) - settings.cost.join - extra, log(pair), true, threshold)
    }

    /** Count of the longest shorter prefix (4+ letters) that is itself a seen real word. */
    private fun stemCount(text: String): Double {
        for (end in text.length - 1 downTo 4) {
            val stem = text.substring(0, end)
            val count = lexicon.exactCount(stem)
            if (count > 0 && isRealWord(stem)) return count
        }
        return 0.0
    }

    /** Observed count combined with the morphological generative prior (corrector.ts effectiveCount). */
    private fun effectiveCount(cand: String, autofix: Boolean): Double {
        val obs = lexicon.exactCount(cand)
        val prior = morphology?.priorCount(cand) ?: 0.0
        if (prior <= 0) return obs
        if (!autofix) {
            val priorEst = 0.65 * JsPow.pow(prior, 0.78)
            return maxOf(obs, priorEst) + minOf(obs, priorEst) * 0.25
        }
        val rawPrior = 0.5 * JsPow.pow(prior, 0.82)
        val cappedPrior = if (obs == 0.0) minOf(45.0, rawPrior) else minOf(120.0, rawPrior)
        return maxOf(obs, cappedPrior)
    }

    private fun isUnambiguousAccusative(word: String): Boolean {
        val analyses = morphology?.analyze(word)
        if (analyses.isNullOrEmpty()) return false
        return analyses.all { it.morphemes.contains("Acc") }
    }

    private fun isPurelyPassiveVerb(word: String): Boolean {
        val analyses = morphology?.analyze(word)
        if (analyses.isNullOrEmpty()) return false
        val finite = analyses.filter { a -> a.pos == "Verb" || a.morphemes.any { it in FINITE_VERB_MORPHEMES } }
        if (finite.isEmpty()) return false
        return finite.all { it.morphemes.contains("Pass") || it.morphemes.contains("Acquire") }
    }

    private fun oneEdit(word: String, unseenLowerInvalid: Boolean = false): LinkedHashMap<String, Double> {
        val edits = LinkedHashMap<String, Double>()
        val endCost = if (unseenLowerInvalid) minOf(settings.typoEndCost, 0.5) else settings.typoEndCost
        fun put(text: String, slip: Double, position: Int, finalDelPenalty: Double = 0.0) {
            val atEnd = if (position >= word.length - settings.typoEndWindow) endCost else 0.0
            if (!unseenLowerInvalid && word.length >= 6 && position >= word.length - 1) return
            val atStart = if (position == 0) 1.5 else 0.0
            val total = slip + atEnd + atStart + finalDelPenalty
            if (text.isNotEmpty() && (edits[text] ?: Double.POSITIVE_INFINITY) > total) edits[text] = total
        }
        for (i in 0..word.length) {
            val before = word.substring(0, i)
            val at = word.getOrNull(i)
            val after = jsSliceFrom(word, i + 1)
            val previous = word.getOrNull(i - 1)
            if (at != null) {
                val following = word.getOrNull(i + 1)
                val nearExtra = (previous != null && (at == previous || areNearKeys(at.toString(), previous.toString()))) ||
                    (following != null && (at == following || areNearKeys(at.toString(), following.toString())))
                val isFinalNonDupDelete = i == word.length - 1 && at != previous
                val deliberate = unseenLowerInvalid && "çğışöü".indexOf(at) >= 0 && at != previous && at != following
                val finalDelPen = if (isFinalNonDupDelete && word.length >= 6) (if (nearExtra) 1.4 else 2.5) else 0.0
                val farExtra = if (unseenLowerInvalid) settings.typoFarExtra else 2.3
                put(before + after, if (deliberate) maxOf(farExtra, 5.0) else if (nearExtra) 0.9 else farExtra, i, finalDelPen)
                if (following != null) put(before + following + at + jsSliceFrom(word, i + 2), 0.7, i)
            }
            val betweenConsonants = previous != null && at != null && previous !in VOWELS && at !in VOWELS
            for (letter in ALPHABET) {
                if (at != null && letter != at) {
                    if (areNearKeys(letter.toString(), at.toString())) put(before + letter + after, 0.8, i)
                    else if ("$at$letter" in VOICING_PAIRS) put(before + letter + after, 1.8, i)
                    else if (unseenLowerInvalid && settings.typoVowelSwap > 0 && at in VOWELS && letter in VOWELS) {
                        put(before + letter + after, settings.typoVowelSwap, i)
                    }
                }
                val insertSlip = if (betweenConsonants && letter in VOWELS) 0.6 else 1.0
                put(before + letter + word.substring(i), insertSlip, i)
            }
        }
        edits.remove(word)
        return edits
    }

    companion object {
        /** knownFix's "keep" sentinel: a contraction typed on purpose stays as typed. */
        private val KEEP = WordFix("", CandidateKind.KNOWN, 0.0, false)

        private val VOICING_PAIRS = setOf("dt", "td", "bp", "pb", "cç", "çc", "gk", "kg", "gğ", "ğg")
        private const val VOWEL_CHARS = "aeıioöuü"
        private val VOWELS = object : AbstractSet<Char>() {
            override val size = VOWEL_CHARS.length
            override fun iterator() = VOWEL_CHARS.toList().iterator()
            override fun contains(element: Char) = VOWEL_CHARS.indexOf(element) >= 0
        }
        private val DROP_VOWELS = charArrayOf('a', 'e', 'ı', 'i', 'o', 'u', 'ü')
        private val FINITE_VERB_MORPHEMES = setOf("Prog1", "Prog2", "Past", "Narr", "Fut", "Aor", "Opt", "Desr", "Neces", "Imp")
        private val PRONOUN_DE = mapOf("bende" to "A1sg", "sende" to "A2sg", "bizde" to "A1pl", "sizde" to "A2pl")
        private val NON_FINITE_DERIVATIONS = setOf("PastPart", "NarrPart", "FutPart", "PresPart", "AorPart", "Inf1", "Inf2", "Inf3")
        private val TOKEN = Js.re("[${Turkish.LETTERS}]+(?:['’][${Turkish.LETTERS}]+)?|\\s+|.", "gu")
        private val STARTS_WITH_LETTER = Js.re("^\\p{L}")
        private val SENTENCE_END = setOf(".", "!", "?", ":", "\n")
        private val FIXED_KI_WORDS = setOf("oysaki", "halbuki", "mademki", "meğerki", "illaki", "sanki", "belki", "çünkü")
        private val MI_TAIL = Js.re("^m[ıiuü]$")
        private const val ASCII_EVIDENCE_COUNT = 50.0
        private val BLOCKED_STEM_MORPHEMES = setOf("A3pl", "Abl", "Loc", "Ins", "Equ", "Cop", "With", "Without", "Ness", "Agt", "Rel")
        private val NOMINAL_PERSONAL_AGREEMENT = setOf("A1sg", "A2sg", "A1pl", "A2pl")

        private val CA_END = Js.re("[cç][ae]$")
        private val DIGIT = Js.re("\\d")
        private val GLUE = Js.re("[@/#_\\\\\\d-]")
        private val ANY_LETTER = Js.re("\\p{L}")
        private val ANY_VOWEL = Js.re("[aeıioöuüâîû]")
        private val UNSPLIT_QUESTION =
            Js.re("^(.{3,})(m[iıuü](?:y?[iıuü]m|s[iıuü]n|y?[iıuü]z|s[iıuü]n[iıuü]z|d[iıuü]r|d[iıuü]|ym[iıuü]ş|ys[ae]|yd[iıuü]|yken)?)$")
        private val COPULA_SUFFIX = Js.re("^(?:[dt][ıiuü]r|y?d[ıiuü])$")
        private val CASE_SUFFIX = Js.re("^(?:[dt][ae]n?|n[ıiuü]n|y[aeıiuü]|y?l[ae])$")
        private val VERB_GLUE_END = Js.re("(?:s[ae]|yor|m[ıiuü]ş|[ae]c[ae]k)$")
        private val LARI_END = Js.re("l[ae]r[ıi]$")
        private val POSSESSIVE_GENITIVE_END = Js.re("(?:[ıiuü]n[ıiuü]z|[ıiuü]m[ıiuü]z)[ıiuü]n$")
        private val DA_END = Js.re("[dt][ae]$")
        private val SPACE_OR_QUOTE = Js.re("[ ']")
        private val SPACE_OR_QUOTES = Js.re("[ '’]")
        private val FOREIGN_LETTER = Js.re("[qwxâîû]")
        private val OOV_NOMINAL_SUFFIX = Js.re(
            "^(?:l[ae]r(?:(?:[ıiuü]m(?:[ıiuü]z)?|[ıiuü]n(?:[ıiuü]z)?|[ıiuü])(?:n?[dt][ae]n?|n?[dt][ae]ki|n?[aeıiuü]|n[ıiuü]n|y?l[ae])?|[dt][ae]n?|[dt][ae]ki|[ıiuü]n|[aeıiuü]|l[ae])?|(?:[ıiuü]m(?:[ıiuü]z)?|[ıiuü]n(?:[ıiuü]z)?|s?[ıiuü])(?:n?[dt][ae]n?|n?[dt][ae]ki|n?[aeıiuü]|n[ıiuü]n|y?l[ae])?|[dt][ae]n?|[dt][ae]ki|n?[ıiuü]n|y?[aeıiuü]|y?l[ae]|l[ıiuü]k?)(?:[dt][ıiuü]r|y?[dt][ıiuü]|y?m[ıiuü]ş)?$",
        )
        private val FOREIGN_TAXONOMIC_SUFFIX = Js.re(
            "(?:idae|aceae|inae|formes|ensis|oides|phyllus|flora|saurus|stoma|poda|comulus|ischer|lichkeit|hausen|shire|burgh|stadt|field|worth|ingham)$",
        )

        private fun log(count: Double): Double = StrictMath.log(count + 1)

        /** JS comparator result for a numeric difference (NaN and ±0 give 0, like Array.prototype.sort). */
        private fun jsCompare(diff: Double): Int = if (diff > 0) 1 else if (diff < 0) -1 else 0

        /** JS `s.slice(start, end)` for 0 ≤ start; end clamped, negative end counts from the end. */
        internal fun jsSlice(s: String, start: Int, end: Int): String {
            val e = if (end < 0) maxOf(0, s.length + end) else minOf(end, s.length)
            val b = minOf(start, s.length)
            return if (b >= e) "" else s.substring(b, e)
        }

        internal fun jsSliceFrom(s: String, start: Int): String = if (start >= s.length) "" else s.substring(start)

        fun tokenize(text: String): List<Token> = TOKEN.findAll(text).map { match ->
            val value = match.value
            Token(value, match.range.first, match.range.first + value.length, STARTS_WITH_LETTER.containsMatchIn(value))
        }.toList()

        private fun lastSpaceWord(value: String): String {
            val space = value.lastIndexOf(' ')
            return if (space == -1) value else value.substring(space + 1)
        }

        /** Copies the typed word's capital letters onto a replacement that only adds spaces, apostrophes or marks. */
        private fun keepCase(typed: String, replacement: String): String {
            fun plain(text: String) = SPACE_OR_QUOTE.replace(text, "")
            if (plain(lowerTr(typed)).length != plain(replacement).length) return matchCase(typed, replacement)
            val typedLetters = SPACE_OR_QUOTES.replace(typed, "")
            var index = 0
            val output = StringBuilder()
            var i = 0
            while (i < replacement.length) {
                val cp = replacement.codePointAt(i)
                val n = Character.charCount(cp)
                val char = replacement.substring(i, i + n)
                i += n
                if (char == " " || char == "'") {
                    output.append(char)
                    continue
                }
                val original = if (index < typedLetters.length) typedLetters.substring(index, index + 1) else ""
                index++
                output.append(if (original != lowerTr(original)) upperTr(char) else char)
            }
            return output.toString()
        }

        private fun foldTr(word: String): String {
            val sb = StringBuilder(word.length)
            for (c in word) {
                sb.append(
                    when (c) {
                        'ç' -> 'c'; 'ğ' -> 'g'; 'ı' -> 'i'; 'ö' -> 'o'; 'ş' -> 's'; 'ü' -> 'u'; 'â' -> 'a'; 'î' -> 'i'; 'û' -> 'u'
                        else -> c
                    },
                )
            }
            return sb.toString()
        }
    }
}
