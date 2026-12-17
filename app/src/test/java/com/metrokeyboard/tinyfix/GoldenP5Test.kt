package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.CorrectResult
import com.metrokeyboard.engine.tinyfix.Corrector
import com.metrokeyboard.engine.tinyfix.Settings
import com.metrokeyboard.engine.tinyfix.context.ContextModel
import com.metrokeyboard.engine.tinyfix.context.ContextQuery
import com.metrokeyboard.engine.tinyfix.context.ContextScorer
import com.metrokeyboard.engine.tinyfix.context.KotlinContextRunner
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * P5 parity of the context pass (Corrector.correctWithContext / inspectWithContext) against corrector.ts
 * correctAsync / inspectAsync with context.onnx in onnxruntime-node (tools/make_golden_context.ts), on every bench row
 * (CAREFUL, contractions off, sentenceCase on):
 *  - with the recorded ORT scores replayed, every scorer call (queries, contexts, candidates, 26 features) and every
 *    correction (margin bit for bit), output and flag must be identical;
 *  - with the pure-Kotlin runner's own scores, decisions are compared and mismatches reported with their cause.
 */
class GoldenP5Test {
    /** Answers each call from [answers] while the queries equal the recorded ones; afterwards from [live] (or fails). */
    private class GoldenScorer(
        private val calls: List<ContextGolden.Call>,
        private val answers: List<List<DoubleArray>>,
        private val live: ContextScorer?,
    ) : ContextScorer {
        override val supportsNameContext: Boolean get() = true
        private var next = 0
        var diverged: String? = null
        var queries = 0

        override fun score(queries: List<ContextQuery>): List<DoubleArray> {
            this.queries += queries.size
            if (diverged == null) {
                val problem = if (next >= calls.size) "extra scorer call #${next + 1}" else differs(queries, calls[next].queries)
                if (problem == null) return answers[next++].map { it.copyOf() }
                diverged = "call #${next + 1}: $problem"
            }
            return live?.score(queries) ?: queries.map { DoubleArray(it.candidates.size) }
        }

        fun finish(): String? = diverged ?: if (next != calls.size) "only $next of ${calls.size} scorer calls made" else null

        private fun differs(got: List<ContextQuery>, want: List<ContextQuery>): String? {
            if (got.size != want.size) return "${got.size} queries, want ${want.size}"
            for (i in got.indices) {
                val g = got[i]
                val w = want[i]
                if (g.left != w.left) return "query $i left \"${g.left}\" want \"${w.left}\""
                if (g.right != w.right) return "query $i right \"${g.right}\" want \"${w.right}\""
                if (g.candidates != w.candidates) return "query $i candidates ${g.candidates} want ${w.candidates}"
                val gf = g.features!!
                val wf = w.features!!
                for (c in gf.indices) for (k in gf[c].indices) {
                    if (gf[c][k].toRawBits() != wf[c][k].toRawBits()) return "query $i cand $c (${g.candidates[c]}) feature $k ${gf[c][k]} want ${wf[c][k]}"
                }
            }
            return null
        }
    }

    private val settings = Settings.CAREFUL.copy(contractions = false, sentenceCase = true)
    private fun corrector() = Corrector(TinyfixTestData.lexicon, settings, GoldenP2Test.known, TinyfixTestData.morph)

    /** Input text of each bench row (p2_correct.tsv has the inputs, same rows and settings). */
    private val inputs: Map<String, String> by lazy {
        GoldenP2Test.readGolden("p2_correct.tsv").associate { "${it.file}\u0000${it.id}" to it.input }
    }

    private fun inputOf(row: ContextGolden.Row) = inputs["${row.file}\u0000${row.id}"] ?: error("no input for ${row.file} ${row.id}")

    private fun fmt(c: com.metrokeyboard.engine.tinyfix.Correction) = "${c.start}-${c.end} ${c.kind} ${c.margin} ${c.original}→${c.replacement}"
    private fun fmt(c: ContextGolden.Corr) = "${c.start}-${c.end} ${c.kind} ${c.margin} ${c.original}→${c.replacement}"

