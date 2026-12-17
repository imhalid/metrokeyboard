package com.metrokeyboard

import com.metrokeyboard.engine.TextNav
import org.junit.Assert.assertEquals
import org.junit.Test

class TextNavTest {
    /** applies word-left until the start, collecting the positions */
    private fun lefts(t: String): List<Int> {
        val out = ArrayList<Int>()
        var p = t.length
        while (p > 0) { p = TextNav.wordLeft(t, p); out += p }
        return out
    }

    private fun rights(t: String): List<Int> {
        val out = ArrayList<Int>()
        var p = 0
        while (p < t.length) { p = TextNav.wordRight(t, p); out += p }
        return out
    }

    @Test fun wordLeftStopsAtWordStarts() {
        val t = "merhaba dünya"
        assertEquals(8, TextNav.wordLeft(t, t.length))
        assertEquals(0, TextNav.wordLeft(t, 8))
        // from inside a word: to its start
        assertEquals(8, TextNav.wordLeft(t, 11))
        assertEquals(0, TextNav.wordLeft(t, 0))
    }

    @Test fun wordRightStopsAtWordEnds() {
        val t = "merhaba dünya"
        assertEquals(7, TextNav.wordRight(t, 0))
        assertEquals(13, TextNav.wordRight(t, 7))
        assertEquals(13, TextNav.wordRight(t, 13))
        assertEquals(7, TextNav.wordRight(t, 3))
    }

    @Test fun turkishLettersAndApostrophesStayInTheWord() {
        val t = "Ankara'da ığdır şöyle çok"
        assertEquals(listOf(22, 16, 10, 0), lefts(t))
        assertEquals(listOf(9, 15, 21, 25), rights(t))
        // English contractions too, with either apostrophe
        assertEquals(0, TextNav.wordLeft("don't", 5))
        assertEquals(5, TextNav.wordRight("don’t", 0))
        // a quote at the edge of a word is not part of it
        assertEquals(listOf(5, 1, 0), lefts("'evet'"))
    }

    @Test fun punctuationRunsAreOneStep() {
        val t = "hello, world... ok"
        assertEquals(listOf(16, 12, 7, 5, 0), lefts(t))
        assertEquals(listOf(5, 6, 12, 15, 18), rights(t))
        // symbols-only runs ("@@", emoji) move as one, never splitting a surrogate pair
        val e = "hi 😀😀 x"
        assertEquals(3, TextNav.wordLeft(e, 7))
        assertEquals(7, TextNav.wordRight(e, 3))
    }

    @Test fun lineBreaksAreStepsOfTheirOwn() {
        val t = "one\ntwo"
        assertEquals(4, TextNav.wordLeft(t, 7))
        assertEquals(3, TextNav.wordLeft(t, 4))
        assertEquals(0, TextNav.wordLeft(t, 3))
        assertEquals(3, TextNav.wordRight(t, 0))
        assertEquals(4, TextNav.wordRight(t, 3))
        // trailing blanks on a line stop at the line start first
        val u = "abc\n   "
        assertEquals(4, TextNav.wordLeft(u, u.length))
    }

    @Test fun deleteWordTakesTheWordAndTheBlanksAfterIt() {
        assertEquals(6, TextNav.deleteWordLength("hello world "))
        assertEquals(5, TextNav.deleteWordLength("hello world"))
        assertEquals(10, TextNav.deleteWordLength("İstanbul'a"))
        assertEquals(3, TextNav.deleteWordLength("yes..."))
        assertEquals(1, TextNav.deleteWordLength("line\n"))
        assertEquals(0, TextNav.deleteWordLength(""))
    }
}
