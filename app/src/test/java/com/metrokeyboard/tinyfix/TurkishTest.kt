package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.Js
import com.metrokeyboard.engine.tinyfix.JsPow
import com.metrokeyboard.engine.tinyfix.Turkish
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** src/turkish.ts behaviour that differs from Kotlin's own casing (expected values are what the TS engine returns). */
class TurkishTest {
    /** JsPow.pow equals node's Math.pow bit for bit (js_pow.tsv, incl. special cases). */
    @Test
    fun powMatchesV8() {
        var bad = 0
        val rows = TinyfixTestData.goldenRows("js_pow.tsv")
        for (r in rows) {
            val want = Js.number(r[2])
            val got = JsPow.pow(Js.number(r[0]), Js.number(r[1]))
            if (got.toRawBits() != want.toRawBits() && !(got.isNaN() && want.isNaN())) {
                if (bad++ < 5) println("pow(${r[0]}, ${r[1]}) = $got, V8 ${r[2]}")
            }
        }
        assertEquals(0, bad)
        assertTrue(rows.size > 4000)
    }

    @Test
    fun casingKeepsOneUnitPerLetter() {
        assertEquals("istanbul", Turkish.lowerTr("İstanbul"))
        assertEquals("ıspanak", Turkish.lowerTr("ISPANAK"))
        assertEquals("ankara'ya", Turkish.lowerTr("ANKARA’YA"))
        assertEquals("İSTANBUL", Turkish.upperTr("istanbul"))
        assertEquals("IŞIK", Turkish.upperTr("ışık"))
        assertEquals("İ".length, Turkish.lowerTr("İ").length)
        assertEquals("SS", Turkish.upperTr("ß"))
    }

    @Test
    fun caseHelpers() {
        assertEquals("Çok", Turkish.matchCase("Cok", "çok"))
        assertEquals("ÇOK", Turkish.matchCase("COK", "çok"))
        assertEquals("çok", Turkish.matchCase("cok", "çok"))
        assertTrue(Turkish.isUpperInitial("İzmir"))
        assertFalse(Turkish.isAllUpper("I"))
        assertTrue(Turkish.isAllUpper("TBMM"))
        assertTrue(Turkish.isLetter("ğ"))
        assertFalse(Turkish.isLetter("1"))
        assertFalse(Turkish.isLetter("ab"))
    }

    @Test
    fun markVariantsAndNearKeys() {
        assertEquals(listOf("çok", "cök", "çök"), Turkish.markVariants("cok"))
        assertEquals(listOf("istanbul", "ıştanbul", "iştanbul", "ıstanbül", "istanbül", "ıştanbül", "iştanbül"), Turkish.markVariants("ıstanbul"))
        assertTrue(Turkish.areNearKeys("a", "s"))
        assertTrue(Turkish.areNearKeys("ş", "i"))
        assertFalse(Turkish.areNearKeys("a", "p"))
        assertEquals("Cok guzel", Turkish.stripMarksIn("Çok güzel", listOf(intArrayOf(0, 9))))
    }

    @Test
    fun jsSemantics() {
        assertEquals("ev", Js.trim("﻿ ev "))
        assertEquals(3.0, Js.round(2.5), 0.0)
        assertEquals(-2.0, Js.round(-2.5), 0.0)
        assertEquals(0.0, Js.round(0.49999999999999994), 0.0)
        assertEquals(0.0, Js.number(""), 0.0)
        assertTrue(Js.number("12x").isNaN())
        assertEquals(12.0, Js.parseInt(" 12x"), 0.0)
    }
}
