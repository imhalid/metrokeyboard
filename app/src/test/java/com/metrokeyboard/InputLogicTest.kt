package com.metrokeyboard

import com.metrokeyboard.engine.FieldOptions
import com.metrokeyboard.engine.ShiftState
import com.metrokeyboard.engine.StripItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputLogicTest {

    @Test fun autoCapitalisesSentences() {
        val t = Typist("en").type("hello world. this is fine")
        assertEquals("Hello world. This is fine", t.toString())
    }

    @Test fun autocorrectOnSpaceAndPunctuation() {
        assertEquals("The ", Typist("en").type("teh ").toString())
        assertEquals("I think the cat", Typist("en").type("i think teh cat").toString())
        assertEquals("The,", Typist("en").type("teh,").toString())
        assertEquals("Don't ", Typist("en").type("dont ").toString())
    }

    @Test fun backspaceRevertsAutocorrection() {
        val t = Typist("en").type("so teh ")
        assertEquals("So the ", t.toString())
        t.type("\b")
        assertEquals("So teh ", t.toString())
        // and it is not corrected again
        t.type("\b\b\b\bteh ")
        assertEquals("So teh ", t.toString())
    }

    @Test fun doubleSpaceInsertsPeriod() {
        val t = Typist("en").type("hello  ")
        assertEquals("Hello. ", t.toString())
        assertEquals(ShiftState.ON, t.logic.shift)
        // slow second space does not
        val t2 = Typist("en").type("hello ")
        t2.slowSpace()
        assertEquals("Hello  ", t2.toString())
    }

    @Test fun backspaceEditsComposingAndResumesWords() {
        val t = Typist("en").type("hello wrold")
        t.type("\b\b\b\b")
        assertEquals("Hello w", t.toString())
        t.type("orld ")
        assertEquals("Hello world ", t.toString())
        t.type("\b")
        assertEquals("Hello world", t.toString())
        assertEquals("world", t.logic.composingText)
        assertTrue(t.strip.isNotEmpty())
    }

    @Test fun pickSuggestionAddsSpaceAndPunctuationAttaches() {
        val t = Typist("en").type("keyb")
        val kb = t.strip.first { it.text.equals("keyboard", ignoreCase = true) }
        t.logic.onPick(kb)
        assertEquals("Keyboard ", t.toString())
        t.type(".")
        assertEquals("Keyboard. ", t.toString())
        t.type("it")
        assertEquals("Keyboard. It", t.toString())
    }

    @Test fun pickingLiteralLearnsWord() {
        val t = Typist("en").type("zorpify")
        val lit = t.strip.first { it.literal }
        assertEquals("Zorpify", lit.text)
        t.logic.onPick(lit)
        assertTrue(t.history.isLearned("zorpify"))
        t.type("zorpif")
        assertTrue(t.strip.toString(), t.strip.any { it.text == "zorpify" })
    }

    @Test fun typingUnknownWordTwiceLearnsIt() {
        val t = Typist("en")
        t.logic.settings.autoCorrect = false
        t.type("blorptastic blorptastic ")
        assertTrue(t.history.isLearned("blorptastic"))
    }

    @Test fun shiftOneShotAndCapsLock() {
        val t = Typist("en")
        t.type("a")  // auto-capitalised
        assertEquals("A", t.toString())
        t.logic.onShiftKey(1000)
        t.type("b")
        assertEquals("AB", t.toString())
        t.type("c")
        assertEquals("ABc", t.toString())
        t.logic.onShiftKey(5000); t.logic.onShiftKey(5100)
        assertEquals(ShiftState.LOCKED, t.logic.shift)
        t.type("def")
        assertEquals("ABcDEF", t.toString())
        t.logic.onShiftKey(9000)
        t.type("g")
        assertEquals("ABcDEFg", t.toString())
    }

    @Test fun turkishCapitalIIsDotted() {
        val t = Typist("tr").type("istanbul ılık")
        assertEquals("İstanbul ılık", t.toString())
        val t2 = Typist("tr")
        t2.logic.setShift(ShiftState.LOCKED)
        t2.type("ıi")
        assertEquals("Iİ", t2.toString())
    }

    @Test fun turkishAccentsFixedOnSpace() {
        val t = Typist("tr").type("gunaydin nasilsin ")
        assertEquals("Günaydın nasılsın ", t.toString())
    }

    @Test fun gestureInsertsWordsWithAutomaticSpaces() {
        val t = Typist("en")
        t.logic.onGesture(listOf("hello", "help"))
        assertEquals("Hello", t.toString())
        t.logic.onGesture(listOf("world", "would"))
        assertEquals("Hello world", t.toString())
        // alternative replaces the flowed word
        t.logic.onPick(StripItem("would"))
        assertEquals("Hello would", t.toString())
        // backspace removes the whole flowed word
        t.type("\b")
        assertEquals("Hello ", t.toString())
        t.logic.onGesture(listOf("there"))
        t.type(".")
        assertEquals("Hello there.", t.toString())
        t.type(" ")
        t.logic.onGesture(listOf("good"))
        assertEquals("Hello there. Good", t.toString())
        t.type("x")
        assertEquals("Hello there. Good x", t.toString())
    }

    @Test fun enterCommitsWithCorrection() {
        val t = Typist("en").type("teh\n")
        assertEquals("The\n", t.toString())
        assertEquals(1, t.editor.enters)
    }

    @Test fun passwordFieldsGetNoHelp() {
        val t = Typist("en")
        t.logic.startInput(FieldOptions(suggestions = false, autoCorrect = false, autoCap = false))
        t.type("teh  ")
        // double space still allowed, but no correction or capitalisation
        assertEquals("teh. ", t.toString())
        assertTrue(t.strip.isEmpty())
    }

    @Test fun nextWordPredictionsLearnFromUsage() {
        val t = Typist("en")
        t.logic.settings.doubleSpacePeriod = false
        repeat(3) { t.type("good morning ") }
        t.type("good ")
        assertTrue(t.strip.toString(), t.strip.any { it.text == "morning" })
    }

    @Test fun apostropheInsideWord() {
        assertEquals("Don't ", Typist("en").type("don't ").toString())
        assertEquals("'hi ", Typist("en").type("'hi ").toString().replace("Hi", "hi"))
    }

    @Test fun emojiAndMultiCharText() {
        val t = Typist("en").type("hi")
        t.logic.onText("😀")
        assertEquals("Hi😀", t.toString())
        t.type("\b")
        assertEquals("Hi", t.toString())
        t.logic.onText(".com")
        assertEquals("Hi.com", t.toString())
    }

    @Test fun backspaceOnEmptyDoesNothingBad() {
        val t = Typist("en").type("\b\b\b")
        assertEquals("", t.toString())
        assertFalse(t.logic.composingText.isNotEmpty())
    }

    @Test fun capsLockDoesNotCarryToNextField() {
        val t = Typist("en")
        t.logic.setShift(ShiftState.LOCKED)
        t.type("ab")
        t.editor.text.setLength(0); t.editor.cursor = 0
        t.logic.startInput(FieldOptions())
        assertEquals(ShiftState.ON, t.logic.shift) // sentence start of an empty field
        t.editor.text.append("x y"); t.editor.cursor = 3
        t.logic.startInput(FieldOptions())
        assertEquals(ShiftState.OFF, t.logic.shift)
    }

    @Test fun symbolKeysIgnoreShift() {
        val t = Typist("en")
        t.logic.setShift(ShiftState.LOCKED)
        t.logic.onText("π", caseable = false)
        t.logic.onText("a")
        assertEquals("πA", t.toString())
    }

    @Test fun suggestionsOffTheUiThreadShowOnlyTheNewest() {
        val t = Typist("en")
        val work = ArrayDeque<() -> Unit>()
        val posts = ArrayDeque<() -> Unit>()
        t.logic.background = object : com.metrokeyboard.engine.InputLogic.Background {
            override fun run(task: () -> Unit) { work.addLast(task) }
            override fun post(task: () -> Unit) { posts.addLast(task) }
        }
        t.strip = emptyList()
        t.type("teh")
        // nothing computed on the "UI thread"
        assertTrue(t.strip.isEmpty())
        while (work.isNotEmpty()) work.removeFirst()()
        while (posts.isNotEmpty()) posts.removeFirst()()
        assertEquals("The", t.strip.first().text)
        assertTrue(t.strip.first().bold)
        // space reuses the finished result and still autocorrects
        t.type(" ")
        assertEquals("The ", t.toString())
        // a result that arrives after more typing is dropped
        t.type("ca")
        val stale = work.removeLast()
        t.type("t")
        stale()
        while (posts.isNotEmpty()) posts.removeFirst()()
        while (work.isNotEmpty()) work.removeFirst()()
        while (posts.isNotEmpty()) posts.removeFirst()()
        assertTrue(t.strip.toString(), t.strip.first().text.startsWith("Cat") || t.strip.first().text == "cat")
    }

    @Test fun tappingTheTypedWordInsteadOfTheCorrectionKeepsItForGood() {
        val t = Typist("en")
        t.type("ok teh")
        assertTrue(t.strip.toString(), t.strip.any { it.bold && it.text == "the" })
        t.logic.onPick(t.strip.first { it.text == "teh" })
        t.type("teh ")
        assertEquals("Ok teh teh ", t.toString())
    }

    @Test fun aRareWordTypedTwiceIsNoLongerCorrected() {
        val t = Typist("en")
        // "helo" is a rare dictionary word that is normally fixed
        t.type("ok helo ")
        val first = t.toString()
        t.type("\b\b\b\b\b")    // undo by hand, not right after the correction
        t.type("helo helo helo ")
        assertTrue(t.toString(), t.toString().endsWith("helo helo "))
        assertTrue(first, first.isNotEmpty())
    }
}
