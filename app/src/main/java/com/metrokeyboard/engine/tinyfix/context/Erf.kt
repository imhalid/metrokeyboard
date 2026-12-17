package com.metrokeyboard.engine.tinyfix.context

/**
 * erf(x) in double precision: a port of fdlibm's s_erf.c (Sun Microsystems, freely distributable; the same
 * algorithm as glibc/musl), accurate to < 1 ulp. The context model's exact GELU is `x * (erf(x / √2) + 1) / 2`.
 */
internal object Erf {
    private const val ERX = 8.45062911510467529297e-01
    private const val EFX8 = 1.02703333676410069053e+00
    private const val PP0 = 1.28379167095512558561e-01
    private const val PP1 = -3.25042107247001499370e-01
    private const val PP2 = -2.84817495755985104766e-02
    private const val PP3 = -5.77027029648944159157e-03
    private const val PP4 = -2.37630166566501626084e-05
    private const val QQ1 = 3.97917223959155352819e-01
    private const val QQ2 = 6.50222499887672944485e-02
    private const val QQ3 = 5.08130628187576562776e-03
    private const val QQ4 = 1.32494738004321644526e-04
    private const val QQ5 = -3.96022827877536812320e-06
    private const val PA0 = -2.36211856075265944077e-03
    private const val PA1 = 4.14856118683748331666e-01
    private const val PA2 = -3.72207876035701323847e-01
    private const val PA3 = 3.18346619901161753674e-01
    private const val PA4 = -1.10894694282396677476e-01
    private const val PA5 = 3.54783043256182359371e-02
    private const val PA6 = -2.16637559486879084300e-03
    private const val QA1 = 1.06420880400844228286e-01
    private const val QA2 = 5.40397917702171048937e-01
    private const val QA3 = 7.18286544141962662868e-02
    private const val QA4 = 1.26171219808761642112e-01
    private const val QA5 = 1.36370839120290507362e-02
    private const val QA6 = 1.19844998467991074170e-02
    private const val RA0 = -9.86494403484714822705e-03
    private const val RA1 = -6.93858572707181764372e-01
    private const val RA2 = -1.05586262253232909814e+01
    private const val RA3 = -6.23753324503260060396e+01
    private const val RA4 = -1.62396669462573470355e+02
    private const val RA5 = -1.84605092906711035994e+02
    private const val RA6 = -8.12874355063065934246e+01
    private const val RA7 = -9.81432934416914548592e+00
    private const val SA1 = 1.96512716674392571292e+01
    private const val SA2 = 1.37657754143519042600e+02
    private const val SA3 = 4.34565877475229228821e+02
    private const val SA4 = 6.45387271733267880336e+02
    private const val SA5 = 4.29008140027567833386e+02
    private const val SA6 = 1.08635005541779435134e+02
    private const val SA7 = 6.57024977031928170135e+00
    private const val SA8 = -6.04244152148580987438e-02
    private const val RB0 = -9.86494292470009928597e-03
    private const val RB1 = -7.99283237680523006574e-01
    private const val RB2 = -1.77579549177547519889e+01
    private const val RB3 = -1.60636384855821916062e+02
    private const val RB4 = -6.37566443368389627722e+02
    private const val RB5 = -1.02509513161107724954e+03
    private const val RB6 = -4.83519191608651397019e+02
    private const val SB1 = 3.03380607434824582924e+01
    private const val SB2 = 3.25792512996573918826e+02
    private const val SB3 = 1.53672958608443695994e+03
    private const val SB4 = 3.19985821950859553908e+03
    private const val SB5 = 2.55305040643316442583e+03
    private const val SB6 = 4.74528541206955367215e+02
    private const val SB7 = -2.24409524465858183362e+01

