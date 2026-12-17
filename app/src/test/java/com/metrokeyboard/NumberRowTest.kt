package com.metrokeyboard

import com.metrokeyboard.keyboard.FieldKind
import com.metrokeyboard.keyboard.KeyDef
import com.metrokeyboard.keyboard.KeyType
import com.metrokeyboard.keyboard.Layouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberRowTest {
    private val bottom = Layouts.bottomRow(KeyDef(KeyType.SYMBOLS, "&123", width = 1.5f), FieldKind.TEXT, "")

    @Test fun numberRowSitsAboveTheLetters() {
        for (lang in listOf("en", "tr")) {
            val plain = Fixtures.geometry(lang)
            val g = Fixtures.geometry(lang, numberRow = true)
            assertEquals(plain.layout.rows.size + 1, g.layout.rows.size)
            assertEquals("row height is unchanged", plain.rowHeight, g.rowHeight, 0.01f)
            val digits = g.keys.filter { it.row == 0 }
            assertEquals("1234567890", digits.joinToString("") { it.def.output })
            assertTrue(digits.all { it.def.type == KeyType.CHAR && !it.def.isLetter && !it.def.isFunctional })
            // the row spans the whole width, like the letter rows
            assertEquals(0f, digits.first().hitLeft, 0.01f)
            assertEquals(g.width, digits.last().hitRight, 0.01f)
            // letters keep their relative positions, one row lower
            val q = plain.keyFor('q')!!
            val q2 = g.keyFor('q')!!
            assertEquals(q.centerX, q2.centerX, 0.01f)
            assertEquals(q.centerY + g.rowHeight, q2.centerY, 0.01f)
        }
    }

    @Test fun digitsHaveAlternates() {
        val row = Layouts.numberRow()
        val one = row.keys.first { it.output == "1" }
        assertTrue(one.popup.containsAll(listOf("¹", "½")))
        assertTrue(row.keys.first { it.output == "0" }.popup.contains("°"))
    }

    @Test fun proximityIgnoresTheNumberRow() {
        val g = Fixtures.geometry("en", numberRow = true)
        val plain = Fixtures.geometry("en")
        assertEquals(10f, g.keyDistance('1', 'q'), 0f)
        assertEquals(plain.keyDistance('q', 'w'), g.keyDistance('q', 'w'), 0.001f)
        assertEquals(plain.keyDistance('q', 'a'), g.keyDistance('q', 'a'), 0.001f)
    }

    @Test fun cursorNubLettersStillPresent() {
        for (lang in listOf("en", "tr")) {
            val g = Fixtures.geometry(lang, numberRow = true)
            assertTrue(g.layout.nubBetween.all { g.keyFor(it)?.def?.isLetter == true })
        }
    }

    @Test fun onlyLetterLayoutsGetIt() {
        // default off, and other layouts have no such option
        assertEquals(4, Layouts.qwertyEnglish(bottom).rows.size)
        assertEquals(5, Layouts.qwertyEnglish(bottom, numberRow = true).rows.size)
        assertEquals(5, Layouts.qwertyTurkish(bottom, numberRow = true).rows.size)
        assertEquals(4, Layouts.t9("en", "").rows.size)
        assertEquals(4, Layouts.symbols(0, bottom).rows.size)
    }

    @Test fun typingDigitsFromTheRow() {
        // digits typed between words are not autocorrected into letters
        val t = Typist("en").type("call me at 5 ")
        assertEquals("Call me at 5 ", t.toString())
    }
}
