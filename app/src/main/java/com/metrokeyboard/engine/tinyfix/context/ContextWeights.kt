package com.metrokeyboard.engine.tinyfix.context

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The context model's weights, read from `context.tfx` (written by tools/convert_context.py from context.onnx; the
 * format is documented there). Immutable after loading: one instance can back several runners on different threads.
 */
class ContextWeights private constructor(private val tensors: Map<String, Tensor>) {
    /** A uint8 MatMulInteger weight B[K, N] (ONNX layout) with per-tensor scale and zero point, plus its bias. */
    class Linear(
        val k: Int,
        val n: Int,
        /**
         * (w - zero point) by input row: rows[k][n], the int32 MatMulInteger operand, centered once at load. One
         * IntArray per row so the accumulate loops index every array alike, which the JIT vectorizes.
         */
        val rows: Array<IntArray>,
        val scale: Float,
        val bias: FloatArray?,
    )

    internal class Tensor(val dtype: Int, val dims: IntArray, val data: ByteBuffer)

    val tokQ: ByteArray = bytes("tok.q", intArrayOf(VOCAB, EMB))
    val tokScale: FloatArray = floats("tok.scale", VOCAB)
    val seg: FloatArray = floats("seg", 4 * DIM)
    val pos: FloatArray = floats("pos", MAX_LEN * DIM)
    val tokProj = linear("tok_proj", EMB, DIM, hasBias = false)
    val ln1W = Array(BLOCKS) { floats("b$it.ln1.w", DIM) }
    val ln1B = Array(BLOCKS) { floats("b$it.ln1.b", DIM) }
    val ln2W = Array(BLOCKS) { floats("b$it.ln2.w", DIM) }
    val ln2B = Array(BLOCKS) { floats("b$it.ln2.b", DIM) }
    val qkv = Array(BLOCKS) { linear("b$it.qkv", DIM, 3 * DIM) }
    val proj = Array(BLOCKS) { linear("b$it.proj", DIM, DIM) }
    val fc1 = Array(BLOCKS) { linear("b$it.fc1", DIM, FFN) }
    val fc2 = Array(BLOCKS) { linear("b$it.fc2", FFN, DIM) }
    val normW = floats("norm.w", DIM)
    val normB = floats("norm.b", DIM)
    val attnScore = linear("attn_score", DIM, 1)
    val ctxProj = linear("ctx_proj", 5 * DIM, DIM)
    val ctxHead0 = linear("ctx_head0", DIM, 96)
    val ctxHead3 = linear("ctx_head3", 96, 1)
    val featProj = linear("feat_proj", ContextFeatures.FEATURE_DIM, 64)
    val featSkip = linear("feat_skip", ContextFeatures.FEATURE_DIM, 1)
    val head0 = linear("head0", DIM + 64, 96)
    val head3 = linear("head3", 96, 1)
    val priorBias = floats("calib.prior_bias", 6)
    val regimeInvTemp = floats("calib.regime_inv_temp", 7)
    val invTemperature = floats("calib.inv_temperature", 1)[0]
    val lnEps = floats("meta.ln_eps", 1)[0]
    val attnScale = floats("meta.attn_scale", 1)[0]
    val mask = floats("meta.mask", 1)[0]
    val poolMask = floats("meta.pool_mask", 1)[0]

    private fun tensor(name: String, dtype: Int, size: Int): Tensor {
        val t = tensors[name] ?: throw IllegalArgumentException("context.tfx: missing tensor $name")
        require(t.dtype == dtype) { "context.tfx: $name has dtype ${t.dtype}, expected $dtype" }
        val count = t.dims.fold(1) { a, b -> a * b }
        require(count == size) { "context.tfx: $name has ${t.dims.joinToString("x")} elements, expected $size" }
        return t
    }

    private fun floats(name: String, size: Int): FloatArray {
        val t = tensor(name, F32, size)
        val out = FloatArray(size)
        t.data.duplicate().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
        return out
    }

    private fun bytes(name: String, dims: IntArray): ByteArray {
        val size = dims.fold(1) { a, b -> a * b }
        val t = tensor(name, I8, size)
        require(t.dims.contentEquals(dims)) { "context.tfx: $name is ${t.dims.joinToString("x")}" }
        val out = ByteArray(size)
        t.data.duplicate().get(out)
        return out
    }

    private fun linear(name: String, k: Int, n: Int, hasBias: Boolean = true): Linear {
        val t = tensor("$name.w", U8, k * n)
        require(t.dims.contentEquals(intArrayOf(k, n))) { "context.tfx: $name.w is ${t.dims.joinToString("x")}, expected ${k}x$n" }
        val zp = tensor("$name.wz", U8, 1).data.get(0).toInt() and 0xFF
        val raw = ByteArray(k * n)
        t.data.duplicate().get(raw)
        val rows = Array(k) { r -> IntArray(n) { ((raw[r * n + it].toInt() and 0xFF) - zp) } }
        return Linear(k, n, rows, floats("$name.ws", 1)[0], if (hasBias) floats("$name.b", n) else null)
    }

    companion object {
        const val VOCAB = 8192
        const val EMB = 96
        const val DIM = 192
        const val HEADS = 6
        const val HEAD_DIM = 32
        const val FFN = 512
        const val BLOCKS = 5
        const val MAX_LEN = 64
        private const val F32 = 1
        private const val U8 = 2
        private const val I8 = 3

        /** Parses a context.tfx image (heap or memory-mapped). */
        fun parse(buffer: ByteBuffer): ContextWeights {
            val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            b.position(0)
            val magic = ByteArray(4).also { b.get(it) }
            require(String(magic, Charsets.US_ASCII) == "TFXC") { "context.tfx: bad magic" }
            val version = b.int
            require(version == 1) { "context.tfx: unsupported version $version" }
            val count = b.int
            val dataOffset = b.int
            val tensors = LinkedHashMap<String, Tensor>()
            repeat(count) {
                val nameLen = b.get().toInt() and 0xFF
                val name = String(ByteArray(nameLen).also { b.get(it) }, Charsets.US_ASCII)
                val dtype = b.get().toInt() and 0xFF
                val ndim = b.get().toInt() and 0xFF
                val dims = IntArray(ndim) { b.int }
                val offset = b.int
                val length = b.int
                val data = buffer.duplicate()
                data.position(dataOffset + offset)
                data.limit(dataOffset + offset + length)
                tensors[name] = Tensor(dtype, dims, data.slice())
            }
            return ContextWeights(tensors)
        }
    }
}