    fun erf(x: Double): Double {
        if (x.isNaN()) return x
        val hx = (java.lang.Double.doubleToRawLongBits(x) ushr 32).toInt()
        val ix = hx and 0x7fffffff
        val negative = hx < 0
        if (ix >= 0x7ff00000) return if (negative) -1.0 else 1.0 // ±inf
        if (ix < 0x3feb0000) { // |x| < 0.84375
            if (ix < 0x3e300000) { // |x| < 2**-28
                return if (ix < 0x00800000) 0.125 * (8.0 * x + EFX8 * x) else x + 0.128379167095512586316e+00 * x
            }
            val z = x * x
            val r = PP0 + z * (PP1 + z * (PP2 + z * (PP3 + z * PP4)))
            val s = 1.0 + z * (QQ1 + z * (QQ2 + z * (QQ3 + z * (QQ4 + z * QQ5))))
            val y = r / s
            return x + x * y
        }
        if (ix < 0x3ff40000) { // 0.84375 <= |x| < 1.25
            val s = Math.abs(x) - 1.0
            val p = PA0 + s * (PA1 + s * (PA2 + s * (PA3 + s * (PA4 + s * (PA5 + s * PA6)))))
            val q = 1.0 + s * (QA1 + s * (QA2 + s * (QA3 + s * (QA4 + s * (QA5 + s * QA6)))))
            return if (!negative) ERX + p / q else -ERX - p / q
        }
        if (ix >= 0x40180000) { // |x| >= 6
            return if (!negative) 1.0 - 1e-300 else 1e-300 - 1.0
        }
        val ax = Math.abs(x)
        val s = 1.0 / (ax * ax)
        val r: Double
        val ss: Double
        if (ix < 0x4006DB6E) { // |x| < 1/0.35
            r = RA0 + s * (RA1 + s * (RA2 + s * (RA3 + s * (RA4 + s * (RA5 + s * (RA6 + s * RA7))))))
            ss = 1.0 + s * (SA1 + s * (SA2 + s * (SA3 + s * (SA4 + s * (SA5 + s * (SA6 + s * (SA7 + s * SA8)))))))
        } else { // |x| >= 1/0.35
            r = RB0 + s * (RB1 + s * (RB2 + s * (RB3 + s * (RB4 + s * (RB5 + s * RB6)))))
            ss = 1.0 + s * (SB1 + s * (SB2 + s * (SB3 + s * (SB4 + s * (SB5 + s * (SB6 + s * SB7))))))
        }
        // z = ax with the low 32 bits cleared.
        val z = java.lang.Double.longBitsToDouble(java.lang.Double.doubleToRawLongBits(ax) and -0x100000000L)
        val e = StrictMath.exp(-z * z - 0.5625) * StrictMath.exp((z - ax) * (z + ax) + r / ss)
        val result = 1.0 - e / ax
        return if (!negative) result else -result
    }
}

/**
 * onnxruntime's MLAS float erf (onnxruntime/core/mlas/lib/erf.cpp constants, MlasErfKernelFma3 operation order:
 * every polynomial step is a fused multiply-add), which the fused Gelu/BiasGelu kernels use. The context model was
 * exported with exact-erf GELU, but ORT's graph optimizer replaces it by these kernels, and tiny erf differences
 * flip DynamicQuantizeLinear buckets, so the runner reproduces this approximation rather than the true erf.
 */
internal object MlasErf {
    private const val UPPER_ABS_RANGE = 3.925f
    private const val SPLIT_BOUNDARY = 0.921875f
    private const val SMALL_P0 = -5.99104969e-4f
    private const val SMALL_P1 = 4.99339588e-3f
    private const val SMALL_P2 = -2.67667342e-2f
    private const val SMALL_P3 = 1.12818025e-1f
    private const val SMALL_P4 = -3.76124859e-1f
    private const val SMALL_P5_MINUS_ONE = 1.28379151e-1f
    private const val BIG_P0 = 1.72948930e-5f
    private const val BIG_P1 = -3.83208680e-4f
    private const val BIG_P2 = 3.88393435e-3f
    private const val BIG_P3 = -2.42545605e-2f
    private const val BIG_P4 = 1.06777847e-1f
    private const val BIG_P5 = 6.34846687e-1f
    private const val BIG_P6_MINUS_ONE = 1.28717512e-1f
    private const val EXP_LOWER_RANGE = -88.3762626647949f
    private const val EXP_LOG2_RECIPROCAL = 1.44269504088896341f
    private const val EXP_LOG2_HI = -6.93145752e-1f
    private const val EXP_LOG2_LO = -1.42860677e-6f
    private const val EXP_P0 = 1.38319808e-3f
    private const val EXP_P1 = 8.37550033e-3f
    private const val EXP_P2 = 4.16689515e-2f
    private const val EXP_P3 = 1.66664466e-1f
    private const val EXP_P4 = 4.99999851e-1f
    private const val EXP_P5 = 1.00000000e+0f
    private const val EXP_P6 = 1.00000000e+0f
    private const val EXP_C = 1.25829120e+7f

    /**
     * Single-rounding a * b + c. The float product is exact in double, so only the final double -> float step can
     * differ from a true fused multiply-add (double rounding, ~2^-29 of halfway cases); Math.fma(Float) needs API 33.
     */
    private fun fma(a: Float, b: Float, c: Float): Float = (a.toDouble() * b + c).toFloat()

