package com.metrokeyboard.engine.tinyfix.context

import com.metrokeyboard.engine.tinyfix.context.ContextWeights.Companion.DIM
import com.metrokeyboard.engine.tinyfix.context.ContextWeights.Companion.EMB
import com.metrokeyboard.engine.tinyfix.context.ContextWeights.Companion.FFN
import com.metrokeyboard.engine.tinyfix.context.ContextWeights.Companion.HEADS
import com.metrokeyboard.engine.tinyfix.context.ContextWeights.Companion.HEAD_DIM
import com.metrokeyboard.engine.tinyfix.context.ContextWeights.Companion.MAX_LEN
import java.io.Closeable
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Pure-Kotlin int8 inference of tinyfix-tr's ContextScorerV3 (py/context_arch.py) as exported to context.onnx,
 * reproducing what onnxruntime 1.20 (CPU, default graph optimizations, x86-64 FMA3 kernels) computes:
 *  - DynamicQuantizeLinear: uint8, ONE scale/zero point per tensor, over the whole batch (all rows and padded
 *    positions), so a row's score depends on the other rows of the same call, exactly as in ORT;
 *    scale = (max(0,max) - min(0,min)) / 255, zp = round-half-even(clamp(-min/scale)), q = rhe(x/scale) + zp clamped.
 *  - MatMulInteger: exact int32 sums of (a - za)(w - zw), then float(acc) * (sa * sw) + bias.
 *  - The fused kernels ORT's optimizer swaps in, emulated bit for bit: Gelu/BiasGelu with MLAS's erf polynomial
 *    ([MlasErf]), MLAS Softmax ([MlasSoftmax]: its exp polynomial, 8-lane sums), SGEMM dot products as single
 *    fused-multiply-add chains, ReduceSum as MLAS's 1xN GEMM (groups of 4 rows), float LayerNormalization.
 *  - -1e4 key mask, 5-way pooling, ctx_head + feat_head, folded calibration.
 * Result: max |Δ| 9.5e-7 against ORT over 26,151 golden rows (GoldenP5Test / ContextModelTest). Fused multiply-add
 * is emulated in double (Math.fma(float) needs API 33), so ARM devices compute the same numbers as x86.
 *
 * Not thread-safe (reuses its buffers); use one instance per thread, or [threads] > 1 to split the rows of one call
 * over an internal pool. [close] stops that pool.
 */
class KotlinContextRunner(private val w: ContextWeights, threads: Int = 1) : ContextRunner, Closeable {
    private val threads = maxOf(1, threads)
    private val pool: ExecutorService? = if (this.threads > 1) {
        Executors.newFixedThreadPool(this.threads) { r -> Thread(r, "tinyfix-ctx").apply { isDaemon = true } }
    } else {
        null
    }

    private class Scratch {
        val acc = IntArray(3 * DIM)
        val scores = FloatArray(MAX_LEN)
        val lanes = FloatArray(8)
        val kT = FloatArray(HEAD_DIM * MAX_LEN)
        val v = FloatArray(MAX_LEN * HEAD_DIM)
        val dots = FloatArray(MAX_LEN)
        val out = FloatArray(HEAD_DIM)
        var min = 0f
        var max = 0f
    }

    private val scratch = Array(this.threads) { Scratch() }

    // Activation buffers, grown on demand (M = n * seqLen tokens).
    private var capTokens = 0
    private var x = FloatArray(0) // residual stream [M, DIM]
    private var emb = FloatArray(0) // token embeddings [M, EMB]
    private var buf = FloatArray(0) // LN / attention outputs, final hidden states [M, DIM]
    private var ff = FloatArray(0) // FFN hidden [M, FFN]
    private var qkv = FloatArray(0) // [M, 3*DIM]
    private var qa = IntArray(0) // centered quantized activations [M, FFN]
    private var present = BooleanArray(0)
    private var logits = FloatArray(0) // attention-pool logits [M]

    /** Test hook: receives named intermediate tensors (copies) when set. */
    internal var debug: ((String, FloatArray) -> Unit)? = null

    private fun dbg(name: String, a: FloatArray, size: Int) {
        debug?.invoke(name, a.copyOf(size))
    }

    private var n = 0
    private var seqLen = 0
    private lateinit var rows: PackedRows

