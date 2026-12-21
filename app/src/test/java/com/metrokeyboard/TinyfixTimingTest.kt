package com.metrokeyboard

import com.metrokeyboard.engine.Tinyfix
import com.metrokeyboard.engine.tinyfix.TinyfixAssets
import com.metrokeyboard.engine.tinyfix.context.ContextModel
import com.metrokeyboard.engine.tinyfix.context.ContextScorer
import com.metrokeyboard.engine.tinyfix.context.ContextWeights
import com.metrokeyboard.engine.tinyfix.context.KotlinContextRunner
import com.metrokeyboard.engine.tinyfix.context.SubwordVocab
import com.metrokeyboard.tinyfix.TinyfixTestData
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What tinyfix costs the typing logic on the JVM (printed, nothing asserted but sanity): loading,
 * the per-word check at space, and the sentence pass with and without the context model. Bench
 * sentences of tinyfix-tr are typed key by key through [Typist], with the suggestion bar computed
 * at every key as on the phone (synchronously here).
 */
class TinyfixTimingTest {
    private val dir = File("src/main/assets/tinyfix")

    private fun sentences(n: Int): List<String> =
        TinyfixTestData.goldenRows("p2_correct.tsv").filter { it[0] == "R" }.map { it[3] }
            .filter { s -> s.length in 20..160 && s.none { it == '\n' || it == '`' } }
            .let { rows -> List(n) { rows[(it * 7919L % rows.size).toInt()] } }

    /** types [rows] through one [Typist] (a fresh field each); nanoseconds and words typed */
    private fun typeAll(rows: List<String>, tinyfix: Tinyfix?): Pair<Long, Int> {
        val t = Typist("tr")
        t.logic.tinyfix = tinyfix
        var words = 0
        var nanos = 0L
        for (row in rows) {
            t.editor.text.setLength(0)
            t.editor.cursor = 0
            t.logic.startInput(com.metrokeyboard.engine.FieldOptions())
            val start = System.nanoTime()
            for (c in row) {
                if (c == ' ') { t.logic.onSpace(); words++ } else t.logic.onChar(c.toString())
            }
            nanos += System.nanoTime() - start
        }
        return nanos to words
    }

    /** (window, word start) of every word of [row], as finishWord asks tinyfix at space */
    private fun wordWindows(row: String): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        var start = 0
        for (i in 0..row.length) {
            if (i == row.length || row[i] == ' ') {
                if (i > start) out += row.substring(0, i) to start
                start = i + 1
            }
        }
        return out
    }

    private fun timeEach(n: Int, block: () -> Unit): Double {
        val t = System.nanoTime()
        repeat(n) { block() }
        return (System.nanoTime() - t) / 1e3 / n
    }

    @Test fun timings() {
        val t0 = System.nanoTime()
        val tf = Tinyfix.load(
            TinyfixAssets.mapFile(File(TinyfixTestData.modelDir, "lexicon.bin")),
            TinyfixAssets.mapFile(File(TinyfixTestData.modelDir, "morph.bin")),
            File(TinyfixTestData.modelDir, "known.tsv").readText(),
        )
        val loadMs = (System.nanoTime() - t0) / 1e6
        // TinyfixAssets.contextModel needs an AssetManager: the same files, read directly
        val t1 = System.nanoTime()
        val model = ContextModel(
            SubwordVocab.parse(File(dir, "ctx_vocab.txt").readText()),
            KotlinContextRunner(ContextWeights.parse(TinyfixAssets.mapFile(File(dir, "context.tfx")))),
        )
        measure(tf, model, loadMs, (System.nanoTime() - t1) / 1e6)
    }

    private fun measure(tf: Tinyfix, model: ContextScorer, loadMs: Double, modelMs: Double) {
        val rows = sentences(300)
        val windows = rows.flatMap { wordWindows(it) }
        // warm-up (JIT)
        for ((w, s) in windows) tf.wordResult(w, s, sentenceRules = true)
        for (r in rows.take(100)) tf.sentenceFixes(r, emptyList(), sentenceRules = true, context = false)
        typeAll(rows.take(60), null)
        typeAll(rows.take(60), tf)

        var i = 0
        val word = timeEach(windows.size) { val (w, s) = windows[i++]; tf.wordResult(w, s, sentenceRules = true) }
        i = 0
        val wordNoRules = timeEach(windows.size) { val (w, s) = windows[i++]; tf.wordResult(w, s, sentenceRules = false) }
        i = 0
        val flags = timeEach(windows.size) { val (w, s) = windows[i++]; tf.wordResult(w, s, sentenceRules = true, flags = true) }
        i = 0
        val sentence = timeEach(rows.size) { tf.sentenceFixes(rows[i++], emptyList(), sentenceRules = true, context = false) }
        tf.contextModel = model
        i = 0
        repeat(10) { tf.sentenceFixes(rows[it], emptyList(), sentenceRules = true, context = true) }
        val sentenceModel = timeEach(100) { tf.sentenceFixes(rows[i++], emptyList(), sentenceRules = true, context = true) }
        tf.contextModel = null

        val sample = rows.take(150)
        val (plain, words) = typeAll(sample, null)
        val (with, _) = typeAll(sample, tf)
        println("tinyfix load (lexicon.bin + morph.bin + known.tsv): %.0f ms (cold JVM); context model: %.0f ms".format(loadMs, modelMs))
        println("per word at space, check(sentence so far, range = the word): %.0f µs with sentence rules, %.0f µs without".format(word, wordNoRules))
        println("suggestion bar per key (check + inspect flags for unknown words): %.0f µs".format(flags))
        println("sentence pass: %.2f ms per sentence (rules), %.1f ms with the context model".format(sentence / 1e3, sentenceModel / 1e3))
        println("typing ${sample.size} sentences key by key, bar at every key: %.0f µs per word alone, %.0f µs with tinyfix".format(plain / 1e3 / words, with / 1e3 / words))
        assertTrue(words > 500)
    }
}
