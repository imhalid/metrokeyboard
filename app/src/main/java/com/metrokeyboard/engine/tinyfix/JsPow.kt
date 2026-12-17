package com.metrokeyboard.engine.tinyfix

/**
 * V8's `Math.pow` (src/base/ieee754.cc `pow`, the C fdlibm e_pow.c algorithm), bit for bit. Java's StrictMath.pow
 * (a rewritten fdlibm port) differs from it in the last bit for a few percent of inputs, which shows in ranked scores.
 */
internal object JsPow {
    private val BP = doubleArrayOf(1.0, 1.5)
    private val DP_H = doubleArrayOf(0.0, 5.84962487220764160156e-01)
    private val DP_L = doubleArrayOf(0.0, 1.35003920212974897128e-08)
    private const val TWO53 = 9007199254740992.0
    private const val HUGE = 1.0e300
    private const val TINY = 1.0e-300
    private const val L1 = 5.99999999999994648725e-01
    private const val L2 = 4.28571428578550184252e-01
    private const val L3 = 3.33333329818377432918e-01
    private const val L4 = 2.72728123808534006489e-01
    private const val L5 = 2.30660745775561754067e-01
    private const val L6 = 2.06975017800338417784e-01
    private const val P1 = 1.66666666666666019037e-01
    private const val P2 = -2.77777777770155933842e-03
    private const val P3 = 6.61375632143793436117e-05
    private const val P4 = -1.65339022054652515390e-06
    private const val P5 = 4.13813679705723846039e-08
    private const val LG2 = 6.93147180559945286227e-01
    private const val LG2_H = 6.93147182464599609375e-01
    private const val LG2_L = -1.90465429995776804525e-09
    private const val OVT = 8.0085662595372944372e-0017
    private const val CP = 9.61796693925975554329e-01
    private const val CP_H = 9.61796700954437255859e-01
    private const val CP_L = -7.02846165095275826516e-09
    private const val IVLN2 = 1.44269504088896338700e+00
    private const val IVLN2_H = 1.44269502162933349609e+00
    private const val IVLN2_L = 1.92596299112661746887e-08

    private fun hi(d: Double): Int = (java.lang.Double.doubleToRawLongBits(d) ushr 32).toInt()
    private fun lo(d: Double): Int = java.lang.Double.doubleToRawLongBits(d).toInt()
    private fun withLow(d: Double, v: Int): Double =
        java.lang.Double.longBitsToDouble((java.lang.Double.doubleToRawLongBits(d) and -0x100000000L) or (v.toLong() and 0xFFFFFFFFL))
    private fun withHigh(d: Double, v: Int): Double =
        java.lang.Double.longBitsToDouble((java.lang.Double.doubleToRawLongBits(d) and 0xFFFFFFFFL) or (v.toLong() shl 32))

