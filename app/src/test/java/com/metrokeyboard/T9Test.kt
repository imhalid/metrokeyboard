package com.metrokeyboard

import com.metrokeyboard.engine.T9
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class T9Test {
    private fun typist(lang: String) = Typist(lang).also { it.logic.t9 = T9(it.dict, it.history) }

    /** digits = T9 keys, ' ' = space, '\b' = backspace, '>' = next, '1' = punctuation */
    private fun Typist.keys(s: String, startClock: Long = 50_000L): Typist {
        var clock = startClock
        for (c in s) {
            clock += 300
            when (c) {
                ' ' -> logic.onSpace(clock)
                '\b' -> logic.onBackspace()
                '>' -> logic.onT9Next()
                '1' -> logic.onT9Punct(clock)
                else -> logic.onT9Key(c)
            }
        }
        return this
    }

    @Test fun sequencesOfEveryWordMatchTheKeys() {
        val en = T9(Fixtures.dict("en"))
        assertEquals("843", en.digitsOf("the"))
        assertEquals("4663", en.digitsOf("good"))
        assertEquals("36618", en.digitsOf("don't"))
        val tr = T9(Fixtures.dict("tr"))
        assertEquals("48629346", tr.digitsOf("günaydın"))
        assertEquals("83735587537", tr.digitsOf("teşekkürler"))
    }

    @Test fun commonWordsComeFirst() {
        val en = T9(Fixtures.dict("en"))
        assertEquals("the", en.lookup("843").exact.first())
        assertEquals("good", en.lookup("4663").exact.first())
        assertTrue(en.lookup("4663").exact.containsAll(listOf("home", "gone")))
        assertEquals("you", en.lookup("968").exact.first())
        val tr = T9(Fixtures.dict("tr"))
        assertEquals("günaydın", tr.lookup("48629346").exact.first())
        assertEquals("merhaba", tr.lookup("6374222").exact.first())
        assertEquals("teşekkürler", tr.lookup("83735587537").exact.first())
        assertEquals("bir", tr.lookup("247").exact.first())
    }

    @Test fun halfTypedWordShowsTheStartOfTheLikelyWord() {
        // "466" is not a word on its own in a useful way: show the start of the best longer word
        val r = T9(Fixtures.dict("en")).lookup("84")
        assertEquals(2, r.shown.length)
        assertTrue(r.longer.isNotEmpty())
    }

    @Test fun typingAWordAndSpace() {
        val t = typist("en").keys("843 4663 ")
        assertEquals("The good ", t.toString())
    }

    @Test fun nextKeyCyclesTheWordsOfTheSameKeys() {
        val t = typist("en").keys("4663")
        val first = t.logic.composingText
        t.keys(">")
        val second = t.logic.composingText
        assertTrue("$first / $second", first != second && second.isNotEmpty())
        t.keys(" ")
        assertEquals("$second ", t.toString())
    }

    @Test fun backspaceRemovesTheLastKey() {
        val t = typist("en").keys("46634")
        t.keys("\b")
        assertEquals("Good", t.logic.composingText)
        t.keys("\b\b\b\b")
        assertEquals("", t.toString())
    }

    @Test fun stripOffersTheWordsAndLongerOnes() {
        val t = typist("tr").keys("6374")
        val words = t.strip.map { it.text.lowercase() }
        assertTrue(words.toString(), "merhaba" in words)
    }

    @Test fun punctuationKeyCyclesWhenTappedAgain() {
        val t = typist("en").keys("843")
        t.keys("1")
        assertEquals("The.", t.toString().trimEnd())
        t.keys("1", startClock = 50_100L)   // straight after: cycles to ","
        assertEquals("The,", t.toString().trimEnd())
    }

    @Test fun turkishSentence() {
        val t = typist("tr").keys("6374222 48629346 ")
        assertEquals("Merhaba günaydın ", t.toString())
    }

    @Test fun theWordChosenLastTimeComesFirst() {
        // "içli" and "içki" are the same keys (4 2 5 4); içki is far more common
        val t = typist("tr")
        assertEquals("İçki", t.keys("4254").logic.composingText)
        val tr = java.util.Locale.forLanguageTag("tr")
        var guard = 0
        while (t.logic.composingText.lowercase(tr) != "içli" && guard++ < 20) t.keys(">")
        assertEquals("İçli", t.logic.composingText)
        t.keys(" ")
        // one choice is enough: next time içli is shown first
        t.keys("4254")
        assertEquals("içli", t.logic.composingText)
        // and it survives a restart (saved with the rest of the history)
        val copy = com.metrokeyboard.engine.UserHistory().apply { deserialize(t.history.serialize()) }
        assertEquals("içli", T9(t.dict, copy).lookup("4254").exact.first())
    }

    @Test fun pickingFromTheBarAlsoCounts() {
        val t = typist("tr").keys("4254")
        t.logic.onPick(t.strip.first { it.text.lowercase(java.util.Locale.forLanguageTag("tr")) == "içli" })
        assertEquals("içli", T9(t.dict, t.history).lookup("4254").exact.first())
    }
}
