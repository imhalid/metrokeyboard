package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.Correction
import com.metrokeyboard.engine.tinyfix.Corrector
import com.metrokeyboard.engine.tinyfix.KnownMisspellings
import com.metrokeyboard.engine.tinyfix.Settings
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Phase P2/P4 parity: Corrector.correct() against the TypeScript engine (tools/make_golden.ts) on every bench row.
 * p2_correct_nosentence.tsv: CAREFUL, contractions off, sentenceCase off (no sentence.ts code).
 * p2_correct.tsv: the package default (sentenceCase on), which also runs SentenceRules.
 * Start/end/kind/original/replacement and the output text must match exactly; margins are compared bit for bit
 * (the report also counts |Δ| ≤ 1e-9 separately).
 */
class GoldenP2Test {
    class GoldCorrection(val start: Int, val end: Int, val kind: String, val margin: String, val original: String, val replacement: String)
    class GoldRow(val file: String, val id: String, val input: String, val output: String, val corrections: MutableList<GoldCorrection> = ArrayList())

    companion object {
        val known: KnownMisspellings by lazy { KnownMisspellings.fromTsv(File(TinyfixTestData.assetsDir, "known.tsv").readText()) }

        fun readGolden(name: String, inputs: List<GoldRow>? = null): List<GoldRow> {
            val rows = ArrayList<GoldRow>()
            for (r in TinyfixTestData.goldenRows(name)) {
                when (r[0]) {
                    "R" -> {
                        val input = r.getOrNull(3) ?: inputs!![rows.size].input
                        rows.add(GoldRow(r[1], r[2], input, r.getOrNull(4) ?: ""))
                    }
                    "C" -> rows.last().corrections.add(GoldCorrection(r[1].toInt(), r[2].toInt(), r[3], r[4], r[5], r[6]))
                }
            }
            return rows
        }

        fun apply(text: String, corrections: List<Correction>): String {
            val sb = StringBuilder()
            var cursor = 0
            for (c in corrections) {
                sb.append(text, cursor, c.start).append(c.replacement)
                cursor = c.end
            }
            return sb.append(text, cursor, text.length).toString()
        }

        /** bench_rows.tsv: file id class right. */
        val benchRows: Map<String, Pair<String, String>> by lazy {
            TinyfixTestData.goldenRows("bench_rows.tsv").associate { "${it[0]}\u0000${it[1]}" to Pair(it[2], it[3]) }
        }

        private fun distance(first: String, second: String): Int {
            var previous = IntArray(second.length + 1) { it }
            for (i in 1..first.length) {
                val current = IntArray(second.length + 1)
                current[0] = i
                for (j in 1..second.length) {
                    current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + (if (first[i - 1] == second[j - 1]) 0 else 1))
                }
                previous = current
            }
            return previous[second.length]
        }

        private val WS = Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+")

        private class Tally {
            var good = 0; var total = 0; var fixed = 0; var wrong = 0; var untouched = 0; var cleanRows = 0; var words = 0; var changes = 0
        }