    override fun run(rows: PackedRows): FloatArray {
        val n = rows.n
        if (n == 0) return FloatArray(0)
        val t = rows.seqLen
        require(t in 1..MAX_LEN) { "seqLen $t out of range" }
        val m = n * t
        ensure(m)
        this.n = n
        this.seqLen = t
        this.rows = rows
        for (i in 0 until m) present[i] = rows.subwords[i] != 0

        // Token embedding: int8 row * row scale, then tok_proj (DynamicQuantizeLinear + MatMulInteger) + seg + pos.
        stage { s, from, to -> embed(s, from, to) }
        var qp = reduceQuant()
        stage { s, from, to ->
            quantize(emb, from * t * EMB, to * t * EMB, qp, qa)
            val sc = qp.scale * w.tokProj.scale
            products(w.tokProj, qa, from * t, to * t, scratch[s]) { tok, acc ->
                val segBase = rows.segments[tok] * DIM
                val posBase = (tok % t) * DIM
                val o = tok * DIM
                for (j in 0 until DIM) x[o + j] = (acc[j].toFloat() * sc + w.seg[segBase + j]) + w.pos[posBase + j]
            }
            layerNorm(x, buf, from * t, to * t, w.ln1W[0], w.ln1B[0], scratch[s])
        }
        dbg("x0", x, m * DIM)
        dbg("b0.ln1", buf, m * DIM)
        for (b in 0 until ContextWeights.BLOCKS) {
            // Attention.
            qp = reduceQuant()
            stage { s, from, to ->
                quantize(buf, from * t * DIM, to * t * DIM, qp, qa)
                linear(w.qkv[b], qa, from * t, to * t, qp.scale, qkv, scratch[s])
                for (r in from until to) attention(r, scratch[s])
                minMax(buf, from * t * DIM, to * t * DIM, scratch[s])
            }
            dbg("b$b.qkv", qkv, m * 3 * DIM)
            dbg("b$b.att", buf, m * DIM)
            qp = reduceQuant()
            stage { s, from, to ->
                quantize(buf, from * t * DIM, to * t * DIM, qp, qa)
                residual(w.proj[b], qa, from * t, to * t, qp.scale, scratch[s])
                layerNorm(x, buf, from * t, to * t, w.ln2W[b], w.ln2B[b], scratch[s])
            }
            dbg("b$b.x1", x, m * DIM)
            dbg("b$b.ln2", buf, m * DIM)
            // Feed-forward.
            qp = reduceQuant()
            stage { s, from, to ->
                quantize(buf, from * t * DIM, to * t * DIM, qp, qa)
                linear(w.fc1[b], qa, from * t, to * t, qp.scale, ff, scratch[s])
                gelu(ff, from * t * FFN, to * t * FFN)
                minMax(ff, from * t * FFN, to * t * FFN, scratch[s])
            }
            dbg("b$b.gelu", ff, m * FFN)
            qp = reduceQuant()
            val last = b == ContextWeights.BLOCKS - 1
            stage { s, from, to ->
                quantize(ff, from * t * FFN, to * t * FFN, qp, qa)
                residual(w.fc2[b], qa, from * t, to * t, qp.scale, scratch[s])
                if (last) layerNorm(x, buf, from * t, to * t, w.normW, w.normB, scratch[s])
                else layerNorm(x, buf, from * t, to * t, w.ln1W[b + 1], w.ln1B[b + 1], scratch[s])
            }
            dbg("b$b.x2", x, m * DIM)
        }
        // buf = final hidden states h [M, DIM]. Attention-pool logits need their own quantization of h.
        qp = reduceQuant()
        val pooled = FloatArray(n * 5 * DIM)
        stage { s, from, to ->
            quantize(buf, from * t * DIM, to * t * DIM, qp, qa)
            linear(w.attnScore, qa, from * t, to * t, qp.scale, logits, scratch[s])
            for (r in from until to) pool(r, pooled, scratch[s])
        }
        dbg("h", buf, m * DIM)
        dbg("pooled", pooled, n * 5 * DIM)
        return heads(pooled)
    }

    // ------------------------------------------------------------------------------------------------ stages

    private class QuantParams(val scale: Float, val zp: Int)

    private fun interface Stage {
        fun run(chunk: Int, rowFrom: Int, rowTo: Int)
    }

    private fun stage(body: Stage) {
        for (s in scratch) {
            s.min = Float.POSITIVE_INFINITY
            s.max = Float.NEGATIVE_INFINITY
        }
        val p = pool
        val chunks = minOf(threads, n)
        if (p == null || chunks <= 1) {
            body.run(0, 0, n)
            return
        }
        val tasks = ArrayList<Callable<Unit>>(chunks)
        for (c in 0 until chunks) {
            val from = n * c / chunks
            val to = n * (c + 1) / chunks
            tasks.add(Callable { body.run(c, from, to) })
        }
        for (f in p.invokeAll(tasks)) f.get()
    }

