package com.metrokeyboard.engine.tinyfix.morphology

import com.metrokeyboard.engine.tinyfix.Js
import java.nio.ByteBuffer

/**
 * Port of tinyfix-tr src/morphology/prior.ts (runtime part + MST1 decoder):
 *   P_hat(form) = max_{a in analyze(form)} C_lemma(a.stem, a.pos) * P(a.morphemes | a.pos)
 * Exact suffix-chain probabilities with a smoothed morpheme-bigram backoff; quantized per-lemma counts from AMR2.
 * Maps are insertion ordered (LinkedHashMap) like JS Maps: stemTotals sums depend on the order.
 */
class MorphPrior(
    lemmaCounts: Map<String, Double>,
    chainProbs: Map<String, Double>,
    bigramProbs: Map<String, Double>,
) {
    private val lemmaCounts = LinkedHashMap(lemmaCounts)
    private val chainProbs = LinkedHashMap(chainProbs)
    private val bigramProbs = LinkedHashMap(bigramProbs)
    private val stemTotals = LinkedHashMap<String, Double>()

    init {
        for ((key, value) in this.lemmaCounts) {
            val bar = key.indexOf('|')
            if (bar == -1) continue
            val stem = key.substring(0, bar)
            stemTotals[stem] = (stemTotals[stem] ?: 0.0) + value
        }
    }

    /** Total corpus frequency of `(stem, pos)` with a conservative cross-POS fallback for homographs. */
    fun lemmaCount(stem: String, pos: String): Double {
        val exact = lemmaCounts["$stem|$pos"]
        if (exact != null && exact > 0) return exact
        val total = stemTotals[stem]
        return if (total != null) total * 0.2 else 0.0
    }

    /** Corpus frequency of `stem` across all parts of speech (for prioritizing fuzzy stem search). */
    fun stemTotal(stem: String): Double = stemTotals[stem] ?: 0.0

    /** Probability `P(morphemes | pos)` using the exact stored chain probability or the morpheme-bigram backoff. */
    fun chainProb(pos: String, morphemes: List<String>): Double {
        val key = "$pos|${morphemes.joinToString("+")}"
        chainProbs[key]?.let { return it }

        var prob = 1.0
        var prev = "^$pos"
        for (cur in morphemes) {
            prob *= bigramProbs["$prev>$cur"] ?: UNSEEN_BIGRAM_PROB
            prev = cur
        }
        prob *= bigramProbs["$prev>$"] ?: UNSEEN_BIGRAM_PROB
        // Slight damping on backed-off chains so attested chains are preferred when tied.
        return prob * 0.5
    }

    /** Expected corpus count of a valid word form across its analyses; 0 if there are none. */
    fun expectedCount(analyses: List<MorphAnalysis>): Double {
        if (analyses.isEmpty()) return 0.0
        var best = 0.0
        for (a in analyses) {
            val lc = lemmaCount(a.stem, a.pos)
            if (lc <= 0) continue
            val est = lc * chainProb(a.pos, a.morphemes)
            if (est > best) best = est
        }
        return best
    }

    val chainSize: Int get() = chainProbs.size
    val bigramSize: Int get() = bigramProbs.size
    val lemmaSize: Int get() = lemmaCounts.size

    companion object {
        private const val PRIOR_MAGIC_0 = 0x4d // 'M'
        private const val PRIOR_MAGIC_1 = 0x53 // 'S'
        private const val PRIOR_MAGIC_2 = 0x54 // 'T'
        private const val PRIOR_MAGIC_3 = 0x31 // '1'

        private val PRIMARY_POS_LIST = listOf(
            "Noun", "Adj", "Verb", "Pron", "Adv", "Conj", "Ques", "Postp", "Det", "Num", "Dup", "Interj", "Punc",
        )

        private const val LEMMA_LOG_MAX = 17.0 // exp(17) ~ 24M
        private const val PROB_NEG_LOG_MAX = 20.0 // exp(-20) ~ 2e-9
        private const val UNSEEN_BIGRAM_PROB = 1e-4

        private fun dequantizeLemmaCount(q: Int): Double {
            if (q == 0) return 0.0
            return StrictMath.exp((q * LEMMA_LOG_MAX) / 255) - 1
        }

        private fun dequantizeProb(q: Int): Double = StrictMath.exp((-q * PROB_NEG_LOG_MAX) / 255)

        /** Decodes an `MST1` block starting at [startOffset] (absolute index into [bytes], little endian). */
        fun decode(bytes: ByteBuffer, startOffset: Int, sortedItems: List<DictionaryItem>): MorphPrior {
            fun u8(i: Int) = bytes.get(i).toInt() and 0xFF
            if (bytes.limit() - startOffset < 22 ||
                u8(startOffset) != PRIOR_MAGIC_0 || u8(startOffset + 1) != PRIOR_MAGIC_1 ||
                u8(startOffset + 2) != PRIOR_MAGIC_2 || u8(startOffset + 3) != PRIOR_MAGIC_3
            ) {
                throw IllegalArgumentException("autr: Geçersiz biçimbilim öncül bloğu (MST1 bekleniyordu).")
            }
            var off = startOffset + 4
            val symCount = bytes.getShort(off).toInt() and 0xFFFF; off += 2
            val symByteLen = bytes.getInt(off); off += 4
            val chainCount = bytes.getInt(off).toLong() and 0xFFFFFFFFL; off += 4
            val chainByteLen = bytes.getInt(off); off += 4
            val bigramCount = bytes.getInt(off); off += 4

            val itemCount = sortedItems.size
            val lemmaColOff = off
            off += itemCount

            val symList = arrayOfNulls<String>(symCount)
            var symPos = off
            for (i in 0 until symCount) {
                val len = u8(symPos++)
                symList[i] = Js.decodeUtf8(bytes, symPos, len)
                symPos += len
            }
            off += symByteLen

            val chainEnd = off + chainByteLen
            val chainProbs = LinkedHashMap<String, Double>()
            var cPos = off
            var i = 0L
            while (i < chainCount && cPos < chainEnd) {
                val posIdx = u8(cPos++)
                val len = u8(cPos++)
                val pos = PRIMARY_POS_LIST.getOrNull(posIdx) ?: "undefined"
                if (len == 0) {
                    val qProb = u8(cPos++)
                    chainProbs["$pos|"] = dequantizeProb(qProb)
                } else {
                    val parts = ArrayList<String>(len)
                    for (j in 0 until len) parts.add(symList[u8(cPos++)] ?: "undefined")
                    val qProb = u8(cPos++)
                    chainProbs["$pos|${parts.joinToString("+")}"] = dequantizeProb(qProb)
                }
                i++
            }
            off = chainEnd

            val bigramProbs = LinkedHashMap<String, Double>()
            for (k in 0 until bigramCount) {
                val prev = symList[u8(off++)]
                val next = symList[u8(off++)]
                val qProb = u8(off++)
                bigramProbs["$prev>$next"] = dequantizeProb(qProb)
            }

            val lemmaCounts = LinkedHashMap<String, Double>()
            for (k in 0 until itemCount) {
                val q = u8(lemmaColOff + k)
                if (q == 0) continue
                val item = sortedItems[k]
                val key = "${item.root}|${item.primaryPos}"
                val value = dequantizeLemmaCount(q)
                val existing = lemmaCounts[key]
                if (existing == null || value > existing) lemmaCounts[key] = value
            }
            return MorphPrior(lemmaCounts, chainProbs, bigramProbs)
        }
    }
}
