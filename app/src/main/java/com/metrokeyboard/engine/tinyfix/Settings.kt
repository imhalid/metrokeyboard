package com.metrokeyboard.engine.tinyfix

/** One number per [CandidateKind] (corrector.ts `Record<CandidateKind, number>`). */
data class KindTable(
    val marks: Double,
    val apostrophe: Double,
    val split: Double,
    val join: Double,
    val typo: Double,
    val known: Double,
    val context: Double,
    val contraction: Double,
    val punct: Double,
) {
    operator fun get(kind: CandidateKind): Double = when (kind) {
        CandidateKind.MARKS -> marks
        CandidateKind.APOSTROPHE -> apostrophe
        CandidateKind.SPLIT -> split
        CandidateKind.JOIN -> join
        CandidateKind.TYPO -> typo
        CandidateKind.KNOWN -> known
        CandidateKind.CONTEXT -> context
        CandidateKind.CONTRACTION -> contraction
        CandidateKind.PUNCT -> punct
    }
}

/** Per-regime additive offsets on top of threshold.context (used by the context pass). */
data class ContextOffsets(
    val marksAscii: Double? = null,
    val marksMarked: Double? = null,
    val marksMarkedOnMarked: Double? = null,
    val deDaSplit: Double? = null,
    val deDaJoin: Double? = null,
    val kiSplit: Double? = null,
    val kiJoin: Double? = null,
    val miSplit: Double? = null,
    val miJoin: Double? = null,
)

/** Port of corrector.ts `Settings`; see the TypeScript doc comments for each field. */
data class Settings(
    /** Minimum margin per kind of change. Higher is more careful. */
    val threshold: KindTable,
    /** Fixed cost of each kind of change, subtracted from the candidate's score. */
    val cost: KindTable,
    /** The best candidate must beat the runner-up (a different text) by this much. */
    val ambiguity: Double,
    /** Words seen less often than this may be slips of the fingers. */
    val knownWord: Double,
    /** Spell out spoken-style contractions ("noldu" -> "ne oldu"). */
    val contractions: Boolean,
    /** Missing space after a sentence end + sentence-start capitals + TDK proper-name rules (sentence.ts). */
    val sentenceCase: Boolean,
    val typoInvalidThreshold: Double,
    val deDaJoinCost: Double,
    val typoEndWindow: Double,
    val typoEndCost: Double,
    val typoFarExtra: Double,
    val typoVowelSwap: Double,
    val typoStemShare: Double,
    val shortSwapMinCount: Double,
    val contextWord: Double,
    val contextVeto: Double,
    val contextTypoOverride: Double? = null,
    val contextTypoAmbigGap: Double? = null,
    val contextTypoAmbigVsTyped: Double? = null,
    val contextTypoRescue: Double? = null,
    val contextNameThreshold: Double? = null,
    val contextOffsets: ContextOffsets? = null,
    val knownMarked: Double,
    val markedOverride: Double,
    val minName: Double,
) {
    companion object {
        /** corrector.ts CAREFUL: the validated default thresholds. */
        val CAREFUL = Settings(
            threshold = KindTable(marks = 2.5, apostrophe = 2.5, split = 2.5, join = 2.5, typo = 3.0, known = 1.0, context = 3.0, contraction = 1.0, punct = 1.0),
            cost = KindTable(marks = 0.5, apostrophe = 0.5, split = 0.5, join = 0.5, typo = 2.0, known = 0.0, context = 0.0, contraction = 0.0, punct = 0.0),
            ambiguity = 1.0,
            knownWord = 3.0,
            contractions = false,
            sentenceCase = false,
            typoInvalidThreshold = 1.5,
            deDaJoinCost = 0.0,
            typoEndWindow = 2.0,
            typoEndCost = 1.0,
            typoFarExtra = 3.0,
            typoVowelSwap = 1.2,
            typoStemShare = 0.0,
            shortSwapMinCount = 300.0,
            contextWord = 5.0,
            contextVeto = 6.0,
            contextTypoOverride = 1.2,
            contextTypoAmbigGap = 1.25,
            contextTypoAmbigVsTyped = 1.5,
            contextTypoRescue = 2.5,
            contextNameThreshold = 2.5,
            knownMarked = 20.0,
            markedOverride = 5.5,
            minName = 20.0,
        )

        /** pkg/src/engine.ts BALANCED: slightly bolder than CAREFUL. */
        val BALANCED = CAREFUL.copy(
            threshold = KindTable(marks = 1.8, apostrophe = 2.0, split = 2.0, join = 2.0, typo = 2.3, known = 0.7, context = 2.5, contraction = 0.7, punct = 1.0),
            cost = KindTable(marks = 0.4, apostrophe = 0.5, split = 0.4, join = 0.4, typo = 1.7, known = 0.0, context = 0.0, contraction = 0.0, punct = 0.0),
            ambiguity = 0.7,
            knownWord = 5.0,
            knownMarked = 15.0,
            markedOverride = 4.5,
            minName = 12.0,
        )
    }
}
