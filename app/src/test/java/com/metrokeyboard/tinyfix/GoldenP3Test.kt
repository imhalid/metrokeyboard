package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.Corrector
import com.metrokeyboard.engine.tinyfix.Settings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase P3 parity: Corrector.inspect() flags (span, reason, original, suggestions in order) against the TypeScript
 * engine (tools/make_golden.ts p3_inspect.tsv) on every bench row; inspect()'s corrections must equal correct()'s.
 */
class GoldenP3Test {
    private class GoldFlag(val start: Int, val end: Int, val reason: String, val original: String, val suggestions: String)
    private class Row(val file: String, val id: String, val flags: MutableList<GoldFlag> = ArrayList(), var output: String? = null)

    @Test
    fun inspectFlagsMatchTypeScript() {
        val inputs = GoldenP2Test.readGolden("p2_correct.tsv")
        val rows = ArrayList<Row>()
        for (r in TinyfixTestData.goldenRows("p3_inspect.tsv")) {
            when (r[0]) {
                "R" -> rows.add(Row(r[1], r[2]))
                "F" -> rows.last().flags.add(GoldFlag(r[1].toInt(), r[2].toInt(), r[3], r[4], r.getOrElse(5) { "" }))
                "X" -> rows.last().output = r[1]
            }
        }
        assertEquals(inputs.size, rows.size)
        val corrector = Corrector(TinyfixTestData.lexicon, Settings.CAREFUL.copy(contractions = false, sentenceCase = true), GoldenP2Test.known, TinyfixTestData.morph)
        for (row in inputs.take(300)) corrector.inspect(row.input)
        val mismatches = ArrayList<String>()
        var flagsTotal = 0
        var flagsExact = 0
        val reasons = sortedMapOf<String, Int>()
        val t0 = System.nanoTime()
        for ((i, row) in rows.withIndex()) {
            val input = inputs[i]
            assertEquals(input.id, row.id)
            val res = corrector.inspect(input.input)
            var ok = res.text == (row.output ?: input.output) && res.corrections.size == input.corrections.size
            flagsTotal += row.flags.size
            for (g in row.flags) reasons[g.reason] = (reasons[g.reason] ?: 0) + 1
            if (res.flags.size != row.flags.size) ok = false
            for (j in 0 until minOf(res.flags.size, row.flags.size)) {
                val k = res.flags[j]
                val g = row.flags[j]
                if (k.start == g.start && k.end == g.end && k.reason.id == g.reason && k.original == g.original && k.suggestions.joinToString("|") == g.suggestions) {
                    flagsExact++
                } else {
                    ok = false
                }
            }
            if (!ok) {
                mismatches.add("${row.file} ${row.id}: \"${input.input}\"\n    ts=${row.flags.map { "${it.start}-${it.end} ${it.reason} ${it.original} ${it.suggestions}" }}\n    kt=${res.flags.map { "${it.start}-${it.end} ${it.reason.id} ${it.original} ${it.suggestions.joinToString("|")}" }}")
            }
        }
        val ms = (System.nanoTime() - t0) / 1e6
        println("[golden p3_inspect] rows ${rows.size - mismatches.size}/${rows.size} match; flags $flagsExact/$flagsTotal exact; reasons $reasons; " +
            String.format("%.1f ms total, %.3f ms/row", ms, ms / rows.size))
        if (mismatches.isNotEmpty()) println("  first mismatches:\n  " + mismatches.take(20).joinToString("\n  "))
        assertEquals("p3: mismatching rows, e.g. ${mismatches.take(3)}", 0, mismatches.size)
    }
}
