package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.TinyfixAssets
import com.metrokeyboard.engine.tinyfix.context.ContextFeatures
import com.metrokeyboard.engine.tinyfix.context.ContextQuery
import com.metrokeyboard.engine.tinyfix.context.ContextWeights
import com.metrokeyboard.engine.tinyfix.context.KotlinContextRunner
import com.metrokeyboard.engine.tinyfix.context.SubwordVocab
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Shared loaders for the P5 golden files (tools/make_golden_context.ts). */
object ContextGolden {
    class Call(val queries: List<ContextQuery>, val scores: List<DoubleArray>, var packed: Packed? = null)
    class Packed(val seqLen: Int, val subwords: IntArray, val segments: IntArray)
    class Corr(val start: Int, val end: Int, val kind: String, val margin: String, val original: String, val replacement: String)
    class Flag(val start: Int, val end: Int, val reason: String, val original: String, val suggestions: String)
    class Row(val file: String, val id: String) {
        val calls = ArrayList<Call>()
        val corrections = ArrayList<Corr>()
        val flags = ArrayList<Flag>()
        var output = ""
    }

    val vocab: SubwordVocab by lazy { SubwordVocab.parse(File(TinyfixTestData.assetsDir, "ctx_vocab.txt").readText()) }
    val weights: ContextWeights by lazy { ContextWeights.parse(TinyfixAssets.mapFile(File(TinyfixTestData.assetsDir, "context.tfx"))) }

    private fun ints(s: String): IntArray = if (s.isEmpty()) IntArray(0) else s.split(',').map { it.toInt() }.toIntArray()

    fun read(name: String): List<Row> {
        val rows = ArrayList<Row>()
        var pendingQueries = 0
        var q: MutableList<ContextQuery>? = null
        var sc: MutableList<DoubleArray>? = null
        for (r in TinyfixTestData.goldenRows(name)) {
            val row = rows.lastOrNull()
            when (r[0]) {
                "R" -> rows.add(Row(r[1], r[2]))
                "K" -> {
                    pendingQueries = r[1].toInt()
                    q = ArrayList()
                    sc = ArrayList()
                    row!!.calls.add(Call(q, sc))
                }
                "Q" -> {
                    val feats = if (r[4].isEmpty()) null else r[4].split(';').map { f -> f.split(',').map { it.toDouble() }.toDoubleArray() }
                    q!!.add(ContextQuery(r[1], r[2], r[3].split('\u001f'), feats))
                    pendingQueries--
                }
                "S" -> sc!!.add(r[1].split(',').map { it.toDouble() }.toDoubleArray())
                "P" -> row!!.calls.last().packed = Packed(r[1].toInt(), ints(r[2]), ints(r[3]))
                "C" -> row!!.corrections.add(Corr(r[1].toInt(), r[2].toInt(), r[3], r[4], r[5], r[6]))
                "F" -> row!!.flags.add(Flag(r[1].toInt(), r[2].toInt(), r[3], r[4], r.getOrElse(5) { "" }))
                "X" -> row!!.output = r[1]
            }
        }
        check(pendingQueries == 0)
        return rows
    }

    val correctRows: List<Row> by lazy { read("p5_correct_ctx.tsv") }
    val inspectRows: List<Row> by lazy { read("p5_inspect_ctx.tsv") }

    /** Kotlin runner scores of every correctRows call (computed once per test JVM, shared by the P5 tests). */
    val kotlinScores: RunnerScores by lazy { runAll(correctRows.flatMap { it.calls }) }

    /** Kotlin runner scores for every golden call (same batches as ORT), computed in parallel; plus timing. */
    class RunnerScores(val scores: List<List<DoubleArray>>, val rows: Int, val tokens: Long, val cpuMs: Double)

    fun runAll(calls: List<Call>): RunnerScores {
        val threads = maxOf(1, Runtime.getRuntime().availableProcessors() - 1)
        val pool = Executors.newFixedThreadPool(threads)
        val runners = ThreadLocal.withInitial { KotlinContextRunner(weights) }
        try {
            val tasks = calls.map { call ->
                Callable {
                    val packed = ContextFeatures.packSubwords(vocab, call.queries)
                    val t0 = System.nanoTime()
                    val flat = runners.get().run(packed)
                    val ns = System.nanoTime() - t0
                    var i = 0
                    val out = call.queries.map { query -> DoubleArray(query.candidates.size) { flat[i++].toDouble() } }
                    Triple(out, packed.n.toLong() * packed.seqLen, ns)
                }
            }
            val results = pool.invokeAll(tasks).map { it.get() }
            return RunnerScores(results.map { it.first }, calls.sumOf { c -> c.queries.sumOf { it.candidates.size } },
                results.sumOf { it.second }, results.sumOf { it.third } / 1e6)
        } finally {
            pool.shutdownNow()
        }
    }
}
