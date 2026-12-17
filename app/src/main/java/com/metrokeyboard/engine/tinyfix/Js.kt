package com.metrokeyboard.engine.tinyfix

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * JavaScript semantics the tinyfix-tr port has to reproduce exactly (the TypeScript engine is the reference):
 * `String.prototype.trim` / regex `\s` whitespace, `Number()`, `parseInt`, `Math.round`, `TextDecoder`.
 * Math: use [StrictMath] (fdlibm, like V8's ieee754 exp/log), [JsPow] for Math.pow and [round], never Kotlin's half-even round().
 */
internal object Js {
    /** ECMAScript WhiteSpace + LineTerminator: what `trim()` strips and what regex `\s` matches. */
    fun isWhitespace(c: Char): Boolean = when (c) {
        '\t', '\n', '\u000B', '\u000C', '\r', ' ', ' ', ' ', ' ', ' ', ' ', ' ',
        '　', '﻿' -> true
        else -> c in ' '..' '
    }

    fun trim(s: String): String {
        var start = 0
        var end = s.length
        while (start < end && isWhitespace(s[start])) start++
        while (end > start && isWhitespace(s[end - 1])) end--
        return if (start == 0 && end == s.length) s else s.substring(start, end)
    }

    /** `Number(s)` for decimal strings: "" and whitespace give 0, junk gives NaN. */
    fun number(s: String?): Double {
        if (s == null) return Double.NaN
        val t = trim(s)
        if (t.isEmpty()) return 0.0
        return when (t) {
            "Infinity", "+Infinity" -> Double.POSITIVE_INFINITY
            "-Infinity" -> Double.NEGATIVE_INFINITY
            else -> {
                // Kotlin accepts "1f", "1d", "NaN", hex floats etc.; JS Number() does not.
                if (t.any { !(it in '0'..'9' || it == '.' || it == 'e' || it == 'E' || it == '+' || it == '-') }) {
                    if (t.startsWith("0x") || t.startsWith("0X")) t.substring(2).toLongOrNull(16)?.toDouble() ?: Double.NaN
                    else Double.NaN
                } else t.toDoubleOrNull() ?: Double.NaN
            }
        }
    }

    /** `Number.parseInt(s, 10)`; NaN when no leading digits. */
    fun parseInt(s: String): Double {
        var i = 0
        while (i < s.length && isWhitespace(s[i])) i++
        var neg = false
        if (i < s.length && (s[i] == '+' || s[i] == '-')) {
            neg = s[i] == '-'
            i++
        }
        val begin = i
        var value = 0.0
        while (i < s.length && s[i] in '0'..'9') {
            value = value * 10 + (s[i] - '0')
            i++
        }
        if (i == begin) return Double.NaN
        return if (neg) -value else value
    }

    /** `Math.round`: nearest, ties towards +Infinity. */
    fun round(x: Double): Double {
        if (x.isNaN() || x.isInfinite()) return x
        val f = Math.floor(x)
        val r = if (x - f >= 0.5) f + 1.0 else f
        return if (r == 0.0 && (x < 0 || (x == 0.0 && 1.0 / x < 0))) -0.0 else r
    }

    /** ToUint32 of an integral double (Uint32Array store). */
    fun toUint32(x: Double): Long {
        if (x.isNaN() || x.isInfinite()) return 0
        val m = (x % 4294967296.0).let { if (it < 0) it + 4294967296.0 else it }
        return m.toLong() and 0xFFFFFFFFL
    }

    /** `new TextDecoder("utf-8").decode(bytes)`: drops a leading BOM, replaces malformed input with U+FFFD. */
    fun decodeUtf8(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): String {
        var off = offset
        var len = length
        if (len >= 3 && bytes[off] == 0xEF.toByte() && bytes[off + 1] == 0xBB.toByte() && bytes[off + 2] == 0xBF.toByte()) {
            off += 3
            len -= 3
        }
        return String(bytes, off, len, StandardCharsets.UTF_8)
    }

    fun decodeUtf8(buf: ByteBuffer, offset: Int, length: Int): String {
        val tmp = ByteArray(length)
        for (i in 0 until length) tmp[i] = buf.get(offset + i)
        return decodeUtf8(tmp)
    }
    private const val WS_CHARS = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"
    private const val WORD_CHARS = "A-Za-z0-9_"

    /**
     * Compiles a JavaScript regex source with JS semantics on the JVM / Android (ICU): `$` is end of input (Java's
     * `$` also matches before a final line break), `.` excludes only \n \r \u2028 \u2029, `\s` is the ECMAScript
     * whitespace set, `\w`/`\b` are ASCII. Flags: "m" (multiline anchors), "s" (dotAll). No "i": write the case
     * variants out (JS and Java fold ı/İ differently).
     */
    fun re(source: String, flags: String = ""): Regex {
        val multiline = 'm' in flags
        val dotAll = 's' in flags
        require(flags.all { it == 'm' || it == 's' || it == 'u' || it == 'g' || it == 'y' }) { "unsupported flags $flags" }
        val out = StringBuilder(source.length + 16)
        var inClass = false
        var i = 0
        while (i < source.length) {
            val c = source[i]
            if (c == '\\' && i + 1 < source.length) {
                val n = source[i + 1]
                when {
                    n == 's' -> out.append(if (inClass) WS_CHARS else "[$WS_CHARS]")
                    n == 'S' -> { require(!inClass) { "\\S inside a class" }; out.append("[^$WS_CHARS]") }
                    n == 'w' -> out.append(if (inClass) WORD_CHARS else "[$WORD_CHARS]")
                    n == 'W' -> { require(!inClass) { "\\W inside a class" }; out.append("[^$WORD_CHARS]") }
                    n == 'b' && !inClass -> out.append("(?:(?<=[$WORD_CHARS])(?![$WORD_CHARS])|(?<![$WORD_CHARS])(?=[$WORD_CHARS]))")
                    n == 'B' && !inClass -> out.append("(?:(?<=[$WORD_CHARS])(?=[$WORD_CHARS])|(?<![$WORD_CHARS])(?![$WORD_CHARS]))")
                    n == 'd' -> out.append(if (inClass) "0-9" else "[0-9]")
                    else -> out.append(c).append(n)
                }
                i += 2
                continue
            }
            if (inClass) {
                if (c == ']') inClass = false
                // Java treats '[' inside a class as a nested class / '&&' as intersection; JS takes them literally.
                if (c == '[') out.append("\\[") else if (c == '&') out.append("\\&") else out.append(c)
                i++
                continue
            }
            when (c) {
                '[' -> {
                    inClass = true
                    out.append(c)
                    // "[]" / "[^]" and a leading ']' are literal-free in JS ("[]" matches nothing); keep simple cases.
                    if (i + 1 < source.length && source[i + 1] == '^') { out.append('^'); i++ }
                }
                '$' -> out.append(if (multiline) "(?=[\\n\\r\\u2028\\u2029]|\\z)" else "\\z")
                '^' -> out.append(if (multiline) "(?:(?<=[\\n\\r\\u2028\\u2029])|\\A)" else "\\A")
                '.' -> out.append(if (dotAll) "[\\s\\S]" else "[^\\n\\r\\u2028\\u2029]")
                else -> out.append(c)
            }
            i++
        }
        return Regex(out.toString())
    }
}