    /** Global min/max of the last stage -> DynamicQuantizeLinear parameters (ORT GetQuantizationParameter). */
    private fun reduceQuant(): QuantParams {
        var mn = Float.POSITIVE_INFINITY
        var mx = Float.NEGATIVE_INFINITY
        for (s in scratch) {
            if (s.min < mn) mn = s.min
            if (s.max > mx) mx = s.max
        }
        return quantParams(mn, mx)
    }

    private fun ensure(m: Int) {
        if (m <= capTokens) return
        val cap = maxOf(m, capTokens * 2, 256)
        x = FloatArray(cap * DIM)
        emb = FloatArray(cap * EMB)
        buf = FloatArray(cap * DIM)
        ff = FloatArray(cap * FFN)
        qkv = FloatArray(cap * 3 * DIM)
        qa = IntArray(cap * FFN)
        present = BooleanArray(cap)
        logits = FloatArray(cap)
        capTokens = cap
    }

    // ------------------------------------------------------------------------------------------------ ops

    private fun embed(s: Int, from: Int, to: Int) {
        val sc = scratch[s]
        for (tok in from * seqLen until to * seqLen) {
            val id = rows.subwords[tok]
            require(id in 0 until ContextWeights.VOCAB) { "subword id $id out of range" }
            val scale = w.tokScale[id]
            val src = id * EMB
            val o = tok * EMB
            for (e in 0 until EMB) emb[o + e] = w.tokQ[src + e].toFloat() * scale
        }
        minMax(emb, from * seqLen * EMB, to * seqLen * EMB, sc)
    }

    private fun minMax(a: FloatArray, from: Int, to: Int, s: Scratch) {
        var mn = s.min
        var mx = s.max
        for (i in from until to) {
            val v = a[i]
            if (v < mn) mn = v
            if (v > mx) mx = v
        }
        s.min = mn
        s.max = mx
    }

    /** a[from, to) -> centered uint8 values (q - zp) into [out] at the same offsets. */
    private fun quantize(a: FloatArray, from: Int, to: Int, qp: QuantParams, out: IntArray) {
        val scale = qp.scale
        val lo = (0 - qp.zp).toFloat()
        val hi = (255 - qp.zp).toFloat()
        for (i in from until to) {
            var v = a[i] / scale
            if (v < lo) v = lo
            if (v > hi) v = hi
            out[i] = Math.rint(v.toDouble()).toInt()
        }
    }

    /**
     * acc[0, N) = Σ_k qa[aOff + k] * w[k, :] (int32, exact in any order) for each token in [from, to), handed to
     * [body] with the token index.
     */
    private inline fun products(lin: ContextWeights.Linear, qa: IntArray, from: Int, to: Int, s: Scratch, body: (Int, IntArray) -> Unit) {
        for (tok in from until to) {
            matmulRow(lin, qa, tok * lin.k, s.acc)
            body(tok, s.acc)
        }
    }

    /**
     * Four weight rows per pass, every array indexed by the same j so the JIT vectorizes the loop (a two-token
     * variant measured slower); groups whose four activations are all zero are skipped.
     */
    private fun matmulRow(lin: ContextWeights.Linear, qa: IntArray, aOff: Int, acc: IntArray) {
        val nOut = lin.n
        val rows = lin.rows
        val kk = lin.k
        java.util.Arrays.fill(acc, 0, nOut, 0)
        var k = 0
        while (k + 3 < kk) {
            val a0 = qa[aOff + k]
            val a1 = qa[aOff + k + 1]
            val a2 = qa[aOff + k + 2]
            val a3 = qa[aOff + k + 3]
            if ((a0 or a1 or a2 or a3) != 0) {
                val w0 = rows[k]
                val w1 = rows[k + 1]
                val w2 = rows[k + 2]
                val w3 = rows[k + 3]
                for (j in 0 until nOut) acc[j] += (a0 * w0[j] + a1 * w1[j]) + (a2 * w2[j] + a3 * w3[j])
            }
            k += 4
        }
        while (k < kk) {
            val a0 = qa[aOff + k]
            if (a0 != 0) {
                val w0 = rows[k]
                for (j in 0 until nOut) acc[j] += a0 * w0[j]
            }
            k++
        }
    }

