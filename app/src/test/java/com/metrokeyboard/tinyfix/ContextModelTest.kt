package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.TinyfixAssets
import com.metrokeyboard.engine.tinyfix.context.ContextFeatures
import com.metrokeyboard.engine.tinyfix.context.ContextWeights
import com.metrokeyboard.engine.tinyfix.context.SubwordVocab
import com.metrokeyboard.engine.tinyfix.context.KotlinContextRunner
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P5 context model: subword tokenizer and packing against context.ts (bit-exact), and the pure-Kotlin int8 runner
 * against onnxruntime-node scores of context.onnx on every context-model call the TypeScript correctAsync() made on
 * the bench rows (tools/make_golden_context.ts), batched exactly like the TypeScript calls.
 */
class ContextModelTest {
    @Test
    fun encodeSubwordsMatchesTypeScript() {
        val rows = TinyfixTestData.goldenRows("p5_subwords.tsv")
        var bad = 0
        val examples = ArrayList<String>()
        for (r in rows) {
            val want = if (r.size < 2 || r[1].isEmpty()) IntArray(0) else r[1].split(',').map { it.toInt() }.toIntArray()
            val got = ContextGolden.vocab.encode(r[0])
            if (!got.contentEquals(want)) {
                bad++
                if (examples.size < 10) examples.add("\"${r[0]}\": ts=${want.toList()} kt=${got.toList()}")
            }
        }
        println("[p5 subwords] ${rows.size - bad}/${rows.size} texts identical; vocab ${ContextGolden.vocab.size} tokens")
        assertEquals("subword mismatches: $examples", 0, bad)
    }

    @Test
    fun packSubwordsMatchesTypeScript() {
        var checked = 0
        for (row in ContextGolden.correctRows) for (call in row.calls) {
            val p = call.packed ?: continue
            val packed = ContextFeatures.packSubwords(ContextGolden.vocab, call.queries)
            assertEquals(p.seqLen, packed.seqLen)
            assertArrayEquals(p.subwords, packed.subwords)
            assertArrayEquals(p.segments, packed.segments)
            var i = 0
            for (q in call.queries) for (c in q.candidates.indices) {
                val f = q.features!![c]
                for (k in 0 until ContextFeatures.FEATURE_DIM) assertEquals(f[k].toFloat(), packed.features[i * ContextFeatures.FEATURE_DIM + k])
                i++
            }
            checked++
        }
        println("[p5 pack] $checked calls with packed tensors identical")
        assertTrue(checked > 100)
    }

    @Test
    fun geluAndErf() {
        val known = mapOf(0.5 to 0.5204998778130465, 1.0 to 0.8427007929497149, 2.0 to 0.9953222650189527, 3.0 to 0.9999779095030014,
            0.1 to 0.1124629160182849, 1.5 to 0.9661051464753108, -0.7 to -0.6778011938374184, 4.0 to 0.9999999845827421)
        for ((x, want) in known) {
            val got = com.metrokeyboard.engine.tinyfix.context.Erf.erf(x)
            assertEquals("erf($x)", want, got, 2e-16)
        }
        assertEquals(0f, KotlinContextRunner.gelu(0f))
        assertEquals(0.8413447f, KotlinContextRunner.gelu(1f), 1e-6f)
    }

    @Test
    fun kotlinRunnerMatchesOnnxRuntime() {
        val calls = ContextGolden.correctRows.flatMap { it.calls }
        val res = ContextGolden.kotlinScores
        var maxDiff = 0.0
        var sumDiff = 0.0
        var count = 0
        val hist = IntArray(6) // ≤1e-6, ≤1e-5, ≤1e-4, ≤1e-3, ≤1e-2, more
        var worst = ""
        calls.forEachIndexed { ci, call ->
            call.scores.forEachIndexed { qi, want ->
                val got = res.scores[ci][qi]
                for (k in want.indices) {
                    val d = Math.abs(got[k] - want[k])
                    sumDiff += d
                    count++
                    hist[when { d <= 1e-6 -> 0; d <= 1e-5 -> 1; d <= 1e-4 -> 2; d <= 1e-3 -> 3; d <= 1e-2 -> 4; else -> 5 }]++
                    if (d > maxDiff) {
                        maxDiff = d
                        worst = "call $ci query $qi cand $k (${call.queries[qi].candidates[k]}): ort=${want[k]} kt=${got[k]}"
                    }
                }
            }
        }
        println("[p5 runner] ${calls.size} calls, $count rows: max |Δ| ${"%.3g".format(maxDiff)}, mean |Δ| ${"%.3g".format(sumDiff / count)}; " +
            "histogram ≤1e-6 ${hist[0]}, ≤1e-5 ${hist[1]}, ≤1e-4 ${hist[2]}, ≤1e-3 ${hist[3]}, ≤1e-2 ${hist[4]}, more ${hist[5]}; worst: $worst")
        println("[p5 runner] golden run, one runner per thread on all cores (contended, incl. JIT warm-up): " +
            "${"%.2f".format(res.cpuMs / res.rows)} ms/row per thread; see runnerLatency for warm single-runner numbers")
        assertTrue("max |Δ| $maxDiff: $worst", maxDiff < 1e-5)
    }

    /** Warm single-thread (and 4-thread) latency, best of 5, on the first golden calls, sequentially, one runner. */
    @Test
    fun runnerLatency() {
        // Model load: tfx parse + weight unpacking + vocabulary (what TinyfixAssets.contextModel does), warm.
        val tfx = java.io.File(TinyfixTestData.assetsDir, "context.tfx")
        val vocabText = java.io.File(TinyfixTestData.assetsDir, "ctx_vocab.txt").readText()
        repeat(3) { ContextWeights.parse(TinyfixAssets.mapFile(tfx)); SubwordVocab.parse(vocabText) }
        val l0 = System.nanoTime()
        ContextWeights.parse(TinyfixAssets.mapFile(tfx))
        SubwordVocab.parse(vocabText)
        println("[p5 latency] model load (context.tfx parse + ctx_vocab.txt): ${"%.1f".format((System.nanoTime() - l0) / 1e6)} ms warm")
        val calls = ContextGolden.correctRows.flatMap { it.calls }.take(400)
        val packed = calls.map { ContextFeatures.packSubwords(ContextGolden.vocab, it.queries) }
        for (threads in intArrayOf(1, 4)) {
            KotlinContextRunner(ContextGolden.weights, threads).use { runner ->
                repeat(2) { for (p in packed) runner.run(p) } // JIT warm-up
                // Best of 5 (hybrid laptop CPUs and other load make single runs noisy).
                val ms = (0 until 5).minOf {
                    val t0 = System.nanoTime()
                    for (p in packed) runner.run(p)
                    (System.nanoTime() - t0) / 1e6
                }
                val rows = packed.sumOf { it.n }
                val tokens = packed.sumOf { it.n.toLong() * it.seqLen }
                println("[p5 latency] threads=$threads: ${packed.size} calls, $rows rows, ${"%.1f".format(tokens.toDouble() / rows)} tokens/row: " +
                    "${"%.2f".format(ms / packed.size)} ms/call, ${"%.2f".format(ms / rows)} ms/row, ${"%.1f".format(ms * 1000 / tokens)} µs/token")
            }
        }
    }
}
