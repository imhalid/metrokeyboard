package com.metrokeyboard.engine.tinyfixen

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.max

/*
 * A small ONNX interpreter, enough to run paperweight's tinyfix wrong-word model (wrong-word.onnx: two
 * quantized GRUs written out as plain matrix multiplies) on the phone without a native runtime.
 *
 * Part of the English tinyfix port (engine/tinyfixen/). That engine, its model and its word lists are the work of
 * Caleb Fahlgren and paperweight (MIT, see assets/tinyfix-en/LICENSE); this file is only the keyboard's own
 * way of reading the model file. It knows the handful of operators that model uses and nothing else.
 */

/**
 * A tensor of the element types the model uses: floats in [f], int32 / int64 in [i], uint8 / int8 in [b]
 * (kept as bytes: the embedding tables are 1.3 MB each).
 */
class Tensor(
    val type: Int,
    val shape: IntArray,
    val f: FloatArray? = null,
    val i: IntArray? = null,
    val b: ByteArray? = null,
) {
    val rank get() = shape.size
    val size get() = shape.fold(1) { a, d -> a * d }

    fun reshaped(newShape: IntArray) = Tensor(type, newShape, f, i, b)

    companion object {
        const val FLOAT = 1
        const val UINT8 = 2
        const val INT8 = 3
        const val INT32 = 6
        const val INT64 = 7

        fun floats(shape: IntArray, data: FloatArray) = Tensor(FLOAT, shape, f = data)
        fun ints(shape: IntArray, data: IntArray, type: Int = INT64) = Tensor(type, shape, i = data)
        fun scalar(v: Float) = Tensor(FLOAT, IntArray(0), f = floatArrayOf(v))
    }
}

/** The protobuf wire format, read straight from a byte array. */
private class Proto(val buf: ByteArray, var pos: Int = 0, val end: Int = buf.size) {
    fun more() = pos < end

    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val b = buf[pos++].toInt()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b >= 0) return result
            shift += 7
        }
    }

    fun key(): Int = varint().toInt()

    /** a length-delimited field as its own reader */
    fun sub(): Proto {
        val len = varint().toInt()
        val p = Proto(buf, pos, pos + len)
        pos += len
        return p
    }

    fun skip(wire: Int) {
        when (wire) {
            0 -> varint()
            1 -> pos += 8
            2 -> { val n = varint().toInt(); pos += n }
            5 -> pos += 4
            else -> error("unsupported protobuf wire type $wire")
        }
    }

    fun fixed32(): Int {
        val v = (buf[pos].toInt() and 0xFF) or ((buf[pos + 1].toInt() and 0xFF) shl 8) or
            ((buf[pos + 2].toInt() and 0xFF) shl 16) or ((buf[pos + 3].toInt() and 0xFF) shl 24)
        pos += 4
        return v
    }

    fun string(): String {
        val s = sub()
        return String(buf, s.pos, s.end - s.pos, Charsets.UTF_8)
    }

    fun bytes(): ByteArray {
        val s = sub()
        return buf.copyOfRange(s.pos, s.end)
    }
}

private class Node(
    val op: String,
    val inputs: List<String>,
    val outputs: List<String>,
    val ints: Map<String, Long>,
    val tensors: Map<String, Tensor>,
)