    /** out[tok, :] = float(acc) * (sa * sw) + bias for tokens [from, to); qa rows have stride K. */
    private fun linear(lin: ContextWeights.Linear, qa: IntArray, from: Int, to: Int, sa: Float, out: FloatArray, s: Scratch) {
        val sc = sa * lin.scale
        val bias = lin.bias!!
        val nOut = lin.n
        products(lin, qa, from, to, s) { tok, acc ->
            val o = tok * nOut
            for (j in 0 until nOut) out[o + j] = bias[j] + acc[j].toFloat() * sc
        }
    }

    /** x[tok, :] += bias + float(acc) * (sa * sw). */
    private fun residual(lin: ContextWeights.Linear, qa: IntArray, from: Int, to: Int, sa: Float, s: Scratch) {
        val sc = sa * lin.scale
        val bias = lin.bias!!
        products(lin, qa, from, to, s) { tok, acc ->
            val o = tok * DIM
            for (j in 0 until DIM) x[o + j] = x[o + j] + (bias[j] + acc[j].toFloat() * sc)
        }
    }

    /** ORT LayerNormalization (float): y = (x - mean) / sqrt(E[x²] - mean² + eps) * w + b; also tracks min/max of y. */
    private fun layerNorm(src: FloatArray, dst: FloatArray, from: Int, to: Int, gamma: FloatArray, beta: FloatArray, s: Scratch) {
        val eps = w.lnEps
        var mn = s.min
        var mx = s.max
        for (tok in from until to) {
            val o = tok * DIM
            var mean = 0f
            var meanSq = 0f
            for (j in 0 until DIM) {
                val v = src[o + j]
                mean += v
                meanSq += v * v
            }
            mean /= DIM
            val std = Math.sqrt((meanSq / DIM - mean * mean + eps).toDouble()).toFloat()
            for (j in 0 until DIM) {
                val y = (src[o + j] - mean) / std * gamma[j] + beta[j]
                dst[o + j] = y
                if (y < mn) mn = y
                if (y > mx) mx = y
            }
        }
        s.min = mn
        s.max = mx
    }

    private fun gelu(a: FloatArray, from: Int, to: Int) {
        for (i in from until to) a[i] = gelu(a[i])
    }

    /**
     * Multi-head self-attention of row [r]: qkv -> buf (heads concatenated). Mirrors ORT's MatMul (MLAS SGEMM: one
     * fused multiply-add chain per output), scale, -1e4 key mask and MLAS Softmax.
     */
    private fun attention(r: Int, s: Scratch) {
        val t = seqLen
        val base = r * t
        val scale = w.attnScale
        val sc = s.scores
        val kT = s.kT
        val v = s.v
        val dots = s.dots
        val acc = s.out
        for (h in 0 until HEADS) {
            val qOff = h * HEAD_DIM
            val kOff = DIM + h * HEAD_DIM
            val vOff = 2 * DIM + h * HEAD_DIM
            // K transposed [HEAD_DIM, t] and V [t, HEAD_DIM] of this head, contiguous, so the inner loops below run
            // many independent accumulation chains (each output keeps ORT's own summation order).
            for (j in 0 until t) {
                val src = (base + j) * 3 * DIM
                for (d in 0 until HEAD_DIM) {
                    kT[d * t + j] = qkv[src + kOff + d]
                    v[j * HEAD_DIM + d] = qkv[src + vOff + d]
                }
            }
            for (i in 0 until t) {
                val qi = (base + i) * 3 * DIM + qOff
                java.util.Arrays.fill(dots, 0, t, 0f)
                for (d in 0 until HEAD_DIM) {
                    val qd = qkv[qi + d].toDouble()
                    val ko = d * t
                    for (j in 0 until t) dots[j] = (qd * kT[ko + j] + dots[j]).toFloat()
                }
                for (j in 0 until t) sc[j] = dots[j] * scale + (if (present[base + j]) MASK_ZERO else w.mask)
                MlasSoftmax.softmax(sc, 0, t, s.lanes)
                java.util.Arrays.fill(acc, 0, HEAD_DIM, 0f)
                for (j in 0 until t) {
                    val p = sc[j].toDouble()
                    val vo = j * HEAD_DIM
                    for (d in 0 until HEAD_DIM) acc[d] = (p * v[vo + d] + acc[d]).toFloat()
                }
                System.arraycopy(acc, 0, buf, (base + i) * DIM + h * HEAD_DIM, HEAD_DIM)
            }
        }
    }