        /** The auto-fix table of bench/run.ts (--no-inspect), per bench directory + class. */
        fun accuracyTable(rows: List<GoldRow>, results: List<Pair<String, List<Pair<Int, Pair<Int, String>>>>>): String {
            val byClass = sortedMapOf<String, Tally>()
            rows.forEachIndexed { index, row ->
                val (cls, right) = benchRows["${row.file}\u0000${row.id}"] ?: error("no bench row ${row.file} ${row.id}")
                val name = row.file.removePrefix("bench/").substringBeforeLast('/') + "/" + cls
                val t = byClass.getOrPut(name) { Tally() }
                val (text, corrections) = results[index]
                val wrong = row.input
                val count = wrong.split(WS).size
                t.total++
                t.words += count
                t.changes += corrections.size
                val before = distance(wrong, right)
                for ((start, rest) in corrections) {
                    val (end, replacement) = rest
                    val alone = wrong.substring(0, start) + replacement + wrong.substring(end)
                    if (distance(alone, right) < before) t.good++
                }
                val isClean = wrong == right
                if (isClean) t.cleanRows++
                if (text == right) { if (isClean) t.untouched++ else t.fixed++ }
                else if (text == wrong) t.untouched++
                else t.wrong++
            }
            fun pct(part: Int, whole: Int) = if (whole == 0) "-" else String.format("%.1f%%", 100.0 * part / whole)
            val sb = StringBuilder("class                          total   fixed   wrong-change   untouched   changed/1000 words   precision\n")
            for ((name, t) in byClass) {
                val isClean = name.endsWith("/clean") || (t.total > 0 && t.cleanRows == t.total)
                sb.append(name.padEnd(30)).append(' ').append(t.total.toString().padStart(5)).append("  ")
                    .append((if (isClean) "-" else pct(t.fixed, t.total)).padStart(6)).append("  ")
                    .append(pct(t.wrong, t.total).padStart(12)).append("  ")
                    .append(pct(t.untouched, t.total).padStart(10)).append("  ")
                    .append(String.format("%.2f", 1000.0 * t.changes / t.words).padStart(10)).append("  ")
                    .append((if (isClean) "-" else pct(t.good, t.changes)).padStart(18)).append('\n')
            }
            return sb.toString()
        }
    }

    private fun runParity(name: String, settings: Settings, rows: List<GoldRow>) {
        val corrector = Corrector(TinyfixTestData.lexicon, settings, known, TinyfixTestData.morph)
        // Warm-up so the timing below is not dominated by class loading / JIT.
        for (row in rows.take(300)) corrector.correct(row.input)
        val mismatches = ArrayList<String>()
        var outputMismatches = 0
        var corrTotal = 0
        var corrExact = 0
        var marginBits = 0
        var marginClose = 0
        val kinds = sortedMapOf<String, Int>()
        val ktResults = ArrayList<Pair<String, List<Pair<Int, Pair<Int, String>>>>>()
        val tsResults = ArrayList<Pair<String, List<Pair<Int, Pair<Int, String>>>>>()
        val t0 = System.nanoTime()
        for (row in rows) {
            val res = corrector.correct(row.input)
            ktResults.add(Pair(res.text, res.corrections.map { Pair(it.start, Pair(it.end, it.replacement)) }))
            val expectedOutput = row.output
            val gold = row.corrections
            tsResults.add(Pair(expectedOutput, gold.map { Pair(it.start, Pair(it.end, it.replacement)) }))
            corrTotal += gold.size
            for (g in gold) kinds[g.kind] = (kinds[g.kind] ?: 0) + 1
            var rowOk = res.corrections.size == gold.size
            for (i in 0 until minOf(res.corrections.size, gold.size)) {
                val k = res.corrections[i]
                val g = gold[i]
                val same = k.start == g.start && k.end == g.end && k.kind.id == g.kind && k.original == g.original && k.replacement == g.replacement
                if (!same) { rowOk = false; continue }
                corrExact++
                val gm = g.margin.toDouble()
                if (gm.toRawBits() == k.margin.toRawBits()) marginBits++
                else if (Math.abs(gm - k.margin) <= 1e-9) marginClose++
                else rowOk = false
            }
            if (res.text != expectedOutput) { outputMismatches++; rowOk = false }
            if (!rowOk) {
                mismatches.add("${row.file} ${row.id}: \"${row.input}\"\n    ts=${gold.map { "${it.start}-${it.end} ${it.kind} ${it.margin} ${it.original}→${it.replacement}" }}\n    kt=${res.corrections.map { "${it.start}-${it.end} ${it.kind} ${it.margin} ${it.original}→${it.replacement}" }}")
            }
        }
        val ms = (System.nanoTime() - t0) / 1e6
        println("[golden $name] rows ${rows.size - mismatches.size}/${rows.size} match; corrections ${corrExact}/${corrTotal} exact " +
            "(margin bit-identical $marginBits, |Δ|≤1e-9 $marginClose); output text mismatches $outputMismatches; kinds $kinds; " +
            String.format("%.1f ms total, %.3f ms/row", ms, ms / rows.size))
        if (mismatches.isNotEmpty()) println("  first mismatches:\n  " + mismatches.take(20).joinToString("\n  "))
        println("[golden $name] accuracy (Kotlin port, HF lexicon.bin/morph.bin/known.tsv):\n" + accuracyTable(rows, ktResults))
        if (mismatches.isNotEmpty()) println("[golden $name] accuracy (TypeScript golden):\n" + accuracyTable(rows, tsResults))
        assertEquals("$name: mismatching rows, e.g. ${mismatches.take(3)}", 0, mismatches.size)
    }

    @Test
    fun correctWithoutSentenceRulesMatchesTypeScript() {
        val full = readGolden("p2_correct.tsv")
        val rows = readGolden("p2_correct_nosentence.tsv", full)
        // Output text of the no-sentence golden = input with its corrections applied.
        val withOutput = rows.map { r ->
            val sb = StringBuilder()
            var cursor = 0
            for (c in r.corrections) { sb.append(r.input, cursor, c.start).append(c.replacement); cursor = c.end }
            GoldRow(r.file, r.id, r.input, sb.append(r.input, cursor, r.input.length).toString(), r.corrections)
        }
        runParity("p2_correct_nosentence", Settings.CAREFUL.copy(contractions = false, sentenceCase = false), withOutput)
    }

    @Test
    fun correctWithSentenceRulesMatchesTypeScript() {
        runParity("p2_correct", Settings.CAREFUL.copy(contractions = false, sentenceCase = true), readGolden("p2_correct.tsv"))
    }
}
