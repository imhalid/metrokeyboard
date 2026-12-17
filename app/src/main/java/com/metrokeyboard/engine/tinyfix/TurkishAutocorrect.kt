package com.metrokeyboard.engine.tinyfix

import android.content.res.AssetManager
import com.metrokeyboard.engine.tinyfix.context.ContextScorer
import com.metrokeyboard.engine.tinyfix.morphology.TurkishMorphology
import java.nio.ByteBuffer

/**
 * Keyboard-facing adapter over [Corrector], ported from tinyfix-tr pkg/src/engine.ts (TdkaiEngine): check() /
 * inspect() with an optional range, CAREFUL/BALANCED modes, kind filter, code ranges, ignore list, and the optional
 * sentence-context model ([contextScorer], engine.ts contextSession) used when a call passes `context = true`.
 *
 * Cost: without context a call is ~0.3–0.6 ms per sentence on a desktop JVM (fine per word at space). With context
 * the corrector batches one or two model calls per text, ~10–30 ms per ambiguous word on a desktop JVM single-thread
 * (see PORT_STATUS.md): run those on a background worker (sentence end / typing pause), not on the UI thread.
 * Not thread-safe: use one instance on one worker (like Suggester); the scorer is used from that thread only.
 */
class TurkishAutocorrect(
    lexicon: Lexicon,
    known: KnownMisspellings,
    morphology: TurkishMorphology?,
    mode: Mode = Mode.CAREFUL,
    ignored: Iterable<String> = emptyList(),
    /** Sentence-context model (e.g. [TinyfixAssets.contextModel]); may be attached later, null to turn it off. */
    var contextScorer: ContextScorer? = null,
) {
    enum class Mode(val settings: Settings) { CAREFUL(Settings.CAREFUL), BALANCED(Settings.BALANCED) }

    /** engine.ts FixKind (Turkish ids of the npm package). */
    enum class FixKind(val id: String) {
        TURKCE_KARAKTER("turkce-karakter"), KESME("kesme"), BITISIK_AYRI("bitisik-ayri"),
        YAZIM("yazim"), NOKTALAMA("noktalama"), KISALTMA("kisaltma"),
    }

    /** "kelime": only the word itself decided it; "baglam": neighbours or pair counts did. */
    enum class FixScope(val id: String) { KELIME("kelime"), BAGLAM("baglam") }

    /** A change for [from, to) (UTF-16 offsets of the checked text). */
    data class Fix(
        val from: Int,
        val to: Int,
        val original: String,
        val replacement: String,
        val kind: FixKind,
        /** 0–1, from the margin. */
        val confidence: Double,
        val scope: FixScope,
        val byContext: Boolean = false,
    )

    /** A flagged word with up to 5 ranked suggestions. */
    data class Flag(val from: Int, val to: Int, val original: String, val suggestions: List<String>, val reason: FlagReason)

    class InspectResult(val fixes: List<Fix>, val flags: List<Flag>)

    private val corrector = Corrector(lexicon, mode.settings, known, morphology?.let { MorphologyValidator(it) })
    private val ignoredWords = HashSet<String>()

    var mode: Mode = mode
        set(value) {
            field = value
            corrector.settings = value.settings
        }

    init {
        for (word in ignored) ignore(word)
    }

    fun ignore(word: String) {
        val normalized = normalizeIgnoredWord(word)
        if (normalized.isNotEmpty()) ignoredWords.add(normalized)
    }

    fun unignore(word: String) {
        val normalized = normalizeIgnoredWord(word)
        if (normalized.isNotEmpty()) ignoredWords.remove(normalized)
    }

    fun isIgnored(word: String): Boolean = normalizeIgnoredWord(word) in ignoredWords

    /** True when a context model is attached (engine.ts hasContext). */
    val hasContext: Boolean get() = contextScorer != null

    /** A word that an earlier pass rewrote as a typo: [from, to) now holds the replacement of [original]. */
    data class PriorTypo(val from: Int, val to: Int, val original: String)

    private fun options(autoMarked: List<IntArray>, priorTypoOriginals: List<PriorTypo>) = CorrectOptions(
        autoMarked = autoMarked,
        priorTypoOriginals = priorTypoOriginals.map { Correction(it.from, it.to, it.original, "", CandidateKind.TYPO, 0.0) },
    )

    /**
     * Fixes for [text]. [rangeFrom, rangeTo) keeps only fixes overlapping that span (e.g. the word just typed);
     * [kinds] keeps only those kinds (also turns contractions/sentence rules on or off like engine.ts settingsFor);
     * [autoMarked] are spans whose Turkish letters autocorrect inserted. With [context] (and a [contextScorer])
     * ambiguities are decided in sentence context (correctAsync); [priorTypoOriginals] lets that pass revisit words
     * an earlier per-word pass already rewrote as typos ("hber" -> "her" may become "haber").
     */
    fun check(
        text: String,
        rangeFrom: Int = -1,
        rangeTo: Int = -1,
        kinds: Set<FixKind>? = null,
        mode: Mode? = null,
        autoMarked: List<IntArray> = emptyList(),
        context: Boolean = false,
        priorTypoOriginals: List<PriorTypo> = emptyList(),
    ): List<Fix> {
        if (text.isEmpty()) return emptyList()
        val hasRange = rangeFrom >= 0 && rangeTo >= 0
        if (hasRange && rangeFrom >= rangeTo) return emptyList()
        if (kinds != null && kinds.isEmpty()) return emptyList()
        corrector.settings = settingsFor(mode ?: this.mode, kinds)
        val scorer = if (context) contextScorer else null
        val corrections = try {
            if (scorer != null) corrector.correctWithContext(text, scorer, options(autoMarked, priorTypoOriginals)).corrections
            else corrector.correct(text, CorrectOptions(autoMarked = autoMarked)).corrections
        } finally {
            corrector.settings = this.mode.settings
        }
        return filterCorrections(text, corrections, if (hasRange) rangeFrom else -1, rangeTo, kinds)
    }

    /**
     * Fixes plus flags: untouched suspicious words (rejected by morphology, or very rare next to a much stronger
     * word) with up to 5 ranked suggestions. With [context] the suggestions are re-ranked in sentence context.
     */
    fun inspect(
        text: String,
        rangeFrom: Int = -1,
        rangeTo: Int = -1,
        kinds: Set<FixKind>? = null,
        mode: Mode? = null,
        autoMarked: List<IntArray> = emptyList(),
        context: Boolean = false,
        priorTypoOriginals: List<PriorTypo> = emptyList(),
    ): InspectResult {
        if (text.isEmpty()) return InspectResult(emptyList(), emptyList())
        val hasRange = rangeFrom >= 0 && rangeTo >= 0
        if (hasRange && rangeFrom >= rangeTo) return InspectResult(emptyList(), emptyList())
        if (kinds != null && kinds.isEmpty()) return InspectResult(emptyList(), emptyList())
        corrector.settings = settingsFor(mode ?: this.mode, kinds)
        val scorer = if (context) contextScorer else null
        val result = try {
            if (scorer != null) corrector.inspectWithContext(text, scorer, options(autoMarked, priorTypoOriginals))
            else corrector.inspect(text, CorrectOptions(autoMarked = autoMarked))
        } finally {
            corrector.settings = this.mode.settings
        }
        val from = if (hasRange) rangeFrom else -1
        return InspectResult(
            filterCorrections(text, result.corrections, from, rangeTo, kinds),
            filterFlags(text, result.flags, result.corrections, from, rangeTo, kinds),
        )
    }

    private fun filterCorrections(text: String, corrections: List<Correction>, rangeFrom: Int, rangeTo: Int, kindFilter: Set<FixKind>?): List<Fix> {
        if (corrections.isEmpty()) return emptyList()
        val codeRanges = findCodeRanges(text)
        val fixes = ArrayList<Fix>()
        var lastEnd = -1
        for (correction in corrections) {
            if (correction.original == correction.replacement) continue
            if (correction.start < lastEnd) continue
            if (rangeFrom >= 0 && !(correction.start < rangeTo && correction.end > rangeFrom)) continue
            if (codeRanges.isNotEmpty() && codeRanges.any { correction.start < it[1] && correction.end > it[0] }) continue
            if (normalizeIgnoredWord(correction.original) in ignoredWords) continue
            val kind = mapCorrectionKind(correction)
            if (kindFilter != null && kind !in kindFilter) continue
            fixes.add(
                Fix(correction.start, correction.end, correction.original, correction.replacement, kind,
                    marginToConfidence(correction.margin), correctionScope(correction), correction.kind == CandidateKind.CONTEXT),
            )
            lastEnd = correction.end
        }
        return fixes
    }

    private fun filterFlags(
        text: String,
        rawFlags: List<SpellFlag>,
        rawCorrections: List<Correction>,
        rangeFrom: Int,
        rangeTo: Int,
        kindFilter: Set<FixKind>?,
    ): List<Flag> {
        if (rawFlags.isEmpty()) return emptyList()
        if (kindFilter != null && FixKind.YAZIM !in kindFilter) return emptyList()
        val codeRanges = findCodeRanges(text)
        val flags = ArrayList<Flag>()
        var lastEnd = -1
        for (flag in rawFlags) {
            if (flag.start < lastEnd) continue
            if (rangeFrom >= 0 && !(flag.start < rangeTo && flag.end > rangeFrom)) continue
            if (codeRanges.isNotEmpty() && codeRanges.any { flag.start < it[1] && flag.end > it[0] }) continue
            if (normalizeIgnoredWord(flag.original) in ignoredWords) continue
            if (rawCorrections.any { c -> c.original != c.replacement && flag.start < c.end && flag.end > c.start }) continue
            flags.add(Flag(flag.start, flag.end, flag.original, flag.suggestions.take(5), flag.reason))
            lastEnd = flag.end
        }
        return flags
    }

    companion object {
        /** Loads from the three data files (lexicon.bin, morph.bin as ByteBuffers — may be memory-mapped — and known.tsv). */
        fun load(lexicon: ByteBuffer, morphology: ByteBuffer?, knownTsv: String, mode: Mode = Mode.CAREFUL): TurkishAutocorrect =
            TurkishAutocorrect(
                Lexicon.fromBinary(lexicon),
                KnownMisspellings.fromTsv(knownTsv),
                morphology?.let { TurkishMorphology.fromBinary(it) },
                mode,
            )

        /** Loads assets/tinyfix/ (see [TinyfixAssets]). Call on a worker thread. */
        fun load(assets: AssetManager, mode: Mode = Mode.CAREFUL): TurkishAutocorrect =
            load(TinyfixAssets.map(assets, "lexicon.bin"), TinyfixAssets.map(assets, "morph.bin"), TinyfixAssets.text(assets, "known.tsv"), mode)

        /** engine.ts settingsFor: contractions only when asked for; sentence rules unless a kind filter leaves them out. */
        fun settingsFor(mode: Mode, kinds: Set<FixKind>?): Settings = mode.settings.copy(
            contractions = kinds?.contains(FixKind.KISALTMA) ?: false,
            sentenceCase = kinds?.contains(FixKind.NOKTALAMA) ?: true,
        )

        private val FENCED_CODE = Regex("```[\\s\\S]*?(?:```|\\z)")
        private val INLINE_CODE = Js.re("`[^`\\n]*(?:`|$)", "m")
        private val WHITESPACE = Js.re("\\s+")

        fun findCodeRanges(text: String): List<IntArray> {
            if (!text.contains('`')) return emptyList()
            val ranges = ArrayList<IntArray>()
            for (pattern in listOf(FENCED_CODE, INLINE_CODE)) {
                for (match in pattern.findAll(text)) ranges.add(intArrayOf(match.range.first, match.range.first + match.value.length))
            }
            return ranges
        }

        fun correctionScope(correction: Correction): FixScope {
            if (correction.kind == CandidateKind.JOIN || correction.kind == CandidateKind.SPLIT ||
                correction.kind == CandidateKind.CONTEXT || correction.kind == CandidateKind.PUNCT
            ) {
                return FixScope.BAGLAM
            }
            return if (correction.original.contains(' ')) FixScope.BAGLAM else FixScope.KELIME
        }

        private fun fold(value: String): String {
            val lower = Turkish.lowerTr(value)
            val sb = StringBuilder(lower.length)
            for (c in lower) {
                val i = "çğıöşüâîû".indexOf(c)
                sb.append(if (i >= 0) "cgiosuaiu"[i] else c)
            }
            return sb.toString()
        }

        fun mapCorrectionKind(correction: Correction): FixKind = when (correction.kind) {
            CandidateKind.MARKS -> FixKind.TURKCE_KARAKTER
            CandidateKind.APOSTROPHE -> FixKind.KESME
            CandidateKind.SPLIT, CandidateKind.JOIN -> FixKind.BITISIK_AYRI
            CandidateKind.TYPO -> FixKind.YAZIM
            CandidateKind.CONTRACTION -> FixKind.KISALTMA
            CandidateKind.PUNCT -> FixKind.NOKTALAMA
            CandidateKind.CONTEXT, CandidateKind.KNOWN -> {
                val originalHasSpace = correction.original.contains(' ')
                val replacementHasSpace = correction.replacement.contains(' ')
                fun strip(value: String) = WHITESPACE.replace(Turkish.lowerTr(value), "")
                when {
                    originalHasSpace != replacementHasSpace -> FixKind.BITISIK_AYRI
                    strip(correction.original) == strip(correction.replacement) -> FixKind.BITISIK_AYRI
                    fold(correction.original) == fold(correction.replacement) -> FixKind.TURKCE_KARAKTER
                    else -> FixKind.YAZIM
                }
            }
        }

        /** The natural-log margin as a 0–1 confidence (engine.ts marginToConfidence). */
        fun marginToConfidence(margin: Double): Double {
            if (!margin.isFinite()) return if (margin > 0) 1.0 else 0.0
            val raw = 1 / (1 + StrictMath.exp(-margin / 2))
            return minOf(1.0, maxOf(0.0, Js.round(raw * 1000) / 1000))
        }

        private fun normalizeIgnoredWord(word: String): String = Turkish.lowerTr(Js.trim(word))

        /** Applies fixes to text; throws on overlapping or mismatching fixes (engine.ts applyFixes). */
        fun applyFixes(text: String, fixes: List<Fix>): String {
            if (fixes.isEmpty()) return text
            val ordered = fixes.sortedBy { it.from }
            val output = StringBuilder()
            var cursor = 0
            for (fix in ordered) {
                require(fix.from >= 0 && fix.to >= fix.from && fix.to <= text.length) { "invalid fix range [${fix.from}, ${fix.to})" }
                require(fix.from >= cursor) { "overlapping fixes (${fix.from} < $cursor)" }
                val actual = text.substring(fix.from, fix.to)
                require(actual == fix.original) { "expected \"${fix.original}\" at ${fix.from}, found \"$actual\"" }
                output.append(text, cursor, fix.from).append(fix.replacement)
                cursor = fix.to
            }
            return output.append(text, cursor, text.length).toString()
        }
    }
}
