package com.metrokeyboard.engine.tinyfix

import com.metrokeyboard.engine.tinyfix.rules.ProperNames
import com.metrokeyboard.engine.tinyfix.rules.TurkishRules

/** A fix from the known list ("herkez" -> "herkes"); see [KnownMisspellings.find]. */
class KnownFix(
    val text: String,
    /** How often the fix is seen, for comparing with what was typed. */
    val count: Double,
    /** True when the rule covers the next word too ("hiç bir" -> "hiçbir"). */
    val joinsNext: Boolean,
    /** True for spoken-style contractions ("noldu" -> "ne oldu"). */
    val contraction: Boolean,
)

class NameEntry(val name: String, val count: Double, /** No apostrophe before suffixes per TDK ("Türkçe"). */ val noApos: Boolean)

class PhraseEntry(
    val words: List<String>,
    val displayWords: List<String>,
    /** Inflectional suffixes on the final word take an apostrophe (places, events, works); false for institutions. */
    val takesApos: Boolean,
    /** Optional contextual gate ("era", "day", "work"). */
    val context: String? = null,
)

/**
 * Port of tinyfix-tr src/known.ts: listed misspellings (known.tsv) and the proper-name tables appended to it
 * (NAME, ACRO, GIVEN, SURNAME, AMBIG, PHRASE_APOS, PHRASE_NOAPOS).
 */
class KnownMisspellings private constructor() {
    private class Rule(val wrong: String, val right: String, val rightCount: Double, val contraction: Boolean)
    private class Acronym(val upper: String, val count: Double)

    private val single = LinkedHashMap<String, Rule>()
    private val byFirstWord = LinkedHashMap<String, MutableList<Rule>>()
    private val byPlainFirstWord = LinkedHashMap<String, MutableList<Rule>>()
    private val stems = ArrayList<Rule>()
    private val names = LinkedHashMap<String, NameEntry>()
    /** Value null = ambiguous fold (JS null); missing key = undefined. */
    private val asciiNames = LinkedHashMap<String, NameEntry?>()
    private val acronyms = LinkedHashMap<String, Acronym>()
    private val asciiAcronyms = LinkedHashMap<String, Acronym?>()
    private val givenNames = LinkedHashMap<String, String>()
    private val surnames = LinkedHashMap<String, String>()
    private val ambigNames = LinkedHashMap<String, String>()
    private val phrasesByFirst = LinkedHashMap<String, MutableList<PhraseEntry>>()
    private val phrasesByPlainFirst = LinkedHashMap<String, MutableList<PhraseEntry>>()
    private var hasCanonicalPhrases = false

    private fun addPhrase(lowerPhrase: String, displayPhrase: String, takesApos: Boolean, context: String?) {
        val words = lowerPhrase.split(" ")
        val displayWords = displayPhrase.split(" ")
        if (words.size < 2 || words.size != displayWords.size) return
        val first = words[0]
        val existing = phrasesByFirst[first]
        val dupIdx = existing?.indexOfFirst { it.words == words } ?: -1
        if (dupIdx != -1 && existing != null) {
            if (context != null && existing[dupIdx].context == null) {
                val old = existing[dupIdx]
                val updated = PhraseEntry(old.words, old.displayWords, old.takesApos, context)
                existing[dupIdx] = updated
                val pList = phrasesByPlainFirst[ProperNames.foldTurkish(first)]
                if (pList != null) {
                    val pIdx = pList.indexOfFirst { it.words == words }
                    if (pIdx != -1) pList[pIdx] = updated
                }
            }
            return
        }
        val entry = PhraseEntry(words, displayWords, takesApos, context)
        if (existing != null) existing.add(entry) else phrasesByFirst[first] = mutableListOf(entry)
        val plainFirst = ProperNames.foldTurkish(first)
        if (ProperNames.foldTurkish(lowerPhrase) != lowerPhrase) {
            val pList = phrasesByPlainFirst[plainFirst]
            if (pList != null) pList.add(entry) else phrasesByPlainFirst[plainFirst] = mutableListOf(entry)
        }
    }