class OnnxModel private constructor(
    private val nodes: List<Node>,
    private val initializers: Map<String, Tensor>,
    val outputNames: List<String>,
) {
    /** Runs the graph; returns the named outputs. */
    fun run(inputs: Map<String, Tensor>): Map<String, Tensor> {
        val env = HashMap<String, Tensor>(initializers)
        env.putAll(inputs)
        for (n in nodes) {
            val args = n.inputs.map { if (it.isEmpty()) null else env[it] ?: error("${n.op}: no value for $it") }
            val out = exec(n, args)
            for ((k, name) in n.outputs.withIndex()) if (name.isNotEmpty() && k < out.size) env[name] = out[k]
        }
        return outputNames.associateWith { env[it] ?: error("no output $it") }
    }

    private fun exec(n: Node, a: List<Tensor?>): List<Tensor> = when (n.op) {
        "Gather" -> listOf(gather(a[0]!!, a[1]!!, (n.ints["axis"] ?: 0L).toInt()))
        "DequantizeLinear" -> listOf(dequantize(a[0]!!, a[1]!!, a.getOrNull(2)))
        "DynamicQuantizeLinear" -> dynamicQuantize(a[0]!!)
        "MatMulInteger" -> listOf(matMulInteger(a[0]!!, a[1]!!, a.getOrNull(2), a.getOrNull(3)))
        "Cast" -> listOf(cast(a[0]!!, (n.ints["to"] ?: error("Cast without to")).toInt()))
        "Add" -> listOf(binary(a[0]!!, a[1]!!) { x, y -> x + y })
        "Sub" -> listOf(binary(a[0]!!, a[1]!!) { x, y -> x - y })
        "Mul" -> listOf(binary(a[0]!!, a[1]!!) { x, y -> x * y })
        "Sigmoid" -> listOf(unary(a[0]!!) { x -> (1.0 / (1.0 + exp(-x.toDouble()))).toFloat() })
        "Tanh" -> listOf(unary(a[0]!!) { x -> Math.tanh(x.toDouble()).toFloat() })
        "Concat" -> listOf(concat(a.map { it!! }, (n.ints["axis"] ?: error("Concat without axis")).toInt()))
        "ReduceSum" -> listOf(reduceSum(a[0]!!, a.getOrNull(1), (n.ints["keepdims"] ?: 1L) != 0L))
        "Squeeze" -> listOf(squeeze(a[0]!!, a.getOrNull(1)))
        "Unsqueeze" -> listOf(unsqueeze(a[0]!!, a[1]!!))
        "Tile" -> listOf(tile(a[0]!!, a[1]!!))
        "Expand" -> listOf(expand(a[0]!!, a[1]!!))
        "ConstantOfShape" -> listOf(constantOfShape(a[0]!!, n.tensors["value"]))
        else -> error("ONNX operator ${n.op} is not supported")
    }

    // ------------------------------------------------------------------ operators

    private fun prod(shape: IntArray, from: Int = 0, to: Int = shape.size): Int {
        var p = 1
        for (k in from until to) p *= shape[k]
        return p
    }

    private fun gather(data: Tensor, idx: Tensor, axis0: Int): Tensor {
        val axis = if (axis0 < 0) axis0 + data.rank else axis0
        val outer = prod(data.shape, 0, axis)
        val dim = data.shape[axis]
        val inner = prod(data.shape, axis + 1)
        val ids = idx.i ?: error("Gather: indices must be integers")
        val n = ids.size
        val shape = data.shape.copyOfRange(0, axis) + idx.shape + data.shape.copyOfRange(axis + 1, data.rank)
        val total = outer * n * inner
        fun src(o: Int, j: Int): Int {
            var ix = ids[j]
            if (ix < 0) ix += dim
            require(ix in 0 until dim) { "Gather: index ${ids[j]} outside 0..$dim" }
            return (o * dim + ix) * inner
        }
        return when {
            data.f != null -> {
                val out = FloatArray(total)
                for (o in 0 until outer) for (j in 0 until n) System.arraycopy(data.f, src(o, j), out, (o * n + j) * inner, inner)
                Tensor(data.type, shape, f = out)
            }
            data.b != null -> {
                val out = ByteArray(total)
                for (o in 0 until outer) for (j in 0 until n) System.arraycopy(data.b, src(o, j), out, (o * n + j) * inner, inner)
                Tensor(data.type, shape, b = out)
            }
            else -> {
                val out = IntArray(total)
                for (o in 0 until outer) for (j in 0 until n) System.arraycopy(data.i!!, src(o, j), out, (o * n + j) * inner, inner)
                Tensor(data.type, shape, i = out)
            }
        }
    }

    private fun byteAt(t: Tensor, k: Int): Int {
        val v = t.b!![k].toInt()
        return if (t.type == Tensor.UINT8) v and 0xFF else v
    }

    private fun dequantize(x: Tensor, scale: Tensor, zeroPoint: Tensor?): Tensor {
        require(scale.size == 1) { "DequantizeLinear: only one scale per tensor" }
        val s = scale.f!![0]
        val zp = if (zeroPoint != null) byteAt(zeroPoint, 0) else 0
        val out = FloatArray(x.size)
        for (k in out.indices) out[k] = (byteAt(x, k) - zp) * s
        return Tensor.floats(x.shape, out)
    }

    /** uint8, one scale and zero point for the whole tensor (all rows of the batch together), rounding half to even */
    private fun dynamicQuantize(x: Tensor): List<Tensor> {
        val v = x.f!!
        var lo = 0f
        var hi = 0f
        for (e in v) { if (e < lo) lo = e; if (e > hi) hi = e }
        val scale = (hi - lo) / 255f
        val zp = if (scale == 0f) 0 else Math.rint(((0f - lo) / scale).coerceIn(0f, 255f).toDouble()).toInt()
        val q = ByteArray(v.size)
        if (scale != 0f) {
            for (k in v.indices) {
                val r = Math.rint((v[k] / scale).toDouble()).toInt() + zp
                q[k] = r.coerceIn(0, 255).toByte()
            }
        } else {
            java.util.Arrays.fill(q, zp.toByte())
        }
        return listOf(
            Tensor(Tensor.UINT8, x.shape, b = q),
            Tensor.scalar(scale),
            Tensor(Tensor.UINT8, IntArray(0), b = byteArrayOf(zp.toByte())),
        )
    }

    /** [.., K] x [K, N] of uint8 / int8, exact int32 sums */
    private fun matMulInteger(a: Tensor, w: Tensor, aZero: Tensor?, wZero: Tensor?): Tensor {
        require(w.rank == 2) { "MatMulInteger: the second operand must be a matrix" }
        val k = w.shape[0]
        val n = w.shape[1]
        require(a.shape.last() == k) { "MatMulInteger: ${a.shape.contentToString()} x ${w.shape.contentToString()}" }
        val za = if (aZero != null) byteAt(aZero, 0) else 0
        val zw = if (wZero != null) byteAt(wZero, 0) else 0
        val rows = a.size / k
        val out = IntArray(rows * n)
        val wb = w.b!!
        val signedW = w.type == Tensor.INT8
        for (m in 0 until rows) {
            val base = m * n
            var sum = 0
            for (kk in 0 until k) {
                val av = byteAt(a, m * k + kk) - za
                if (av == 0) continue
                sum += av
                val wo = kk * n
                if (signedW) {
                    for (j in 0 until n) out[base + j] += av * wb[wo + j].toInt()
                } else {
                    for (j in 0 until n) out[base + j] += av * (wb[wo + j].toInt() and 0xFF)
                }
            }
            // (w - zw) summed over k is the plain product minus zw * sum(a - za)
            if (zw != 0) for (j in 0 until n) out[base + j] -= zw * sum
        }
        return Tensor(Tensor.INT32, a.shape.copyOfRange(0, a.rank - 1) + n, i = out)
    }

    private fun cast(x: Tensor, to: Int): Tensor {
        require(to == Tensor.FLOAT) { "Cast: only to float is supported" }
        if (x.f != null) return x
        val out = FloatArray(x.size)
        when {
            x.i != null -> for (k in out.indices) out[k] = x.i[k].toFloat()
            else -> for (k in out.indices) out[k] = byteAt(x, k).toFloat()
        }
        return Tensor.floats(x.shape, out)
    }

    private inline fun unary(x: Tensor, op: (Float) -> Float): Tensor {
        val v = x.f!!
        val out = FloatArray(v.size)
        for (k in v.indices) out[k] = op(v[k])
        return Tensor.floats(x.shape, out)
    }

    /** numpy-style broadcasting of two float tensors */
    private inline fun binary(a: Tensor, b: Tensor, op: (Float, Float) -> Float): Tensor {
        val x = a.f!!
        val y = b.f!!
        if (a.shape.contentEquals(b.shape)) {
            val out = FloatArray(x.size)
            for (k in out.indices) out[k] = op(x[k], y[k])
            return Tensor.floats(a.shape, out)
        }
        if (b.size == 1) {
            val s = y[0]
            val out = FloatArray(x.size)
            for (k in out.indices) out[k] = op(x[k], s)
            return Tensor.floats(a.shape, out)
        }
        if (a.size == 1) {
            val s = x[0]
            val out = FloatArray(y.size)
            for (k in out.indices) out[k] = op(s, y[k])
            return Tensor.floats(b.shape, out)
        }
        val shape = broadcastShape(a.shape, b.shape)
        val ia = broadcastIndex(a.shape, shape)
        val ib = broadcastIndex(b.shape, shape)
        val out = FloatArray(ia.size)
        for (k in out.indices) out[k] = op(x[ia[k]], y[ib[k]])
        return Tensor.floats(shape, out)
    }

    private fun broadcastShape(a: IntArray, b: IntArray): IntArray {
        val r = max(a.size, b.size)
        return IntArray(r) { d ->
            val x = a.getOrElse(a.size - r + d) { 1 }
            val y = b.getOrElse(b.size - r + d) { 1 }
            require(x == y || x == 1 || y == 1) { "cannot broadcast ${a.contentToString()} with ${b.contentToString()}" }
            max(x, y)
        }
    }

    /** for every element of [out], the flat index of the element of a tensor of [shape] it reads */
    private fun broadcastIndex(shape: IntArray, out: IntArray): IntArray {
        val r = out.size
        val strides = IntArray(r)
        var s = 1
        for (d in r - 1 downTo 0) {
            val dim = shape.getOrElse(shape.size - r + d) { 1 }
            strides[d] = if (dim == 1) 0 else s
            s *= dim
        }
        val total = out.fold(1) { p, d -> p * d }
        val idx = IntArray(total)
        val counter = IntArray(r)
        var cur = 0
        for (k in 0 until total) {
            idx[k] = cur
            var d = r - 1
            while (d >= 0) {
                counter[d]++
                cur += strides[d]
                if (counter[d] < out[d]) break
                cur -= strides[d] * out[d]
                counter[d] = 0
                d--
            }
        }
        return idx
    }

    private fun concat(ts: List<Tensor>, axis0: Int): Tensor {
        val first = ts[0]
        val axis = if (axis0 < 0) axis0 + first.rank else axis0
        val outer = prod(first.shape, 0, axis)
        val inner = prod(first.shape, axis + 1)
        val axisTotal = ts.sumOf { it.shape[axis] }
        val shape = first.shape.copyOf().also { it[axis] = axisTotal }
        val out = FloatArray(outer * axisTotal * inner)
        var offset = 0
        for (t in ts) {
            val len = t.shape[axis] * inner
            for (o in 0 until outer) System.arraycopy(t.f!!, o * len, out, (o * axisTotal * inner) + offset, len)
            offset += len
        }
        return Tensor.floats(shape, out)
    }

    private fun axesOf(t: Tensor?): List<Int> = t?.i?.toList().orEmpty()

    private fun reduceSum(x: Tensor, axesT: Tensor?, keep: Boolean): Tensor {
        val axes = axesOf(axesT).map { if (it < 0) it + x.rank else it }.ifEmpty { x.shape.indices.toList() }
        var cur = x
        for (axis in axes.sortedDescending()) {
            val outer = prod(cur.shape, 0, axis)
            val dim = cur.shape[axis]
            val inner = prod(cur.shape, axis + 1)
            val out = FloatArray(outer * inner)
            val v = cur.f!!
            for (o in 0 until outer) for (d in 0 until dim) for (j in 0 until inner) out[o * inner + j] += v[(o * dim + d) * inner + j]
            val shape = if (keep) cur.shape.copyOf().also { it[axis] = 1 } else cur.shape.filterIndexed { k, _ -> k != axis }.toIntArray()
            cur = Tensor.floats(shape, out)
        }
        return cur
    }

    private fun squeeze(x: Tensor, axesT: Tensor?): Tensor {
        val axes = axesOf(axesT).map { if (it < 0) it + x.rank else it }
        val shape = x.shape.filterIndexed { k, d -> if (axes.isEmpty()) d != 1 else k !in axes }.toIntArray()
        return x.reshaped(shape)
    }

    private fun unsqueeze(x: Tensor, axesT: Tensor): Tensor {
        val rank = x.rank + axesOf(axesT).size
        val axes = axesOf(axesT).map { if (it < 0) it + rank else it }.toSet()
        var src = 0
        val shape = IntArray(rank) { k -> if (k in axes) 1 else x.shape[src++] }
        return x.reshaped(shape)
    }

    private fun tile(x: Tensor, repeats: Tensor): Tensor {
        val r = repeats.i!!
        require(r.size == x.rank) { "Tile: repeats must name every axis" }
        val shape = IntArray(x.rank) { x.shape[it] * r[it] }
        val total = shape.fold(1) { p, d -> p * d }
        val v = x.f!!
        val out = FloatArray(total)
        val srcStrides = IntArray(x.rank)
        var s = 1
        for (d in x.rank - 1 downTo 0) { srcStrides[d] = s; s *= x.shape[d] }
        val counter = IntArray(x.rank)
        for (k in 0 until total) {
            var src = 0
            for (d in 0 until x.rank) src += (counter[d] % x.shape[d]) * srcStrides[d]
            out[k] = v[src]
            var d = x.rank - 1
            while (d >= 0) {
                counter[d]++
                if (counter[d] < shape[d]) break
                counter[d] = 0
                d--
            }
        }
        return Tensor.floats(shape, out)
    }

    private fun expand(x: Tensor, shapeT: Tensor): Tensor {
        val shape = broadcastShape(x.shape, shapeT.i!!)
        val idx = broadcastIndex(x.shape, shape)
        val v = x.f!!
        return Tensor.floats(shape, FloatArray(idx.size) { v[idx[it]] })
    }

    private fun constantOfShape(shapeT: Tensor, value: Tensor?): Tensor {
        val shape = shapeT.i!!.copyOf()
        val total = shape.fold(1) { p, d -> p * d }
        return when {
            value?.f != null -> Tensor.floats(shape, FloatArray(total) { value.f[0] })
            value?.i != null -> Tensor(value.type, shape, i = IntArray(total) { value.i[0] })
            else -> Tensor.floats(shape, FloatArray(total))
        }
    }

    companion object {
        fun parse(bytes: ByteArray): OnnxModel {
            val model = Proto(bytes)
            var graph: Proto? = null
            while (model.more()) {
                val key = model.key()
                if (key shr 3 == 7 && key and 7 == 2) graph = model.sub() else model.skip(key and 7)
            }
            requireNotNull(graph) { "no graph in the ONNX file" }
            val nodes = ArrayList<Node>()
            val init = HashMap<String, Tensor>()
            val outputs = ArrayList<String>()
            while (graph.more()) {
                val key = graph.key()
                val wire = key and 7
                when (key shr 3) {
                    1 -> nodes += readNode(graph.sub())
                    5 -> readTensor(graph.sub()).let { (name, t) -> init[name] = t }
                    12 -> outputs += readValueName(graph.sub())
                    else -> graph.skip(wire)
                }
            }
            // constants are folded into the initializers
            val ops = ArrayList<Node>()
            for (n in nodes) {
                if (n.op == "Constant") init[n.outputs[0]] = n.tensors["value"] ?: error("Constant without a tensor value")
                else ops += n
            }
            return OnnxModel(ops, init, outputs)
        }

        private fun readValueName(p: Proto): String {
            var name = ""
            while (p.more()) {
                val key = p.key()
                if (key shr 3 == 1 && key and 7 == 2) name = p.string() else p.skip(key and 7)
            }
            return name
        }

        private fun readNode(p: Proto): Node {
            val inputs = ArrayList<String>()
            val outputs = ArrayList<String>()
            val ints = HashMap<String, Long>()
            val tensors = HashMap<String, Tensor>()
            var op = ""
            while (p.more()) {
                val key = p.key()
                when (key shr 3) {
                    1 -> inputs += p.string()
                    2 -> outputs += p.string()
                    4 -> op = p.string()
                    5 -> {
                        val a = p.sub()
                        var name = ""
                        var i: Long? = null
                        var t: Tensor? = null
                        while (a.more()) {
                            val k = a.key()
                            when (k shr 3) {
                                1 -> name = a.string()
                                3 -> i = a.varint()
                                5 -> t = readTensor(a.sub()).second
                                else -> a.skip(k and 7)
                            }
                        }
                        if (i != null) ints[name] = i
                        if (t != null) tensors[name] = t
                    }
                    else -> p.skip(key and 7)
                }
            }
            return Node(op, inputs, outputs, ints, tensors)
        }

        /** TensorProto: dims, data_type, the typed arrays or raw_data, name */
        private fun readTensor(p: Proto): Pair<String, Tensor> {
            val dims = ArrayList<Int>()
            var type = 0
            var name = ""
            var raw: ByteArray? = null
            val floats = ArrayList<Float>()
            val longs = ArrayList<Long>()
            while (p.more()) {
                val key = p.key()
                val wire = key and 7
                when (key shr 3) {
                    1 -> if (wire == 2) { val s = p.sub(); while (s.more()) dims += s.varint().toInt() } else dims += p.varint().toInt()
                    2 -> type = p.varint().toInt()
                    4 -> if (wire == 2) { val s = p.sub(); while (s.more()) floats += Float.fromBits(s.fixed32()) } else floats += Float.fromBits(p.fixed32())
                    5, 7 -> if (wire == 2) { val s = p.sub(); while (s.more()) longs += s.varint() } else longs += p.varint()
                    8 -> name = p.string()
                    9 -> raw = p.bytes()
                    else -> p.skip(wire)
                }
            }
            val shape = dims.toIntArray()
            val count = shape.fold(1) { a, d -> a * d }
            val t = when (type) {
                Tensor.FLOAT -> {
                    val f = if (raw != null) {
                        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                        FloatArray(count).also { bb.get(it) }
                    } else floats.toFloatArray()
                    Tensor(type, shape, f = f)
                }
                Tensor.UINT8, Tensor.INT8 -> Tensor(type, shape, b = raw ?: ByteArray(count) { longs[it].toByte() })
                Tensor.INT32 -> {
                    val v = if (raw != null) {
                        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
                        IntArray(count).also { bb.get(it) }
                    } else IntArray(count) { longs[it].toInt() }
                    Tensor(type, shape, i = v)
                }
                Tensor.INT64 -> {
                    val v = if (raw != null) {
                        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asLongBuffer()
                        IntArray(count) { bb.get().toInt() }
                    } else IntArray(count) { longs[it].toInt() }
                    Tensor(type, shape, i = v)
                }
                else -> error("ONNX tensor type $type is not supported")
            }
            return name to t
        }
    }
}