    /** null when [res] equals the golden row (corrections incl. margin bits when [exactMargins], output, flags). */
    private fun compare(row: ContextGolden.Row, res: CorrectResult, exactMargins: Boolean, flags: Boolean): String? {
        val ok = res.corrections.size == row.corrections.size && res.corrections.indices.all { i ->
            val k = res.corrections[i]
            val g = row.corrections[i]
            k.start == g.start && k.end == g.end && k.kind.id == g.kind && k.original == g.original && k.replacement == g.replacement &&
                (!exactMargins || k.margin.toRawBits() == g.margin.toDouble().toRawBits())
        } && res.text == row.output
        val flagsOk = !flags || (res.flags.size == row.flags.size && res.flags.indices.all { i ->
            val k = res.flags[i]
            val g = row.flags[i]
            k.start == g.start && k.end == g.end && k.reason.id == g.reason && k.original == g.original && k.suggestions.joinToString("|") == g.suggestions
        })
        if (ok && flagsOk) return null
        val sb = StringBuilder("${row.file} ${row.id}: \"${inputOf(row)}\"\n    ts=${row.corrections.map { fmt(it) }}\n    kt=${res.corrections.map { fmt(it) }}")
        if (!flagsOk) {
            sb.append("\n    ts flags=${row.flags.map { "${it.start}-${it.end} ${it.reason} ${it.original}: ${it.suggestions}" }}")
            sb.append("\n    kt flags=${res.flags.map { "${it.start}-${it.end} ${it.reason} ${it.original}: ${it.suggestions.joinToString("|")}" }}")
        }
        return sb.toString()
    }

    @Test
    fun correctWithContextMatchesTypeScriptOnOrtScores() {
        val corrector = corrector()
        val bad = ArrayList<String>()
        var queries = 0
        var corrections = 0
        for (row in ContextGolden.correctRows) {
            val scorer = GoldenScorer(row.calls, row.calls.map { it.scores }, null)
            val res = corrector.correctWithContext(inputOf(row), scorer)
            queries += scorer.queries
            corrections += res.corrections.size
            val problem = scorer.finish() ?: compare(row, res, exactMargins = true, flags = false)
            if (problem != null) bad.add("${row.file} ${row.id}: $problem")
        }
        println("[golden p5_correct_ctx] ${ContextGolden.correctRows.size - bad.size}/${ContextGolden.correctRows.size} rows identical " +
            "(scorer calls/queries/features and corrections with margins bit for bit); $queries queries, $corrections corrections")
        bad.take(15).forEach { println("  MISMATCH $it") }
        assertEquals("rows differing: ${bad.size}", 0, bad.size)
    }

    @Test
    fun inspectWithContextMatchesTypeScriptOnOrtScores() {
        val corrector = corrector()
        val bad = ArrayList<String>()
        var flags = 0
        var reranked = 0
        for (row in ContextGolden.inspectRows) {
            val scorer = GoldenScorer(row.calls, row.calls.map { it.scores }, null)
            val res = corrector.inspectWithContext(inputOf(row), scorer)
            flags += res.flags.size
            val sync = corrector.inspect(inputOf(row))
            reranked += res.flags.indices.count { i -> sync.flags.getOrNull(i)?.suggestions != res.flags[i].suggestions }
            val problem = scorer.finish()?.let { "${row.file} ${row.id}: \"${inputOf(row)}\": $it" }
                ?: compare(row, res, exactMargins = true, flags = true)
            if (problem != null) bad.add(problem)
        }
        println("[golden p5_inspect_ctx] ${ContextGolden.inspectRows.size - bad.size}/${ContextGolden.inspectRows.size} rows identical; " +
            "$flags flags, $reranked re-ranked by context")
        bad.take(15).forEach { println("  MISMATCH $it") }
        assertEquals("rows differing: ${bad.size}", 0, bad.size)
    }

