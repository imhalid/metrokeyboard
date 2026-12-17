package com.metrokeyboard

import com.metrokeyboard.keyboard.FieldKind
import com.metrokeyboard.keyboard.KeyDef
import com.metrokeyboard.keyboard.KeyType
import com.metrokeyboard.keyboard.KeyboardGeometry
import com.metrokeyboard.keyboard.Layouts
import com.metrokeyboard.keyboard.Split
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitKeyboardTest {
    private val bottom = Layouts.bottomRow(KeyDef(KeyType.SYMBOLS, "&123", width = 1.5f), FieldKind.TEXT, "ENG")

    private fun KeyboardGeometry.half(row: Int, side: Int) =
        keys.filter { it.row == row && it.side == side }.joinToString(" ") { k ->
            when (k.def.type) {
                KeyType.SHIFT -> "⇧"; KeyType.BACKSPACE -> "⌫"; KeyType.ENTER -> "↵"; KeyType.EMOJI -> "☺"
                KeyType.SPACE -> "␣"; else -> k.def.label
            }
        }

    @Test fun englishHalves() {
        val g = Fixtures.landscape("en")
        assertEquals("q w e r t", g.half(0, 0)); assertEquals("y u i o p", g.half(0, 1))
        assertEquals("a s d f g", g.half(1, 0)); assertEquals("h j k l", g.half(1, 1))
        assertEquals("⇧ z x c v", g.half(2, 0)); assertEquals("b n m ⌫", g.half(2, 1))
        assertEquals("&123 ☺ , ␣", g.half(3, 0)); assertEquals("␣ . ↵", g.half(3, 1))
    }

    @Test fun turkishHalves() {
        val g = Fixtures.landscape("tr")
        assertEquals("q w e r t y", g.half(0, 0)); assertEquals("u ı o p ğ ü", g.half(0, 1))
        assertEquals("a s d f g h", g.half(1, 0)); assertEquals("j k l ş i", g.half(1, 1))
        assertEquals("⇧ z x c v b", g.half(2, 0)); assertEquals("n m ö ç ⌫", g.half(2, 1))
        assertEquals("&123 ☺ , ␣", g.half(3, 0)); assertEquals("␣ . ↵", g.half(3, 1))
    }

    @Test fun numberRowSplitsInTheMiddle() {
        for (lang in listOf("en", "tr")) {
            val g = Fixtures.landscape(lang, numberRow = true)
            assertEquals("1 2 3 4 5", g.half(0, 0))
            assertEquals("6 7 8 9 0", g.half(0, 1))
            assertEquals(if (lang == "en") "q w e r t" else "q w e r t y", g.half(1, 0))
        }
    }

    @Test fun symbolPagesSplitToo() {
        val sym = Split.apply(Layouts.symbols(0, Layouts.bottomRow(KeyDef(KeyType.ALPHA, "abc", width = 1.5f), FieldKind.TEXT, "")))
        val g = KeyboardGeometry(sym, 2280f, 4 * 107f, 8f, 12f)
        assertEquals("1 2 3 4 5", g.half(0, 0))
        assertEquals("@ # $ % &", g.half(1, 0))
        assertEquals("abc ☺ , ␣", g.half(3, 0))
        // the same gap as the letters, so switching to &123 doesn't move the halves
        val letters = Fixtures.landscape("en")
        assertEquals(letters.splitGap, g.splitGap, 0.01f)
        assertEquals(letters.sideBounds(letters.keys.first { it.side == 1 }).first, g.sideBounds(g.keys.first { it.side == 1 }).first, 0.5f)
    }

    @Test fun emailAndUrlRowsGetTwoSpaces() {
        for (field in listOf(FieldKind.EMAIL, FieldKind.URL)) {
            val l = Split.apply(Layouts.qwertyEnglish(Layouts.bottomRow(KeyDef(KeyType.SYMBOLS, "&123", width = 1.5f), field, "")))
            val g = KeyboardGeometry(l, 2280f, 4 * 107f, 8f, 12f)
            val spaces = g.keys.filter { it.def.type == KeyType.SPACE }
            assertEquals(2, spaces.size)
            assertEquals(setOf(0, 1), spaces.map { it.side }.toSet())
            assertTrue(g.keys.any { it.def.label == ".com" && it.side == 1 })
        }
    }

    @Test fun keypadsDoNotSplit() {
        for (l in listOf(Layouts.t9("en", ""), Layouts.numeric(true), Layouts.numeric(false), Layouts.dateTime())) {
            assertSame(l, Split.apply(l))
            assertFalse(KeyboardGeometry(l, 2280f, 400f, 8f, 12f).isSplit)
        }
        // and splitting twice changes nothing
        val once = Split.apply(Layouts.qwertyEnglish(bottom))
        assertSame(once, Split.apply(once))
    }

    @Test fun gapIsEmptyAndRoughlyAThird() {
        for (lang in listOf("en", "tr")) for (numberRow in listOf(false, true)) {
            val g = Fixtures.landscape(lang, numberRow)
            val frac = g.splitGap / g.width
            assertTrue("$frac", frac in 0.25f..0.35f)
            // keys still bigger than on a portrait phone
            assertTrue("unit ${g.unit}", g.unit > 1080f / g.layout.columns)
            for (r in g.layout.rows.indices) {
                val left = g.keys.filter { it.row == r && it.side == 0 }
                val right = g.keys.filter { it.row == r && it.side == 1 }
                assertTrue(left.isNotEmpty() && right.isNotEmpty())
                // the halves reach the screen edges, and nothing is typed deep in the gap
                assertEquals(0f, left.first().hitLeft, 0.01f)
                assertEquals(g.width, right.last().hitRight, 0.01f)
                val inner = left.maxOf { it.hitRight }
                val outer = right.minOf { it.hitLeft }
                assertTrue(outer - inner > g.splitGap * 0.5f)
                val y = left.first().centerY
                assertNull(g.keyAt((inner + outer) / 2f, y))
                // ... but a touch just past the inner key still counts as that key
                val lastLeft = left.maxBy { it.right }
                assertSame(lastLeft, g.keyAt(lastLeft.right + g.gapPx(0.15f), y))
                val firstRight = right.minBy { it.left }
                assertSame(firstRight, g.keyAt(firstRight.left - g.gapPx(0.15f), y))
            }
            // outside the keyboard the nearest key still answers
            assertNotNull(g.keyAt(-5f, 10f))
            assertNotNull(g.keyAt(g.width + 5f, 10f))
        }
    }

    private fun KeyboardGeometry.gapPx(keys: Float) = keys * unit

    @Test fun halvesKeepTheirShape() {
        // the left half is the unsplit layout scaled; the right half is the same, moved over by the gap
        for (lang in listOf("en", "tr")) {
            val s = Fixtures.landscape(lang)
            val u = KeyboardGeometry(s.layout.copy(splitGap = 0f), s.width - s.splitGap, s.height, 8f, 12f)
            for (k in s.letterKeys) {
                val p = u.keyFor(k.def.output[0])!!
                assertEquals("${k.def.label}", p.centerX + (if (k.side == 1) s.splitGap else 0f), k.centerX, 0.5f)
                assertEquals(p.centerY, k.centerY, 0.01f)
            }
        }
    }

    @Test fun autocorrectDistancesIgnoreTheGap() {
        for (lang in listOf("en", "tr")) {
            val s = Fixtures.landscape(lang)
            val u = Fixtures.landscape(lang, split = false)
            val letters = s.letterKeys.map { it.def.output[0] }
            for (a in letters) for (b in letters) {
                assertEquals("$a$b", u.keyDistance(a, b), s.keyDistance(a, b), 0.01f)
            }
            assertEquals(1f, s.keyDistance(if (lang == "tr") 'y' else 't', if (lang == "tr") 'u' else 'y'), 0.01f)
        }
    }

    @Test fun cursorNubStaysWithItsLettersOnTheLeft() {
        for (lang in listOf("en", "tr")) for (numberRow in listOf(false, true)) {
            val g = Fixtures.landscape(lang, numberRow)
            val sides = g.layout.nubBetween.map { g.keyFor(it)!!.side }.toSet()
            assertEquals(setOf(0), sides)
        }
    }

    @Test fun popupBoundsFollowTheHalf() {
        val g = Fixtures.landscape("en")
        val t = g.keyFor('t')!!
        val y = g.keyFor('y')!!
        val (l0, r0) = g.sideBounds(t)
        val (l1, r1) = g.sideBounds(y)
        assertEquals(0f, l0, 0f)
        assertTrue(r0 >= t.right && r0 < y.left)
        assertTrue(l1 <= y.left && l1 > t.right)
        assertEquals(g.width, r1, 0f)
        // unsplit: the whole width
        val u = Fixtures.geometry("en")
        assertEquals(0f to u.width, u.sideBounds(u.keyFor('t')!!))
    }
}
