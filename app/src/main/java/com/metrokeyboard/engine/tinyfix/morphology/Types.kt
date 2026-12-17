package com.metrokeyboard.engine.tinyfix.morphology

/**
 * Port of tinyfix-tr src/morphology/types.ts: shared types and bitmask constants for the Turkish morphological
 * analyzer. Adapted from Zemberek's core/morphotactics data model (Apache 2.0).
 *
 * PrimaryPos / SecondaryPos stay Strings ("Noun", "ProperNoun", ...) exactly as in TypeScript: they are compared,
 * printed in analyses and used in prior keys ("ev|Noun").
 */

// Root attribute bitmask flags.
const val RA_NONE = 0
const val RA_VOICING = 1 shl 0
const val RA_NO_VOICING = 1 shl 1
const val RA_VOICING_OPT = 1 shl 2
const val RA_INVERSE_HARMONY = 1 shl 3
const val RA_DOUBLING = 1 shl 4
const val RA_LAST_VOWEL_DROP = 1 shl 5
const val RA_COMPOUND_P3SG = 1 shl 6
const val RA_COMPOUND_P3SG_ROOT = 1 shl 7
const val RA_NO_SUFFIX = 1 shl 8
const val RA_PROGRESSIVE_VOWEL_DROP = 1 shl 9
const val RA_AORIST_I = 1 shl 10
const val RA_AORIST_A = 1 shl 11
const val RA_PASSIVE_IN = 1 shl 12
const val RA_CAUSATIVE_T = 1 shl 13
const val RA_IMPLICIT_PLURAL = 1 shl 14
const val RA_IMPLICIT_DATIVE = 1 shl 15
const val RA_IMPLICIT_P1SG = 1 shl 16
const val RA_IMPLICIT_P2SG = 1 shl 17
const val RA_FAMILY_MEMBER = 1 shl 18
const val RA_RECIPROCAL = 1 shl 19
const val RA_NON_RECIPROCAL = 1 shl 20
const val RA_REFLEXIVE = 1 shl 21
const val RA_DUMMY = 1 shl 22
const val RA_NOUN_CONS_INSERT_N = 1 shl 23
const val RA_EXT = 1 shl 24
const val RA_INFORMAL = 1 shl 25

class DictionaryItem(
    /** Lookup key without numeric homonym index, e.g. "ben_Pron_PersonalPron", "dün_Noun_Time", "değil_Verb". */
    val key: String,
    /** Lowercased lemma preserving circumflexes (for circumflex verification). */
    val lemma: String,
    /** Normalized root surface without circumflexes and without -mak/-mek for verbs. */
    val root: String,
    /** Normalized pronunciation string (defaults to root). */
    val pronunciation: String,
    val primaryPos: String,
    val secondaryPos: String,
    val attributes: Int,
    val index: Int,
    /** Reference item for Dummy compound roots (e.g. "zeytinyağ" -> "zeytinyağı") or variants. */
    var referenceItem: DictionaryItem? = null,
) {
    override fun toString(): String = "DictionaryItem($key, root=$root)"
}

class Morpheme(val id: String, val pos: String?, val derivational: Boolean) {
    override fun toString(): String = id
}

class SuffixTemplateToken(val type: Int, val letter: String)

typealias Condition = (PathNode) -> Boolean

/** Immutable singly-linked search path node. */
open class PathNode(
    @JvmField val prev: PathNode?,
    @JvmField val stemTransition: StemTransition,
    @JvmField val state: MorphemeState,
    @JvmField val surface: String,
    /** Current offset in the normalized search input. */
    @JvmField val pos: Int,
    /** Total length of the search input (for O(1) HAS_TAIL / HAS_NO_TAIL checks). */
    @JvmField val inputLength: Int,
    /** Current PhoneticAttribute bitmask. */
    @JvmField val phonetic: Int,
    @JvmField val depth: Int,
    @JvmField val hasSurface: Boolean,
    @JvmField val hasDerivation: Boolean,
    @JvmField val currentGroupHasSurface: Boolean,
    @JvmField val lastDerivation: MorphemeState?,
)

/**
 * Per-transition surface cache indexed by the 6-bit phonetic key. Shared between a transition and its copies
 * (copyOutgoing) like the TypeScript arrays. [known] distinguishes "not computed" (JS undefined) from null.
 */
class SurfaceCache {
    @JvmField val surfaces = arrayOfNulls<String>(SURFACE_CACHE_SIZE)
    @JvmField val known = BooleanArray(SURFACE_CACHE_SIZE)
    @JvmField val nextPhonetic = IntArray(SURFACE_CACHE_SIZE)
}

class SuffixTransition(
    @JvmField val from: MorphemeState,
    @JvmField val to: MorphemeState,
    @JvmField val template: String,
    @JvmField val tokens: List<SuffixTemplateToken>,
    @JvmField val lastToken: SuffixTemplateToken?,
    @JvmField val hasSurface: Boolean,
    @JvmField val condition: Condition?,
    /** Pre-computed expectation mask: PA_EXPECTS_VOWEL or PA_EXPECTS_CONSONANT that must NOT be present. */
    @JvmField val forbiddenPhonetic: Int,
    @JvmField val cache: SurfaceCache,
)

class MorphemeState(
    @JvmField val id: String,
    @JvmField val morpheme: Morpheme,
    @JvmField val terminal: Boolean,
    @JvmField val derivative: Boolean,
    @JvmField val posRoot: Boolean,
) {
    @JvmField val outgoing = ArrayList<SuffixTransition>()
    override fun toString(): String = id
}

class StemTransition(
    @JvmField val surface: String,
    @JvmField val item: DictionaryItem,
    @JvmField val phonetic: Int,
    @JvmField val to: MorphemeState,
)

data class MorphAnalysis(val stem: String, val pos: String, val morphemes: List<String>)