    /** 5-way pooling of row [r] over the final hidden states (buf) into pooled[r, 0..960). */
    private fun pool(r: Int, pooled: FloatArray, s: Scratch) {
        val t = seqLen
        val base = r * t
        val seg = rows.segments
        val out = r * 5 * DIM
        var candCount = 0f
        var leftCount = 0f
        var rightCount = 0f
        for (i in 0 until t) {
            if (seg[base + i] == 2) candCount += 1f
            if (leftEdge(base, i)) leftCount += 1f
            if (rightEdge(base, i)) rightCount += 1f
        }
        candCount = maxOf(candCount, 1f)
        leftCount = maxOf(leftCount, 1f)
        rightCount = maxOf(rightCount, 1f)
        // Attention pool weights: softmax(logit - (1 - present) * 1e4).
        val lg = s.scores
        for (i in 0 until t) lg[i] = logits[base + i] - (if (present[base + i]) 0f else w.poolMask)
        MlasSoftmax.softmax(lg, 0, t, s.lanes)
        // ReduceSum over T runs as a 1 x T by T x 192 MatMul with ones (MLAS SgemmKernelM1Avx): groups of four rows
        // summed left to right, each group added to the running total, then a group of two, then one.
        val g = t / 4 * 4
        for (d in 0 until DIM) {
            var mean = 0f
            var max = Float.NEGATIVE_INFINITY
            var left = 0f
            var right = 0f
            var att = 0f
            var i = 0
            while (i < t) {
                val step = if (i < g) 4 else if (t - i >= 2) 2 else 1
                var gm = 0f
                var gl = 0f
                var gr = 0f
                var ga = 0f
                for (k in i until i + step) {
                    val h = buf[(base + k) * DIM + d]
                    val cm = if (seg[base + k] == 2) 1f else 0f
                    val masked = h * cm
                    val mv = masked - (1f - cm) * w.poolMask
                    if (mv > max) max = mv
                    val lv = if (leftEdge(base, k)) h else h * 0f
                    val rv = if (rightEdge(base, k)) h else h * 0f
                    val av = h * lg[k]
                    if (k == i) {
                        gm = masked; gl = lv; gr = rv; ga = av
                    } else {
                        gm += masked; gl += lv; gr += rv; ga += av
                    }
                }
                mean = gm + mean
                left = gl + left
                right = gr + right
                att = ga + att
                i += step
            }
            pooled[out + d] = mean / candCount
            pooled[out + DIM + d] = max
            pooled[out + 2 * DIM + d] = left / leftCount
            pooled[out + 3 * DIM + d] = right / rightCount
            pooled[out + 4 * DIM + d] = att
        }
    }

    /** Last left-context token before the candidate: segment 1 followed by segment 2. */
    private fun leftEdge(base: Int, i: Int): Boolean =
        rows.segments[base + i] == 1 && i + 1 < seqLen && rows.segments[base + i + 1] == 2

    /** First right-context token after the candidate: segment 3 preceded by segment 2. */
    private fun rightEdge(base: Int, i: Int): Boolean =
        rows.segments[base + i] == 3 && i > 0 && rows.segments[base + i - 1] == 2

