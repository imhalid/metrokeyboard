package com.metrokeyboard.tinyfixen

import com.metrokeyboard.engine.tinyfixen.EnFix
import com.metrokeyboard.engine.tinyfixen.EnglishTinyfix
import com.metrokeyboard.engine.tinyfixen.OnnxModel
import com.metrokeyboard.engine.tinyfixen.OnnxWrongWordModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * English tinyfix (engine/tinyfixen/, a port of github.com/cfahlgren1/tinyfix) against the upstream package: the
 * model's scores from the ONNX reference evaluator, and the fixes of the npm package itself (version 0.1.1, model
 * revision 8efdf5cd) on a corpus of sentences.
 */
class EnglishTinyfixTest {
    private val assets = File("models/tinyfix-en")
    private val res = File("src/test/resources/tinyfix-en")

    private val engine: EnglishTinyfix by lazy {
        EnglishTinyfix.load(
            File(assets, "words.txt").readText(),
            File(assets, "wrong-word.onnx").readBytes(),
            File(assets, "wrong-word-vocab.txt").readText(),
            File(assets, "wrong-word-confusions.txt").readText(),
        )
    }

    @Test
    fun modelMatchesTheReferenceEvaluator() {
        val model = OnnxWrongWordModel.load(File(assets, "wrong-word.onnx").readBytes())
        var cases = 0
        var worst = 0.0
        for (line in File(res, "model-golden.txt").readLines().filter { it.isNotBlank() }) {
            val (l, r, c, s) = line.split("|")
            val left = l.trim().split(" ").map { it.toInt() }.toIntArray()
            val right = r.trim().split(" ").filter { it.isNotEmpty() }.map { it.toInt() }.toIntArray()
            val rows = c.split(";").map { row -> row.trim().split(" ").map { it.toInt() } }
            val want = s.trim().split(" ").map { it.toFloat() }
            val got = model.score(left, right.let { IntArray(4) { i -> it.getOrElse(i) { 0 } } }, rows.flatten().toIntArray(), rows.size)
            assertEquals(want.size, got.size)
            for (k in want.indices) {
                val d = Math.abs(want[k] - got[k]).toDouble()
                if (d > worst) worst = d
                // the reference evaluator rounds the activations a hair differently from onnxruntime (a one-step flip of
                // a quantized value moves a score by a few hundredths); the sentences below match the real runtime
                assertTrue("case $cases score $k: want ${want[k]} got ${got[k]}", d < 0.1)
            }
            cases++
        }
        println("model parity: $cases cases, worst |diff| = $worst")
        assertTrue(cases >= 30)
    }

    private fun parse(spec: String): List<List<String>> =
        if (spec.isEmpty()) emptyList() else spec.split("|").map { it.split(":") }

    private fun show(fixes: List<EnFix>) = fixes.map { listOf(it.from.toString(), it.to.toString(), it.original, it.replacement, it.kind.name.lowercase()) }

    @Test
    fun fixesMatchTheUpstreamPackage() {
        var n = 0
        val misses = ArrayList<String>()
        for (line in File(res, "parity.tsv").readLines().filter { it.isNotBlank() }) {
            val cols = line.split("\t")
            val text = cols[0].replace("\\n", "\n")
            // upstream reads the "zel" of "güzel" as an English word; the port leaves words next to other letters alone
            val want = parse(cols.getOrElse(1) { "" }).filter { w ->
                val a = text.getOrNull(w[0].toInt() - 1)
                val b = text.getOrNull(w[1].toInt())
                !((a != null && a.isLetter() && a.code > 127) || (b != null && b.isLetter() && b.code > 127))
            }
            val got = engine.check(text)
            val gotShown = show(got)
            val wantShown = want.map { it.take(5) }
            if (gotShown != wantShown) misses += "$text\n   want $wantShown\n   got  $gotShown"
            else for ((w, g) in want.zip(got)) {
                assertTrue("confidence for ${w[2]}: want ${w[5]} got ${g.confidence}", Math.abs(w[5].toDouble() - g.confidence) < 2e-3)
            }
            n++
        }
        println("fix parity: $n sentences, ${misses.size} differ")
        assertTrue("differences:\n" + misses.joinToString("\n"), misses.isEmpty())
    }

    @Test
    fun kindsFilterLikeUpstream() {
        for (line in File(res, "parity-kinds.tsv").readLines().filter { it.isNotBlank() }) {
            val (raw, kind, spec) = line.split("\t").let { Triple(it[0], it[1], it.getOrElse(2) { "" }) }
            val k = if (kind == "spelling") EnFix.Kind.SPELLING else EnFix.Kind.CONTEXT
            val got = show(engine.check(raw.replace("\\n", "\n"), kinds = setOf(k)))
            assertEquals("$kind in: $raw", parse(spec).map { it.take(5) }, got)
        }
    }

    @Test
    fun readmeExamples() {
        val text = "I got a letter form the bank and did not recieve it."
        assertEquals("I got a letter from the bank and did not receive it.", EnglishTinyfix.apply(text, engine.check(text)))
        val ignored = "I will send it form home."
        engine.ignore("form")
        assertTrue(engine.check(ignored).isEmpty())
        engine.unignore("form")
        assertEquals(1, engine.check(ignored).size)
    }

    @Test
    fun wordsOfOtherAlphabetsAreLeftAlone() {
        // "çok" would otherwise be read as "ok"
        assertTrue(engine.check("Bu çok güzel").isEmpty())
        // and the caller's own words are skipped
        assertTrue(engine.check("I got a letter form the bank", skip = { it == "form" }).isEmpty())
    }
}