    fun pow(x: Double, y: Double): Double {
        val hx = hi(x)
        val lx = lo(x)
        val hy = hi(y)
        val ly = lo(y)
        var ix = hx and 0x7fffffff
        val iy = hy and 0x7fffffff

        if ((iy or ly) == 0) return 1.0
        if (ix > 0x7ff00000 || (ix == 0x7ff00000 && lx != 0) || iy > 0x7ff00000 || (iy == 0x7ff00000 && ly != 0)) return x + y

        var yisint = 0
        if (hx < 0) {
            if (iy >= 0x43400000) {
                yisint = 2
            } else if (iy >= 0x3ff00000) {
                val k = (iy shr 20) - 0x3ff
                if (k > 20) {
                    val j = ly ushr (52 - k)
                    if ((j shl (52 - k)) == ly) yisint = 2 - (j and 1)
                } else if (ly == 0) {
                    val j = iy shr (20 - k)
                    if ((j shl (20 - k)) == iy) yisint = 2 - (j and 1)
                }
            }
        }

        if (ly == 0) {
            if (iy == 0x7ff00000) {
                return if (((ix - 0x3ff00000) or lx) == 0) y - y
                else if (ix >= 0x3ff00000) (if (hy >= 0) y else 0.0)
                else (if (hy < 0) -y else 0.0)
            }
            if (iy == 0x3ff00000) return if (hy < 0) 1.0 / x else x
            if (hy == 0x40000000) return x * x
            if (hy == 0x3fe00000 && hx >= 0) return Math.sqrt(x)
        }

        var ax = Math.abs(x)
        if (lx == 0 && (ix == 0x7ff00000 || ix == 0 || ix == 0x3ff00000)) {
            var z = ax
            if (hy < 0) z = 1.0 / z
            if (hx < 0) {
                if (((ix - 0x3ff00000) or yisint) == 0) z = Double.NaN
                else if (yisint == 1) z = -z
            }
            return z
        }

        var n = (hx shr 31) + 1
        if ((n or yisint) == 0) return Double.NaN
        var s = 1.0
        if ((n or (yisint - 1)) == 0) s = -1.0

        val t1: Double
        val t2: Double
        if (iy > 0x41e00000) {
            if (iy > 0x43f00000) {
                if (ix <= 0x3fefffff) return if (hy < 0) HUGE * HUGE else TINY * TINY
                if (ix >= 0x3ff00000) return if (hy > 0) HUGE * HUGE else TINY * TINY
            }
            if (ix < 0x3fefffff) return if (hy < 0) s * HUGE * HUGE else s * TINY * TINY
            if (ix > 0x3ff00000) return if (hy > 0) s * HUGE * HUGE else s * TINY * TINY
            val t = ax - 1.0
            val w = (t * t) * (0.5 - t * (0.3333333333333333333333 - t * 0.25))
            val u = IVLN2_H * t
            val v = t * IVLN2_L - w * IVLN2
            t1 = withLow(u + v, 0)
            t2 = v - (t1 - u)
        } else {
            n = 0
            if (ix < 0x00100000) {
                ax *= TWO53
                n -= 53
                ix = hi(ax)
            }
            n += (ix shr 20) - 0x3ff
            val j = ix and 0x000fffff
            ix = j or 0x3ff00000
            val k: Int
            if (j <= 0x3988E) {
                k = 0
            } else if (j < 0xBB67A) {
                k = 1
            } else {
                k = 0
                n += 1
                ix -= 0x00100000
            }
            ax = withHigh(ax, ix)

            var u = ax - BP[k]
            var v = 1.0 / (ax + BP[k])
            val ss = u * v
            val sH = withLow(ss, 0)
            var tH = withHigh(0.0, ((ix shr 1) or 0x20000000) + 0x00080000 + (k shl 18))
            var tL = ax - (tH - BP[k])
            val sL = v * ((u - sH * tH) - sH * tL)
            var s2 = ss * ss
            var r = s2 * s2 * (L1 + s2 * (L2 + s2 * (L3 + s2 * (L4 + s2 * (L5 + s2 * L6)))))
            r += sL * (sH + ss)
            s2 = sH * sH
            tH = withLow(3.0 + s2 + r, 0)
            tL = r - ((tH - 3.0) - s2)
            u = sH * tH
            v = sL * tH + tL * ss
            val pH = withLow(u + v, 0)
            val pL = v - (pH - u)
            val zH = CP_H * pH
            val zL = CP_L * pH + pL * CP + DP_L[k]
            val t = n.toDouble()
            t1 = withLow(((zH + zL) + DP_H[k]) + t, 0)
            t2 = zL - (((t1 - t) - DP_H[k]) - zH)
        }

        val y1 = withLow(y, 0)
        val pL = (y - y1) * t1 + y * t2
        var pH = y1 * t1
        var z = pL + pH
        var j = hi(z)
        val i0 = lo(z)
        if (j >= 0x40900000) {
            if (((j - 0x40900000) or i0) != 0) return s * HUGE * HUGE
            if (pL + OVT > z - pH) return s * HUGE * HUGE
        } else if ((j and 0x7fffffff) >= 0x4090cc00) {
            if (((j - 0xc090cc00.toInt()) or i0) != 0) return s * TINY * TINY
            if (pL <= z - pH) return s * TINY * TINY
        }
        val i = j and 0x7fffffff
        var k = (i shr 20) - 0x3ff
        n = 0
        if (i > 0x3fe00000) {
            n = j + (0x00100000 shr (k + 1))
            k = ((n and 0x7fffffff) shr 20) - 0x3ff
            val t = withHigh(0.0, n and (0x000fffff shr k).inv())
            n = ((n and 0x000fffff) or 0x00100000) shr (20 - k)
            if (j < 0) n = -n
            pH -= t
        }
        var t = withLow(pL + pH, 0)
        val u = t * LG2_H
        val v = (pL - (t - pH)) * LG2 + t * LG2_L
        z = u + v
        val w = v - (z - u)
        t = z * z
        val tt1 = z - t * (P1 + t * (P2 + t * (P3 + t * (P4 + t * P5))))
        val r = (z * tt1) / ((tt1 - 2.0) - (w + z * w))
        z = 1.0 - (r - z)
        j = hi(z)
        j += n shl 20
        z = if ((j shr 20) <= 0) Math.scalb(z, n) else withHigh(z, hi(z) + (n shl 20))
        return s * z
    }
}
