package com.metrokeyboard

import com.metrokeyboard.engine.FieldOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Putting the cursor at the end of a word offers corrections for it again, without changing the
 * text by itself: the word is only replaced when the user picks one.
 */
class TapToCorrectTest {

    /** text typed into the field earlier, left exactly as it was written */
    private fun written(text: String): Typist = Typist("en").also {
        it.logic.startInput(FieldOptions(autoCorrect = false))
        it.type(text)
        it.logic.startInput(FieldOptions())
    }

    /** moves the editor's cursor the way the app does when the user taps, then tells the logic */
    private fun tapAfter(t: Typist, word: String) {
        val at = t.editor.text.indexOf(word)
        assertTrue("“$word” not in “${t.editor}”", at >= 0)
        t.editor.cursor = at + word.length
        t.logic.onCursorMovedExternally(resume = true)
    }

    @Test fun tappingAfterAWordOffersCorrectionsForIt() {
        val t = written("i hav a problem here ")
        assertEquals("I hav a problem here ", t.toString())
        tapAfter(t, "hav")
        assertTrue(t.strip.map { it.text }.contains("have"))
        // nothing has changed in the text yet
        assertEquals("I hav a problem here ", t.toString())
        t.logic.onPick(t.strip.first { it.text == "have" })
        assertEquals("I have a problem here ", t.toString())
    }

    @Test fun pickingDoesNotAddASecondSpaceInsideTheSentence() {
        val t = written("the wether is nice ")
        assertEquals("The wether is nice ", t.toString())
        tapAfter(t, "wether")
        t.logic.onPick(t.strip.first { it.text == "whether" })
        assertEquals("The whether is nice ", t.toString())
    }

    @Test fun spaceNeverCorrectsAWordThatWasOnlyTappedInto() {
        // while it is being typed, the same word is corrected
        assertEquals("My whether ", Typist("en").type("my wether ").toString())

        val t = written("my wether is bad ")
        tapAfter(t, "wether")
        assertTrue(t.strip.map { it.text }.contains("whether"))
        // written earlier and left alone: it is the user's word, space keeps it
        t.type(" ")
        assertEquals("My wether  is bad ", t.toString())
    }

    @Test fun typingIntoATappedWordMakesItCorrectableAgain() {
        val t = written("my hav ")
        tapAfter(t, "hav")
        t.type("e ")
        assertEquals("My have  ", t.toString())
    }

    @Test fun theCursorIsNeverDraggedOutOfTheMiddleOfAWord() {
        val t = Typist("en")
        t.type("problem ")
        t.editor.cursor = 3
        t.logic.onCursorMovedExternally(resume = true)
        assertEquals(3, t.editor.cursor)
        assertEquals("Problem ", t.toString())
    }

    @Test fun movingWithoutResumeLeavesTheWordAlone() {
        val t = written("the wether is nice ")
        t.editor.cursor = t.editor.text.indexOf("wether") + 6
        t.logic.onCursorMovedExternally()
        assertTrue(t.strip.none { it.text == "whether" })
    }
}
