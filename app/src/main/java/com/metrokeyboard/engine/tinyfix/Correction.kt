package com.metrokeyboard.engine.tinyfix

/**
 * Kinds of change (corrector.ts CandidateKind). [id] is the TypeScript string ("marks", "typo", ...).
 * marks: Turkish letters typed without marks; apostrophe: suffix on a name without apostrophe; split / join;
 * typo; known: listed misspelling; context: chosen by the context model; contraction; punct: sentence rules.
 */
enum class CandidateKind(val id: String) {
    MARKS("marks"), APOSTROPHE("apostrophe"), SPLIT("split"), JOIN("join"), TYPO("typo"),
    KNOWN("known"), CONTEXT("context"), CONTRACTION("contraction"), PUNCT("punct");

    override fun toString(): String = id

    companion object {
        fun of(id: String): CandidateKind = entries.first { it.id == id }
    }
}

/** One change to the text: replace [start, end) with [replacement] (UTF-16 offsets, like JS). */
data class Correction(
    val start: Int,
    val end: Int,
    val original: String,
    val replacement: String,
    val kind: CandidateKind,
    /** How much better the replacement fits than what was typed, in natural-log count units. */
    val margin: Double,
)
