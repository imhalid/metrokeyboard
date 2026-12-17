package com.metrokeyboard.engine.tinyfix

import java.nio.ByteBuffer

/**
 * Port of tinyfix-tr src/lexicon.ts: word-form and word-pair counts from edited Turkish text.
 * Forms are lowercased the Turkish way; "ankara'ya" keeps its apostrophe. Counts are Doubles like JS numbers.
 */
class Lexicon private constructor() {
    private val counts = LinkedHashMap<String, Double>()
    private val capitalized = LinkedHashMap<String, Double>()
    private val pairs = LinkedHashMap<String, Double>()
    private var binary: BinaryLexicon? = null

    fun count(form: String): Double = binary?.count(form) ?: (counts[form] ?: 0.0)

    /** Exact-table count only (skips protection-only Bloom filters in binary lexicons for target candidate lookups). */
    fun exactCount(form: String): Double = binary?.exactCount(form) ?: (counts[form] ?: 0.0)

    fun pair(first: String, second: String): Double = binary?.pair(first, second) ?: (pairs["$first $second"] ?: 0.0)

    /** Share of occurrences written with a capital letter mid-sentence: near 1 for names like "ankara". */
    fun capitalShare(form: String): Double {
        binary?.let { return it.capitalShare(form) }
        val count = count(form)
        return if (count == 0.0) 0.0 else (capitalized[form] ?: 0.0) / count
    }

    val size: Int get() = binary?.size ?: counts.size

    val pairCount: Int get() = binary?.pairCount ?: pairs.size

    /** The lexicon as the two TSV texts it was loaded from (unigrams, bigrams). */
    fun toTsv(): Pair<String, String> {
        binary?.let { return it.toTsv() }
        val unigrams = counts.entries.joinToString("\n") { (form, count) ->
            "$form\t${BinaryLexicon.jsNumberString(count)}\t${BinaryLexicon.jsNumberString(capitalized[form] ?: 0.0)}"
        }
        val bigrams = pairs.entries.joinToString("\n") { (pair, count) -> "$pair\t${BinaryLexicon.jsNumberString(count)}" }
        return Pair(unigrams, bigrams)
    }

    companion object {
        /** unigrams: "form\tcount\tcapitalizedMidSentence" lines. bigrams: "first second\tcount" lines. */
        fun fromTsv(unigrams: String, bigrams: String, minCount: Double = 1.0, minPair: Double = 1.0): Lexicon {
            val lexicon = Lexicon()
            for (line in unigrams.split("\n")) {
                if (line.isEmpty()) continue
                val parts = line.split("\t")
                val form = parts[0]
                val value = Js.number(parts.getOrNull(1))
                if (value < minCount) continue
                lexicon.counts[form] = value
                val caps = parts.getOrNull(2)
                if (!caps.isNullOrEmpty() && caps != "0") lexicon.capitalized[form] = Js.number(caps)
            }
            for (line in bigrams.split("\n")) {
                if (line.isEmpty()) continue
                val tab = line.lastIndexOf('\t')
                val value = Js.number(line.substring(tab + 1))
                // JS line.slice(0, tab): with no tab (-1) that drops the last character.
                val key = if (tab == -1) line.substring(0, line.length - 1) else line.substring(0, tab)
                if (value >= minPair) lexicon.pairs[key] = value
            }
            return lexicon
        }

        /** Loads a compact `ALX1` binary lexicon (`lexicon.bin`); [bytes] may be a memory-mapped asset. */
        fun fromBinary(bytes: ByteBuffer): Lexicon {
            val lexicon = Lexicon()
            lexicon.binary = BinaryLexicon(bytes)
            return lexicon
        }

        fun fromBinary(bytes: ByteArray): Lexicon = fromBinary(ByteBuffer.wrap(bytes))
    }
}
