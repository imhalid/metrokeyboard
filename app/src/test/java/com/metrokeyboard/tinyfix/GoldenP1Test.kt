package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.Lexicon
import com.metrokeyboard.engine.tinyfix.TinyfixAssets
import com.metrokeyboard.engine.tinyfix.morphology.MorphAnalysis
import com.metrokeyboard.engine.tinyfix.morphology.TurkishMorphology
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Phase P1 parity: the Kotlin lexicon and morphology against golden output of the TypeScript engine
 * (tools/make_golden.ts, HF lexicon.bin / morph.bin at the pinned commit). Exact match expected, Doubles bit for bit.
 */
class GoldenP1Test {
    private fun sameDouble(expected: String, actual: Double) = expected.toDouble().toRawBits() == actual.toRawBits() ||
        (expected.toDouble().isNaN() && actual.isNaN())

    private fun report(name: String, total: Int, mismatches: List<String>) {
        println("[golden p1] $name: ${total - mismatches.size}/$total match" +
            if (mismatches.isEmpty()) "" else "; first mismatches:\n  " + mismatches.take(15).joinToString("\n  "))
        assertTrue("$name: ${mismatches.size} mismatches, e.g. ${mismatches.take(5)}", mismatches.isEmpty())
    }

    @Test
    fun lexiconMatchesTypeScript() {
        val lex = TinyfixTestData.lexicon
        val header = TinyfixTestData.goldenHeader("p1_lexicon.tsv")
        assertEquals(header["size"]!!.toInt(), lex.size)
        assertEquals(header["pairCount"]!!.toInt(), lex.pairCount)

        val rows = TinyfixTestData.goldenRows("p1_lexicon.tsv")
        val wordMismatches = ArrayList<String>()
        val pairMismatches = ArrayList<String>()
        var words = 0
        var pairs = 0
        for (r in rows) {
            when (r[0]) {
                "W" -> {
                    words++
                    val f = r[1]
                    val got = listOf(lex.count(f), lex.exactCount(f), lex.capitalShare(f))
                    if (!(sameDouble(r[2], got[0]) && sameDouble(r[3], got[1]) && sameDouble(r[4], got[2]))) {
                        wordMismatches.add("$f: ts=${r.subList(2, 5)} kt=$got")
                    }
                }
                "P" -> {
                    pairs++
                    val got = lex.pair(r[1], r[2])
                    if (!sameDouble(r[3], got)) pairMismatches.add("${r[1]} ${r[2]}: ts=${r[3]} kt=$got")
                }
            }
        }
        report("lexicon forms (count/exactCount/capitalShare)", words, wordMismatches)
        report("lexicon pairs", pairs, pairMismatches)
    }

    private fun analysesString(analyses: List<MorphAnalysis>): String =
        analyses.joinToString(";") { "${it.stem}|${it.pos}|${it.morphemes.joinToString("+")}" }

    @Test
    fun morphologyMatchesTypeScript() {
        val morph = TinyfixTestData.morph
        val rows = TinyfixTestData.goldenRows("p1_morph.tsv")
        val isWordMismatches = ArrayList<String>()
        val priorMismatches = ArrayList<String>()
        val analyzeMismatches = ArrayList<String>()
        for (r in rows) {
            val form = r[0]
            val isWord = morph.isWord(form)
            if (isWord != (r[1] == "1")) isWordMismatches.add("$form: ts=${r[1]} kt=$isWord")
            val prior = morph.priorCount(form)
            if (!sameDouble(r[2], prior)) priorMismatches.add("$form: ts=${r[2]} kt=$prior")
            val analyses = analysesString(morph.analyze(form))
            if (analyses != r[3]) analyzeMismatches.add("$form:\n    ts=${r[3]}\n    kt=$analyses")
        }
        report("morph isWord", rows.size, isWordMismatches)
        report("morph priorCount", rows.size, priorMismatches)
        report("morph analyze", rows.size, analyzeMismatches)
    }

    @Test
    fun timings() {
        val lexFile = File(TinyfixTestData.assetsDir, "lexicon.bin")
        val morphFile = File(TinyfixTestData.assetsDir, "morph.bin")
        val words = TinyfixTestData.goldenRows("p1_morph.tsv").map { it[0] }.filter { it.isNotEmpty() }
        val lexWords = TinyfixTestData.goldenRows("p1_lexicon.tsv").filter { it[0] == "W" }.map { it[1] }

        // First load in this test (cold unless another test already ran the loaders in this JVM).
        var t0 = System.nanoTime()
        Lexicon.fromBinary(TinyfixAssets.mapFile(lexFile))
        val lexFirst = (System.nanoTime() - t0) / 1e6
        t0 = System.nanoTime()
        TurkishMorphology.fromBinary(TinyfixAssets.mapFile(morphFile))
        val morphFirst = (System.nanoTime() - t0) / 1e6

        // Warm-up so the JIT has compiled the hot paths, then measure fresh instances.
        repeat(2) {
            val m = TurkishMorphology.fromBinary(TinyfixAssets.mapFile(morphFile))
            for (w in words) m.isWord(w)
            Lexicon.fromBinary(TinyfixAssets.mapFile(lexFile)).let { l -> for (w in lexWords) l.count(w) }
        }

        var t = System.nanoTime()
        val lex = Lexicon.fromBinary(TinyfixAssets.mapFile(lexFile))
        val lexLoad = (System.nanoTime() - t) / 1e6
        t = System.nanoTime()
        val morph = TurkishMorphology.fromBinary(TinyfixAssets.mapFile(morphFile))
        val morphLoad = (System.nanoTime() - t) / 1e6

        t = System.nanoTime()
        for (w in words) morph.isWord(w)
        val isWordUs = (System.nanoTime() - t) / 1e3 / words.size
        t = System.nanoTime()
        for (w in words) morph.isWord(w)
        val isWordCachedUs = (System.nanoTime() - t) / 1e3 / words.size
        t = System.nanoTime()
        for (w in words) morph.analyze(w)
        val analyzeUs = (System.nanoTime() - t) / 1e3 / words.size
        t = System.nanoTime()
        for (w in lexWords) lex.count(w)
        val countUs = (System.nanoTime() - t) / 1e3 / lexWords.size

        println(
            "[timing p1] JVM: lexicon.bin load ${"%.1f".format(lexLoad)} ms, morph.bin load+stem index ${"%.1f".format(morphLoad)} ms " +
                "(first load in test: lexicon ${"%.1f".format(lexFirst)} ms, morph ${"%.1f".format(morphFirst)} ms); " +
                "isWord ${"%.2f".format(isWordUs)} us/word uncached, ${"%.2f".format(isWordCachedUs)} cached; " +
                "analyze ${"%.2f".format(analyzeUs)} us/word; lexicon.count ${"%.2f".format(countUs)} us/word " +
                "(${words.size} morph words, ${lexWords.size} lexicon words)",
        )
    }
}
