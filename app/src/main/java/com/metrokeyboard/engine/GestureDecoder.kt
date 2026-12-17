package com.metrokeyboard.engine

import com.metrokeyboard.keyboard.KeyboardGeometry
import com.metrokeyboard.keyboard.PlacedKey
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Shape writing ("Word Flow") decoder.
 *
 * The finger trace is compared with the ideal trace of every plausible word (the polyline
 * through its keys' centres):
 *  1. candidates must start near the first touch and end near the last one,
 *  2. the trace must pass every key of the word in order (a cheap, strong filter),
 *  3. survivors are scored by location distance + shape distance + key proximity, blended with
 *     the word's frequency.
 */
class GestureDecoder(val dict: WordDictionary, var geometry: KeyboardGeometry, var history: UserHistory? = null) {

    data class Scored(val word: String, val cost: Float, val score: Float)

    fun decode(xs: FloatArray, ys: FloatArray, count: Int, limit: Int = 8): List<Scored> =
        synchronized(dict) { decodeLocked(xs, ys, count, limit) }

    private fun decodeLocked(xs: FloatArray, ys: FloatArray, count: Int, limit: Int): List<Scored> {
        val g = geometry
        if (count < 2) return emptyList()
        val raw = ArrayList<FloatArray>(count)
        for (i in 0 until count) raw += floatArrayOf(xs[i], ys[i])
        val pathLen = length(raw)
        if (pathLen < g.unit * 0.5f) return emptyList()
        val trace = resample(raw, N)
        val ux = g.unit
        val uy = g.rowHeight

        val starts = nearKeys(trace.first()[0], trace.first()[1])
        val ends = nearKeys(trace.last()[0], trace.last()[1])
        val results = ArrayList<Scored>()
        val seen = HashSet<Int>()
        val tmplPts = ArrayList<FloatArray>(24)
        for ((sk, sd) in starts) for ((ek, ed) in ends) {
            val ids = dict.idsWithEnds(sk.def.output[0], ek.def.output[0])
            for (id in ids) {
                if (!seen.add(id)) continue
                val word = dict.wordAt(id)
                tmplPts.clear()
                var ok = true
                var last: PlacedKey? = null
                for (c in word) {
                    if (c == '\'' || c == '-') continue
                    val k = g.keyFor(c)
                    // only letter keys can be flowed (not the number row's digits)
                    if (k == null || !k.def.isLetter) { ok = false; break }
                    if (k !== last) tmplPts += floatArrayOf(k.centerX, k.centerY)
                    last = k
                }
                if (!ok || tmplPts.isEmpty()) continue
                // single-key words ("a", "I") can't be gestured
                if (tmplPts.size == 1) continue
                val tLen = length(tmplPts)
                val ratio = pathLen / max(tLen, ux * 0.5f)
                if (ratio < 0.45f || ratio > 3.2f) continue

                // every key must be visited, in order
                var idx = 0
                var proxSum = 0f
                var passOk = true
                for ((k, p) in tmplPts.withIndex()) {
                    var best = Float.MAX_VALUE
                    var bestIdx = -1
                    if (k == 0) {
                        // the first letter is anchored at the start of the trace
                        best = hypot((trace[0][0] - p[0]) / ux, (trace[0][1] - p[1]) / uy)
                        bestIdx = 0
                    } else if (k == tmplPts.lastIndex) {
                        // ... and the last one at its end
                        best = hypot((trace[N - 1][0] - p[0]) / ux, (trace[N - 1][1] - p[1]) / uy)
                        bestIdx = N - 1
                    } else {
                        // the earliest local minimum that is close enough keeps the most room for the rest
                        var i = idx
                        while (i < N) {
                            val d = hypot((trace[i][0] - p[0]) / ux, (trace[i][1] - p[1]) / uy)
                            if (d < best) { best = d; bestIdx = i }
                            if (best <= PASS && d > best + 0.2f) break
                            i++
                        }
                    }
                    if (best > (if (k == 0 || k == tmplPts.lastIndex) ANCHOR else PASS)) { passOk = false; break }
                    proxSum += best
                    idx = bestIdx
                }
                if (!passOk) continue

                val tmpl = resample(tmplPts, N)
                val loc = locationDistance(trace, tmpl, ux, uy)
                val shape = shapeDistance(trace, tmpl)
                val prox = proxSum / tmplPts.size
                val cost = 0.55f * loc + 1.6f * shape + 0.9f * prox + 0.25f * (sd + ed) + 0.5f * abs(ln(ratio))
                var freq = dict.scoreAt(id)
                // words the user writes often win over rarer dictionary neighbours after a few uses
                history?.let { h -> freq += min(0.3f, 0.08f * h.count(word)) }
                val score = freq * FREQ_WEIGHT - cost
                results += Scored(word, cost, score)
            }
        }
        // learned words outside the dictionary
        history?.learnedWords()?.forEach { w ->
            if (!dict.contains(w) && w.length > 1) scoreFree(w, trace, pathLen)?.let { results += it }
        }
        return results.sortedByDescending { it.score }.distinctBy { it.word }.take(limit)
    }

    private fun scoreFree(word: String, trace: List<FloatArray>, pathLen: Float): Scored? {
        val g = geometry
        val pts = ArrayList<FloatArray>()
        var last: PlacedKey? = null
        for (c in word) {
            val k = g.keyFor(c)?.takeIf { it.def.isLetter } ?: return null
            if (k !== last) pts += floatArrayOf(k.centerX, k.centerY)
            last = k
        }
        if (pts.size < 2) return null
        val d0 = hypot((trace.first()[0] - pts.first()[0]) / g.unit, (trace.first()[1] - pts.first()[1]) / g.rowHeight)
        val d1 = hypot((trace.last()[0] - pts.last()[0]) / g.unit, (trace.last()[1] - pts.last()[1]) / g.rowHeight)
        if (d0 > 1.2f || d1 > 1.2f) return null
        val tmpl = resample(pts, N)
        val cost = 0.55f * locationDistance(trace, tmpl, g.unit, g.rowHeight) + 1.6f * shapeDistance(trace, tmpl) + 0.25f * (d0 + d1)
        if (cost > 1.5f) return null
        return Scored(word, cost, 0.5f * FREQ_WEIGHT - cost)
    }

    /** letter keys around a point with their normalised distance */
    private fun nearKeys(x: Float, y: Float): List<Pair<PlacedKey, Float>> {
        val g = geometry
        val out = ArrayList<Pair<PlacedKey, Float>>()
        for (k in g.letterKeys) {
            val dx = max(0f, max(k.left - x, x - k.right)) / g.unit
            val dy = max(0f, max(k.top - y, y - k.bottom)) / g.rowHeight
            val d = hypot(dx, dy)
            if (d <= 0.45f) {
                val cd = hypot((k.centerX - x) / g.unit, (k.centerY - y) / g.rowHeight)
                out += k to cd
            }
        }
        if (out.isEmpty()) {
            g.letterKeys.minByOrNull { hypot(it.centerX - x, it.centerY - y) }?.let {
                out += it to hypot((it.centerX - x) / g.unit, (it.centerY - y) / g.rowHeight)
            }
        }
        return out
    }

    companion object {
        const val N = 48
        const val PASS = 0.85f
        const val ANCHOR = 1.1f
        const val FREQ_WEIGHT = 0.9f

        fun length(pts: List<FloatArray>): Float {
            var s = 0f
            for (i in 1 until pts.size) s += hypot(pts[i][0] - pts[i - 1][0], pts[i][1] - pts[i - 1][1])
            return s
        }

        /** Resample a polyline to [n] equidistant points. */
        fun resample(pts: List<FloatArray>, n: Int): List<FloatArray> {
            val total = length(pts)
            val out = ArrayList<FloatArray>(n)
            if (pts.size == 1 || total == 0f) {
                repeat(n) { out += floatArrayOf(pts[0][0], pts[0][1]) }
                return out
            }
            val step = total / (n - 1)
            out += floatArrayOf(pts[0][0], pts[0][1])
            var acc = 0f
            var px = pts[0][0]
            var py = pts[0][1]
            var i = 1
            while (i < pts.size && out.size < n) {
                val qx = pts[i][0]
                val qy = pts[i][1]
                val d = hypot(qx - px, qy - py)
                if (acc + d >= step && d > 0f) {
                    val t = (step - acc) / d
                    val nx = px + t * (qx - px)
                    val ny = py + t * (qy - py)
                    out += floatArrayOf(nx, ny)
                    px = nx; py = ny; acc = 0f
                } else {
                    acc += d
                    px = qx; py = qy
                    i++
                }
            }
            while (out.size < n) out += floatArrayOf(pts.last()[0], pts.last()[1])
            return out
        }

        fun locationDistance(a: List<FloatArray>, b: List<FloatArray>, ux: Float, uy: Float): Float {
            var s = 0f
            for (i in a.indices) s += hypot((a[i][0] - b[i][0]) / ux, (a[i][1] - b[i][1]) / uy)
            return s / a.size
        }

        /** Distance between the two traces after removing position and scale. */
        fun shapeDistance(a: List<FloatArray>, b: List<FloatArray>): Float {
            val na = normalise(a)
            val nb = normalise(b)
            var s = 0f
            for (i in na.indices) s += hypot(na[i][0] - nb[i][0], na[i][1] - nb[i][1])
            return s / na.size
        }

        private fun normalise(p: List<FloatArray>): List<FloatArray> {
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            var cx = 0f; var cy = 0f
            for (q in p) {
                minX = min(minX, q[0]); maxX = max(maxX, q[0]); minY = min(minY, q[1]); maxY = max(maxY, q[1])
                cx += q[0]; cy += q[1]
            }
            cx /= p.size; cy /= p.size
            val s = max(1f, max(maxX - minX, maxY - minY))
            return p.map { floatArrayOf((it[0] - cx) / s, (it[1] - cy) / s) }
        }
    }
}
