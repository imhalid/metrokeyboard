package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.morphology.FuzzyCost
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity of morphology/Fuzzy.kt with tinyfix-tr src/morphology/fuzzy.ts (golden p2_fuzzy.tsv from
 * tools/make_golden_fuzzy.ts, morph.bin from HF): full ordered fuzzySearch() output and turkishEditCost(), Doubles
 * bit for bit.
 */
class GoldenFuzzyTest {
    private fun same(expected: String, actual: Double) = expected.toDouble().toRawBits() == actual.toRawBits()

    @Test
    fun fuzzySearchMatchesTypeScript() {
        val morph = TinyfixTestData.morph
        val rows = TinyfixTestData.goldenRows("p2_fuzzy.tsv")
        val searchMismatches = ArrayList<String>()
        val costMismatches = ArrayList<String>()
        var searches = 0
        var costs = 0
        var callNs = 0L
        var siteCalls = 0
        var siteNs = 0L
        for (r in rows) {
            when (r[0]) {
                "F" -> {
                    searches++
                    val maxEdits = r[1].toInt()
                    val maxResults = r[2].toInt()
                    val form = r[3]
                    val expected = r.getOrElse(4) { "" }
                    val t = System.nanoTime()
                    val got = morph.fuzzySearch(form, maxEdits, maxResults)
                    val dt = System.nanoTime() - t
                    callNs += dt
                    if (maxEdits == 1 && maxResults == 15 && form.length >= 8) {
                        siteCalls++
                        siteNs += dt
                    }
                    val exp = if (expected.isEmpty()) emptyList() else expected.split("|").map { it.split(",") }
                    val ok = exp.size == got.size && exp.indices.all { i ->
                        exp[i][0] == got[i].word && exp[i][1].toInt() == got[i].foldedEdits && same(exp[i][2], got[i].editCost)
                    }
                    if (!ok) {
                        searchMismatches.add(
                            "fuzzySearch($form, $maxEdits, $maxResults): ts=$expected kt=" +
                                got.joinToString("|") { "${it.word},${it.foldedEdits},${it.editCost}" },
                        )
                    }
                }
                "E" -> {
                    costs++
                    val got = FuzzyCost.turkishEditCost(r[1], r[2])
                    if (!same(r[3], got)) costMismatches.add("turkishEditCost(${r[1]}, ${r[2]}): ts=${r[3]} kt=$got")
                }
            }
        }
        println("[golden fuzzy] fuzzySearch ${searches - searchMismatches.size}/$searches match; " +
            "turkishEditCost ${costs - costMismatches.size}/$costs match")
        println("[golden fuzzy] mean %.3f ms/call over all calls (first-call trie build included); %.3f ms/call for %d corrector-site calls"
            .format(callNs / 1e6 / searches, siteNs / 1e6 / maxOf(1, siteCalls), siteCalls))
        searchMismatches.take(10).forEach { println("  $it") }
        costMismatches.take(10).forEach { println("  $it") }
        assertTrue("${searchMismatches.size} fuzzySearch mismatches", searchMismatches.isEmpty())
        assertTrue("${costMismatches.size} turkishEditCost mismatches", costMismatches.isEmpty())
    }

    @Test
    fun fuzzySearchTiming() {
        val forms = TinyfixTestData.goldenRows("p2_fuzzy.tsv").filter { it[0] == "F" && it[1] == "1" && it[2] == "15" }.map { it[3] }
        // Uncached timing on a fresh instance (results are cached per (maxEdits, form)).
        val fresh = com.metrokeyboard.engine.tinyfix.morphology.TurkishMorphology.fromBinary(
            TinyfixAssetsFile.bytes("morph.bin"),
        )
        val t0 = System.nanoTime()
        fresh.fuzzySearch("duzenblemiyor", 1, 15) // builds the stem trie
        val first = (System.nanoTime() - t0) / 1e6
        val warm = forms.take(300)
        for (f in warm) fresh.fuzzySearch(f + "x", 1, 15) // JIT warm-up on other forms
        val t = System.nanoTime()
        for (f in forms) fresh.fuzzySearch(f, 1, 15)
        val per = (System.nanoTime() - t) / 1e6 / forms.size
        println("[golden fuzzy] first call (stem trie build + search): %.1f ms; uncached fuzzySearch(w,1,15): %.3f ms/call over %d forms"
            .format(first, per, forms.size))
    }
}

private object TinyfixAssetsFile {
    fun bytes(name: String): ByteArray = java.io.File(TinyfixTestData.assetsDir, name).readBytes()
}
