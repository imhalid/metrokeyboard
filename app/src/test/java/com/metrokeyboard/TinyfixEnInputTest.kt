package com.metrokeyboard

import com.metrokeyboard.engine.TinyfixEn
import com.metrokeyboard.engine.tinyfixen.EnglishTinyfix
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** English typing with English tinyfix wired into the typing logic: the sentence pass, undo, what it leaves alone. */
class TinyfixEnInputTest {
    companion object {
        private val dir = File("models/tinyfix-en")

        val english: TinyfixEn by lazy {
            TinyfixEn(
                EnglishTinyfix.load(
                    File(dir, "words.txt").readText(),
                    File(dir, "wrong-word.onnx").readBytes(),
                    File(dir, "wrong-word-vocab.txt").readText(),
                    File(dir, "wrong-word-confusions.txt").readText(),
                ),
            )
        }
    }

    @After fun forget() = english.clearIgnored()

    private fun typist(lang: String = "en") = Typist(lang).also { it.logic.englishFix = english }

    @Test fun aRealWordInTheWrongPlaceIsFixedWhenTheSentenceEnds() {
        // "form" is a word, so only the words around it can say it is wrong
        assertEquals("I will send it from home tomorrow.", typist().type("i will send it form home tomorrow.").toString())
        assertEquals("Please fill out the form and return it.", typist().type("please fill out the form and return it.").toString())
    }

    @Test fun theSentencePassOnAPauseAndBackspaceUndoesIt() {
        val t = typist().type("i am to tired to cook ")
        assertEquals("I am to tired to cook ", t.toString())
        t.logic.onTypingPause()
        assertEquals("I am too tired to cook ", t.toString())
        // backspace right after undoes it, and it isn't done again
        t.type("\b")
        assertEquals("I am to tired to cook ", t.toString())
        t.logic.onTypingPause()
        assertEquals("I am to tired to cook ", t.toString())
    }

    @Test fun wordsTheUserKeepsAreNotFixed() {
        val t = typist()
        t.logic.englishFix!!.ignore("form")
        assertEquals("I will send it form home tomorrow.", t.type("i will send it form home tomorrow.").toString())
    }

    @Test fun turnedOffOrNotLoadedItDoesNothing() {
        val off = typist()
        off.logic.settings.englishRules = false
        assertEquals("I will send it form home tomorrow.", off.type("i will send it form home tomorrow.").toString())
        val none = Typist("en")
        assertEquals("I will send it form home tomorrow.", none.type("i will send it form home tomorrow.").toString())
    }

    @Test fun turkishTextIsNotTouchedWhileTypingEnglish() {
        val t = typist().type("bu çok güzel bir gün.")
        assertFalse(t.toString(), t.toString().contains("ok."))
    }

    @Test fun bilingualModeStillFixesEnglishNextToSharedWords() {
        fun bi() = typist().also { it.logic.extraSuggesters = listOf(Fixtures.suggester("tr")) }
        // "a" and "laptop" appear in tr.txt too, but they are English words and must not silence tinyfix-en
        assertEquals("It's a beautiful day.", bi().type("its a beautiful day.").toString())
        assertEquals("I am writing a letter.", bi().type("i am writting a letter.").toString())
        assertEquals("Bring your laptop.", bi().type("bring you're laptop.").toString())
        // Turkish-only text stays untouched
        assertEquals("Bu çok güzel bir gün.", bi().type("bu çok güzel bir gün.").toString())
    }

    @Test fun contractionsInEnDictAndRareTyposAreStillFixed() {
        // "cant" and "wont" exist in dict/en.txt above RARE, yet fixed contraction rules still apply
        assertEquals("I can't go there.", typist().type("i cant go there.").toString())
        assertEquals("I won't do that.", typist().type("i wont do that.").toString())
        // rare OpenSubtitles typos in dict/en.txt (below RARE) are still fixed by tinyfix-en
        val fixes = english.sentenceFixes(
            "we should seperate them",
            skip = { false },
            knownWord = { w -> val d = Fixtures.dict("en"); d.score(d.lower(w)) >= com.metrokeyboard.engine.Suggester.RARE },
        )
        assertEquals(listOf("separate"), fixes.map { it.replacement })
    }

    @Test fun undoingCapitalIWordKeepsLowercaseInSameField() {
        val t = typist().type("its a nice day ")
        t.logic.onTypingPause()
        assertEquals("It's a nice day ", t.toString())
        t.type("\b")
        assertEquals("Its a nice day ", t.toString())
        // lowercase "its" in the same field must match kept ("its", not Turkish "ıts")
        t.type("and its a nice day ")
        t.logic.onTypingPause()
        assertEquals("Its a nice day and its a nice day ", t.toString())
    }

    @Test fun isKnownCoversTinyfixWordListAndBritishRules() {
        assertTrue(english.isKnown("colour"))
        assertTrue(english.isKnown("emoji"))
        assertFalse(english.isKnown("qwertyasdf"))
    }
}