    /** The per-row heads (tiny: n rows) on the calling thread. */
    private fun heads(pooled: FloatArray): FloatArray {
        val n = this.n
        val acc = scratch[0]
        // ctx_proj -> GELU
        val ctxVec = dense(w.ctxProj, pooled, n, acc, gelu = true)
        val c0 = dense(w.ctxHead0, ctxVec, n, acc, gelu = true)
        val ctxScore = dense(w.ctxHead3, c0, n, acc, gelu = false)
        dbg("ctxVec", ctxVec, n * DIM)
        dbg("ctxScore", ctxScore, n)
        val feats = rows.features
        val qf = quantParams(feats, 0, n * ContextFeatures.FEATURE_DIM)
        val featVec = denseQuantized(w.featProj, feats, qf, n, acc, gelu = true)
        val skip = denseQuantized(w.featSkip, feats, qf, n, acc, gelu = false)
        val cat = FloatArray(n * (DIM + 64))
        for (r in 0 until n) {
            System.arraycopy(ctxVec, r * DIM, cat, r * (DIM + 64), DIM)
            System.arraycopy(featVec, r * 64, cat, r * (DIM + 64) + DIM, 64)
        }
        val h0 = dense(w.head0, cat, n, acc, gelu = true)
        val head = dense(w.head3, h0, n, acc, gelu = false)
        dbg("featVec", featVec, n * 64)
        dbg("head", head, n)
        dbg("skip", skip, n)
        val pb = w.priorBias
        val rt = w.regimeInvTemp
        val out = FloatArray(n)
        for (r in 0 until n) {
            val f = r * ContextFeatures.FEATURE_DIM
            val isSpace = feats[f + 3]
            val hasMarks = feats[f + 4]
            val ascii = feats[f + 5]
            val isMarks = feats[f + 6]
            val isDeda = feats[f + 7]
            val isKi = feats[f + 8]
            val isMi = feats[f + 9]
            val isTypo = feats[f + 18]
            val isProper = feats[f + 19]
            val marksAscii = isMarks * ascii
            val marksMarked = isMarks * (1f - ascii)
            val isName = maxOf((1f - ((((isMarks + isDeda) + isKi) + isMi) + isTypo)), 0f)
            val bias = (((((pb[0] * marksMarked) * hasMarks + (pb[1] * isDeda) * isSpace) + (pb[2] * isKi) * isSpace) +
                (pb[3] * isMi) * isSpace) + pb[4] * isTypo) + (pb[5] * isName) * isProper
            val scale = (((((rt[0] * marksAscii + rt[1] * marksMarked) + rt[2] * isDeda) + rt[3] * isKi) + rt[4] * isMi) +
                rt[5] * isTypo) + rt[6] * isName
            out[r] = (((ctxScore[r] + (head[r] + skip[r])) - bias) * scale) * w.invTemperature
        }
        return out
    }

    /** DynamicQuantizeLinear(a[n, K]) + MatMulInteger + scale + bias (+ GELU): out[n, N]. */
    private fun dense(lin: ContextWeights.Linear, a: FloatArray, n: Int, acc: Scratch, gelu: Boolean): FloatArray =
        denseQuantized(lin, a, quantParams(a, 0, n * lin.k), n, acc, gelu)

    private fun denseQuantized(lin: ContextWeights.Linear, a: FloatArray, qp: QuantParams, n: Int, acc: Scratch, gelu: Boolean): FloatArray {
        val qa = IntArray(n * lin.k)
        quantize(a, 0, n * lin.k, qp, qa)
        val out = FloatArray(n * lin.n)
        linear(lin, qa, 0, n, qp.scale, out, acc)
        if (gelu) gelu(out, 0, out.size)
        return out
    }

    override fun close() {
        pool?.shutdownNow()
    }

    companion object {
        /** (1 - present) * -1e4 for a present key is -0f; adding it leaves the score unchanged. */
        private const val MASK_ZERO = -0f
        private const val SQRT2 = 1.4142135381698608f
        private const val SQRT1_2 = 0.70710677f

        /**
         * GELU as onnxruntime evaluates it after graph optimisation (fused Gelu/BiasGelu kernel):
         * (x * 0.5) * (erf(x * (float) M_SQRT1_2) + 1) with MLAS's erf approximation ([MlasErf]).
         */
        fun gelu(v: Float): Float = (v * 0.5f) * (MlasErf.erf(v * SQRT1_2) + 1f)

        /** The exported graph's exact GELU: (x * (erf(x / √2) + 1)) * 0.5 (what ORT computes without fusion). */
        fun geluExact(v: Float): Float {
            val e = Erf.erf((v / SQRT2).toDouble()).toFloat()
            return (v * (e + 1f)) * 0.5f
        }

        private fun quantParams(min: Float, max: Float): QuantParams {
            val mn = minOf(min, 0f)
            val mx = maxOf(max, 0f)
            val scale = if (mx == mn) 1f else (mx - mn) / 255f
            val initialZp = 0f - mn / scale
            val zp = Math.rint(initialZp.coerceIn(0f, 255f).toDouble()).toInt()
            return QuantParams(scale, zp)
        }

        private fun quantParams(a: FloatArray, from: Int, to: Int): QuantParams {
            var mn = Float.POSITIVE_INFINITY
            var mx = Float.NEGATIVE_INFINITY
            for (i in from until to) {
                val v = a[i]
                if (v < mn) mn = v
                if (v > mx) mx = v
            }
            return quantParams(mn, mx)
        }

        /** Loads context.tfx (see tools/convert_context.py). */
        fun load(tfx: java.nio.ByteBuffer, threads: Int = 1): KotlinContextRunner = KotlinContextRunner(ContextWeights.parse(tfx), threads)
    }
}