    fun erf(x: Float): Float {
        val bits = java.lang.Float.floatToRawIntBits(x)
        val sign = bits and Int.MIN_VALUE
        var a = java.lang.Float.intBitsToFloat(bits and Int.MAX_VALUE)
        a = if (a < UPPER_ABS_RANGE) a else UPPER_ABS_RANGE // vminps(a, upper): NaN -> upper
        val s = a * a
        val big = a > SPLIT_BOUNDARY
        val y: Float
        if (!big) {
            var r = fma(SMALL_P0, s, SMALL_P1)
            r = fma(r, s, SMALL_P2)
            r = fma(r, s, SMALL_P3)
            r = fma(r, s, SMALL_P4)
            r = fma(r, s, SMALL_P5_MINUS_ONE)
            y = fma(r, a, a)
        } else {
            var r = fma(BIG_P0, a, BIG_P1)
            r = fma(r, a, BIG_P2)
            r = fma(r, a, BIG_P3)
            r = fma(r, a, BIG_P4)
            r = fma(r, a, BIG_P5)
            r = fma(r, a, BIG_P6_MINUS_ONE)
            r = fma(r, a, a)
            var e = -r
            if (!(e > EXP_LOWER_RANGE)) e = EXP_LOWER_RANGE
            var rr = fma(EXP_LOG2_RECIPROCAL, e, EXP_C)
            rr -= EXP_C
            var f = fma(rr, EXP_LOG2_HI, e)
            f = fma(rr, EXP_LOG2_LO, f)
            var p = fma(EXP_P0, f, EXP_P1)
            p = fma(p, f, EXP_P2)
            p = fma(p, f, EXP_P3)
            p = fma(p, f, EXP_P4)
            p = fma(p, f, EXP_P5)
            p = fma(p, f, EXP_P6)
            val pow2 = java.lang.Float.intBitsToFloat((rr.toInt() + 127) shl 23)
            y = 1f - p * pow2
        }
        return java.lang.Float.intBitsToFloat(java.lang.Float.floatToRawIntBits(y) or sign)
    }
}

/**
 * onnxruntime's MLAS Softmax (MlasComputeSoftmax with the FMA3 MlasComputeSumExpF32KernelFma3 and AVX output
 * kernel): exp by MLAS's polynomial with fused multiply-adds, 8 accumulator lanes (element i goes to lane i % 8)
 * reduced as ((l0+l1)+(l2+l3)) + ((l4+l5)+(l6+l7)), then every exp times 1/sum.
 */
internal object MlasSoftmax {
    private const val LOWER_RANGE_SUM_EXP = -88.3762626647949f
    private const val ROUNDING_BIAS = 12582912f
    private const val LOG2_RECIPROCAL = 1.44269504088896341f
    private const val LOG2_HIGH = -6.93145752e-1f
    private const val LOG2_LOW = -1.42860677e-6f
    private val POLY_0 = java.lang.Float.intBitsToFloat(0x3ab4a000) // 0x1.694000p-10
    private val POLY_1 = java.lang.Float.intBitsToFloat(0x3c092f6e) // 0x1.125edcp-7
    private val POLY_2 = java.lang.Float.intBitsToFloat(0x3d2aadad) // 0x1.555b5ap-5
    private val POLY_3 = java.lang.Float.intBitsToFloat(0x3e2aaa28) // 0x1.555450p-3
    private val POLY_4 = java.lang.Float.intBitsToFloat(0x3efffffb) // 0x1.fffff6p-2
    private const val POLY_56 = 1f
    private const val MAXIMUM_EXPONENT = 0x3F800000

    private fun fma(a: Float, b: Float, c: Float): Float = (a.toDouble() * b + c).toFloat()

    /** exp(x + negMax) as MlasComputeSumExpVector computes it. */
    fun exp(x: Float, negMax: Float): Float {
        var v = x + negMax
        if (!(LOWER_RANGE_SUM_EXP < v)) v = if (v.isNaN()) v else LOWER_RANGE_SUM_EXP // vmaxps(lower, v)
        val biased = fma(v, LOG2_RECIPROCAL, ROUNDING_BIAS)
        val m = biased - ROUNDING_BIAS
        v = fma(m, LOG2_HIGH, v)
        v = fma(m, LOG2_LOW, v)
        val normal = (java.lang.Float.floatToRawIntBits(biased) shl 23) + MAXIMUM_EXPONENT
        var p = fma(POLY_0, v, POLY_1)
        p = fma(p, v, POLY_2)
        p = fma(p, v, POLY_3)
        p = fma(p, v, POLY_4)
        p = fma(p, v, POLY_56)
        p = fma(p, v, POLY_56)
        return p * java.lang.Float.intBitsToFloat(normal)
    }

    /** In-place softmax of a[off, off + n) using [lanes] (8 floats) as scratch. */
    fun softmax(a: FloatArray, off: Int, n: Int, lanes: FloatArray) {
        var max = a[off]
        for (i in 1 until n) if (a[off + i] > max) max = a[off + i]
        val negMax = -max
        java.util.Arrays.fill(lanes, 0, 8, 0f)
        for (i in 0 until n) {
            val e = exp(a[off + i], negMax)
            a[off + i] = e
            lanes[i and 7] += e
        }
        val sum = ((lanes[4] + lanes[5]) + (lanes[6] + lanes[7])) + ((lanes[0] + lanes[1]) + (lanes[2] + lanes[3]))
        val scale = 1f / sum
        for (i in 0 until n) a[off + i] = scale * a[off + i]
    }
}
