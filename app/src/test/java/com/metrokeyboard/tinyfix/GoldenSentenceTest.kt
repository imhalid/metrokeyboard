package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.CandidateKind
import com.metrokeyboard.engine.tinyfix.Correction
import com.metrokeyboard.engine.tinyfix.KnownMisspellings
import com.metrokeyboard.engine.tinyfix.SentenceResources
import com.metrokeyboard.engine.tinyfix.SentenceRules
import com.metrokeyboard.engine.tinyfix.Turkish.lowerTr
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * P4 parity of SentenceRules (sentence.ts) in isolation: every applySentenceRules() call the TypeScript Corrector makes
 * on the bench rows (tools/make_golden_sentence.ts -> p4_sentence.tsv), with the core corrections it was given, run
 * through the Kotlin port with the same resources Corrector.withSentenceRules passes. Exact match expected.
 */
class GoldenSentenceTest {
    private fun correction(r: List<String>) =
        Correction(r[1].toInt(), r[2].toInt(), r[5], r[6], CandidateKind.of(r[3]), r[4].toDouble())

    @Test
    fun sentenceRulesMatchTypeScript() {
        val lex = TinyfixTestData.lexicon
        val morph = TinyfixTestData.morph
        val known = KnownMisspellings.fromTsv(File(TinyfixTestData.assetsDir, "known.tsv").readText())
        val resources = SentenceResources(
            known = known,
            capitalShare = { lex.capitalShare(it) },
            count = { lex.count(it) },
            pair = { a, b -> lex.pair(a, b) },
            isMorphWord = { morph.isWord(it) },
        )
        val isWord: (String) -> Boolean = { morph.isWord(it) || lex.exactCount(it) >= 20 }
        val nameFor: (String, Boolean) -> String? = { lower, common -> known.nameFor(lower, if (common) 1500.0 else 0.0) }
        val stemsOf: (String) -> List<String>? = { lower -> morph.analyze(lower).map { lowerTr(it.stem) } }

        class Row(val id: String, val text: String, val input: MutableList<Correction> = ArrayList(), val output: MutableList<Correction> = ArrayList())
        val rows = ArrayList<Row>()
        for (r in TinyfixTestData.goldenRows("p4_sentence.tsv")) {
            when (r[0]) {
                "R" -> rows.add(Row("${r[1]} ${r[2]}", r[3]))
                "I" -> rows.last().input.add(correction(r))
                "O" -> rows.last().output.add(correction(r))
            }
        }
        val mismatches = ArrayList<String>()
        var outCount = 0
        val t0 = System.nanoTime()
        for (row in rows) {
            val got = SentenceRules.applySentenceRules(row.text, row.input, isWord, nameFor, stemsOf, resources)
            outCount += row.output.size
            val same = got.size == row.output.size && got.indices.all { i ->
                val a = got[i]
                val b = row.output[i]
                a.start == b.start && a.end == b.end && a.kind == b.kind && a.original == b.original &&
                    a.replacement == b.replacement && a.margin.toRawBits() == b.margin.toRawBits()
            }
            if (!same) mismatches.add("${row.id} \"${row.text}\"\n    ts=${row.output.map { "${it.start}-${it.end} ${it.kind} ${it.original}->${it.replacement}" }}\n    kt=${got.map { "${it.start}-${it.end} ${it.kind} ${it.original}->${it.replacement}" }}")
        }
        val ms = (System.nanoTime() - t0) / 1e6
        println("[golden p4] sentence rules: ${rows.size - mismatches.size}/${rows.size} rows match ($outCount corrections out), ${"%.0f".format(ms)} ms" +
            if (mismatches.isEmpty()) "" else "; first mismatches:\n  " + mismatches.take(20).joinToString("\n  "))
        assertTrue("${mismatches.size} mismatches", mismatches.isEmpty())
    }
}