    private fun ensureCanonicalPhrases() {
        if (hasCanonicalPhrases) return
        hasCanonicalPhrases = true
        for (p in ProperNames.CANONICAL_PHRASES) {
            addPhrase(p.display.replace('I', 'ı').replace('İ', 'i').lowercase(), p.display, p.apos, p.context)
        }
    }

    fun nameFor(lower: String, minCount: Double = 0.0): String? {
        val entry = names[lower]
        return if (entry != null && entry.count >= minCount) entry.name else null
    }

    fun nameEntry(lower: String, minCount: Double = 0.0): NameEntry? {
        val entry = names[lower]
        return if (entry != null && entry.count >= minCount) entry else null
    }

    fun asciiNameEntry(foldedLower: String, minCount: Double = 0.0): NameEntry? {
        val entry = asciiNames[foldedLower]
        return if (entry != null && entry.count >= minCount) entry else null
    }

    fun acronymFor(lower: String): String? = acronyms[lower]?.upper

    fun asciiAcronymFor(foldedLower: String): String? = asciiAcronyms[foldedLower]?.upper

    fun givenNameFor(lower: String): String? = givenNames[lower]

    fun surnameFor(lower: String): String? = surnames[lower]

    fun ambigNameFor(lower: String): String? = ambigNames[lower]

    fun phrasesStartingWith(firstLower: String, allowPlain: Boolean = false): List<PhraseEntry> {
        val exact = phrasesByFirst[firstLower]
        if (!allowPlain) return exact ?: emptyList()
        val plainList = phrasesByPlainFirst[ProperNames.foldTurkish(firstLower)] ?: return exact ?: emptyList()
        if (exact == null) return plainList
        return exact + plainList
    }

    val hasProperData: Boolean get() = names.isNotEmpty()

    val size: Int get() = single.size + byFirstWord.values.sumOf { it.size }

    /**
     * Fixes for a lowercased word, and for it with the next word when a two-word rule matches. With [typedPlain] a
     * two-word rule also matches its plain form ("hic bir" -> "hiçbir").
     */
    fun find(word: String, next: String?, lexicon: Lexicon, typedPlain: Boolean = false): List<KnownFix> {
        val fixes = ArrayList<KnownFix>()
        val exact = single[word]
        if (exact != null) {
            fixes.add(KnownFix(exact.right, exact.rightCount, false, exact.contraction))
        } else {
            for (rule in stems) {
                if (!word.startsWith(rule.wrong)) continue
                val suffix = word.substring(rule.wrong.length)
                if (suffix.length > MAX_SUFFIX || !SUFFIX.containsMatchIn(suffix)) continue
                if (!TurkishRules.isValidKnownParticleSuffix(rule.right, suffix)) continue
                val fixed = rule.right + suffix
                val lastWord = fixed.split(" ").last()
                val count = lexicon.count(lastWord)
                if (count > 0) {
                    fixes.add(KnownFix(fixed, minOf(count, rule.rightCount), false, rule.contraction))
                    break
                }
            }
        }
        if (!next.isNullOrEmpty()) {
            for (rule in byFirstWord[word] ?: emptyList<Rule>()) {
                val second = rule.wrong.split(" ")[1]
                if (next == second) {
                    fixes.add(KnownFix(rule.right, rule.rightCount, true, rule.contraction))
                } else if (next.startsWith(second) && SUFFIX.containsMatchIn(next.substring(second.length)) &&
                    next.length - second.length <= MAX_SUFFIX
                ) {
                    val suffix = next.substring(second.length)
                    if (!TurkishRules.isValidKnownParticleSuffix(rule.right, suffix)) continue
                    val fixed = rule.right + suffix
                    val count = lexicon.count(fixed.split(" ").last())
                    if (count > 0) fixes.add(KnownFix(fixed, minOf(count, rule.rightCount), true, rule.contraction))
                }
            }
            if (typedPlain && fixes.all { !it.joinsNext }) {
                for (rule in byPlainFirstWord[word] ?: emptyList<Rule>()) {
                    if (plain(rule.wrong) == "$word $next") {
                        fixes.add(KnownFix(rule.right, rule.rightCount, true, rule.contraction))
                    }
                }
            }
        }
        return fixes
    }