    /**
     * End to end with the pure-Kotlin runner: each call is answered with the runner's scores for that exact batch
     * (precomputed in parallel; a call that only arises after a different decision runs the runner live).
     */
    @Test
    fun kotlinRunnerDecisionsAndAccuracy() {
        val corrector = corrector()
        val runner = KotlinContextRunner(ContextGolden.weights)
        val live = ContextModel(ContextGolden.vocab, runner)
        val ktScores = ContextGolden.kotlinScores.scores
        var offset = 0
        val bad = ArrayList<String>()
        val rows = ContextGolden.correctRows
        val ktResults = ArrayList<Pair<String, List<Pair<Int, Pair<Int, String>>>>>()
        val tsResults = ArrayList<Pair<String, List<Pair<Int, Pair<Int, String>>>>>()
        for (row in rows) {
            val answers = ktScores.subList(offset, offset + row.calls.size)
            offset += row.calls.size
            val scorer = GoldenScorer(row.calls, answers, live)
            val res = corrector.correctWithContext(inputOf(row), scorer)
            ktResults.add(Pair(res.text, res.corrections.map { Pair(it.start, Pair(it.end, it.replacement)) }))
            tsResults.add(Pair(row.output, row.corrections.map { Pair(it.start, Pair(it.end, it.replacement)) }))
            val problem = compare(row, res, exactMargins = false, flags = false) ?: continue
            // Cause: the largest Kotlin-vs-ORT score difference among this row's calls.
            var worst = 0.0
            for ((ci, call) in row.calls.withIndex()) for ((qi, want) in call.scores.withIndex()) for (k in want.indices) {
                worst = maxOf(worst, Math.abs(answers[ci][qi][k] - want[k]))
            }
            bad.add("$problem\n    cause: max |Δscore| in this row's calls ${"%.3g".format(worst)}" + (scorer.diverged?.let { "; then $it" } ?: ""))
        }
        println("[p5 kotlin runner] ${rows.size - bad.size}/${rows.size} rows with identical corrections and output to TypeScript+ORT")
        bad.forEach { println("  DIFF $it") }

        // Accuracy (bench/run.ts auto-fix table): context off (sync correct, = p2_correct golden) vs on.
        val goldRows = rows.map { GoldenP2Test.GoldRow(it.file, it.id, inputOf(it), it.output) }
        val off = GoldenP2Test.readGolden("p2_correct.tsv").associateBy { "${it.file}\u0000${it.id}" }
        val offResults = rows.map { r ->
            val g = off.getValue("${r.file}\u0000${r.id}")
            Pair(g.output, g.corrections.map { Pair(it.start, Pair(it.end, it.replacement)) })
        }
        println("[p5 accuracy] context OFF (correct):\n" + GoldenP2Test.accuracyTable(goldRows, offResults))
        println("[p5 accuracy] context ON, Kotlin runner (correctWithContext):\n" + GoldenP2Test.accuracyTable(goldRows, ktResults))
        if (bad.isNotEmpty()) println("[p5 accuracy] context ON, TypeScript + onnxruntime:\n" + GoldenP2Test.accuracyTable(goldRows, tsResults))

        // Latency with the live runner (warm), sequential, single thread: per row and per scored query.
        val sample = rows.filter { r -> r.calls.any { it.queries.isNotEmpty() } }.take(300)
        repeat(2) { for (r in sample) corrector.correctWithContext(inputOf(r), live) }
        class Timed(val inner: ContextScorer) : ContextScorer {
            override val supportsNameContext get() = inner.supportsNameContext
            var ns = 0L
            var queries = 0
            var candRows = 0
            override fun score(queries: List<ContextQuery>): List<DoubleArray> {
                val t0 = System.nanoTime()
                val r = inner.score(queries)
                ns += System.nanoTime() - t0
                this.queries += queries.size
                candRows += queries.sumOf { it.candidates.size }
                return r
            }
        }
        val timed = Timed(live)
        val t0 = System.nanoTime()
        for (r in sample) corrector.correctWithContext(inputOf(r), timed)
        val totalMs = (System.nanoTime() - t0) / 1e6
        val t1 = System.nanoTime()
        for (r in sample) corrector.correct(inputOf(r))
        val syncMs = (System.nanoTime() - t1) / 1e6
        println("[p5 latency] ${sample.size} rows with context queries: correctWithContext ${"%.1f".format(totalMs / sample.size)} ms/row " +
            "(sync correct ${"%.2f".format(syncMs / sample.size)} ms/row); model ${"%.1f".format(timed.ns / 1e6 / timed.queries)} ms per " +
            "ambiguous word (${"%.2f".format(timed.candRows.toDouble() / timed.queries)} candidates each), ${"%.2f".format(timed.ns / 1e6 / timed.candRows)} ms/candidate row")
        runner.close()
        assertEquals("Kotlin runner changed decisions on ${bad.size} rows", 0, bad.size)
    }
}