    companion object {
        private const val MAX_SUFFIX = 6
        private val SUFFIX = Js.re("^[a-zçğıöşü]+$")

        private fun plain(text: String): String = Turkish.stripMarksIn(text, listOf(intArrayOf(0, text.length)))

        /** Lines of known.tsv: wrong, right, wrong count/flags, right count, section. */
        fun fromTsv(text: String): KnownMisspellings {
            val known = KnownMisspellings()
            var hasProperSections = false
            for (line in text.split("\n")) {
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split("\t")
                val wrong = parts[0]
                val right = parts.getOrNull(1)
                val col3 = parts.getOrNull(2)
                val rightCount = parts.getOrNull(3)
                val sectionRaw = parts.getOrNull(4)
                if (wrong.isEmpty() || right.isNullOrEmpty()) continue
                val section = sectionRaw?.let { Js.trim(it) }
                fun num(s: String?): Double = Js.number(s).let { if (it.isNaN() || it == 0.0) 0.0 else it }
                when (section) {
                    "NAME" -> {
                        hasProperSections = true
                        val noApos = col3?.contains("noapos") ?: false
                        val entry = NameEntry(right, num(rightCount), noApos)
                        known.names[wrong] = entry
                        val folded = ProperNames.foldTurkish(wrong)
                        if (folded != wrong) {
                            if (!known.asciiNames.containsKey(folded)) known.asciiNames[folded] = entry
                            else {
                                val prev = known.asciiNames[folded]
                                if (prev != null && prev.name != entry.name) known.asciiNames[folded] = null
                            }
                        }
                        continue
                    }
                    "ACRO" -> {
                        hasProperSections = true
                        val entry = Acronym(right, num(rightCount))
                        known.acronyms[wrong] = entry
                        val folded = ProperNames.foldTurkish(wrong)
                        if (folded != wrong) {
                            if (!known.asciiAcronyms.containsKey(folded)) known.asciiAcronyms[folded] = entry
                            else {
                                val prev = known.asciiAcronyms[folded]
                                if (prev != null && prev.upper != entry.upper) known.asciiAcronyms[folded] = null
                            }
                        }
                        continue
                    }
                    "GIVEN" -> { hasProperSections = true; known.givenNames[wrong] = right; continue }
                    "SURNAME" -> { hasProperSections = true; known.surnames[wrong] = right; continue }
                    "AMBIG" -> { hasProperSections = true; known.ambigNames[wrong] = right; continue }
                    "PHRASE_APOS", "PHRASE_NOAPOS" -> {
                        hasProperSections = true
                        val ctx = if (col3 == "era" || col3 == "day" || col3 == "work") col3 else null
                        known.addPhrase(wrong, right, section == "PHRASE_APOS", ctx)
                        continue
                    }
                }
                // Number(undefined) is NaN; Number(x) otherwise (no `|| 0` here).
                val rule = Rule(wrong, right, Js.number(rightCount), section == "CONTRACTION")
                val words = wrong.split(" ")
                if (words.size == 1) {
                    known.single[wrong] = rule
                    if (wrong.length >= 4) known.stems.add(rule)
                } else if (words.size == 2) {
                    known.byFirstWord.getOrPut(words[0]) { ArrayList() }.add(rule)
                    val plainFirst = plain(words[0])
                    if (plain(wrong) != wrong) known.byPlainFirstWord.getOrPut(plainFirst) { ArrayList() }.add(rule)
                }
            }
            if (hasProperSections) known.ensureCanonicalPhrases()
            known.stems.sortWith { a, b -> b.wrong.length - a.wrong.length }
            for (list in known.phrasesByFirst.values) list.sortWith { a, b -> b.words.size - a.words.size }
            for (list in known.phrasesByPlainFirst.values) list.sortWith { a, b -> b.words.size - a.words.size }
            return known
        }
    }
}
