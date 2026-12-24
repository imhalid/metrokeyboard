package com.metrokeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deleting back to a finished word: it stays apart from the word before it, and as it stands. */
class BackIntoWordTest {

    /**
     * An editor like some web pages and chat boxes: a space left at the end of the text by a deletion is
     * gone by the time something else is written. [marks]: the word can be marked as composing in place,
     * the way the keyboard does it (MetroIME.ConnectionSink).
     */
    private class TrimmingEditor(private val marks: Boolean) : com.metrokeyboard.engine.TextSink {
        val e = FakeEditor()
        private var deleted = false
        private fun trim() {
            if (deleted && e.cursor == e.text.length && e.text.endsWith(" ")) e.deleteBefore(1)
            deleted = false
        }
        override fun textBefore(n: Int) = e.textBefore(n)
        override fun textAfter(n: Int) = e.textAfter(n)
        override fun hasSelection() = false
        override fun setComposing(text: String) { if (e.compStart < 0) trim(); e.setComposing(text) }
        override fun finishComposing() = e.finishComposing()
        override fun commit(text: String) { if (e.compStart < 0) trim(); e.commit(text) }
        override fun deleteBefore(n: Int) { e.deleteBefore(n); deleted = n > 1 }
        override fun backspaceKey() = e.backspaceKey()
        override fun enter() = e.enter()
        override fun capsAtCursor() = e.capsAtCursor()
        private fun mark(n: Int) { e.compStart = e.cursor - n; e.compEnd = e.cursor; deleted = false }
        override fun composeBefore(word: String) { if (marks) mark(word.length) else super.composeBefore(word) }
        override fun replaceBefore(expected: String, replacement: String): Boolean {
            if (!marks) return super.replaceBefore(expected, replacement)
            if (textBefore(expected.length) != expected) return false
            mark(expected.length)
            commit(replacement)
            return true
        }
    }

    private fun typed(lang: String, marks: Boolean, keys: String): String {
        val editor = TrimmingEditor(marks)
        val logic = com.metrokeyboard.engine.InputLogic(editor).apply {
            suggester = Fixtures.suggester(lang)
            if (lang == "tr") tinyfix = TinyfixInputTest.tinyfix
            locale = suggester!!.dict.locale
            startInput(com.metrokeyboard.engine.FieldOptions())
        }
        var clock = 10_000L
        for (c in keys) {
            clock += 3000
            when (c) { ' ' -> logic.onSpace(clock); '\b' -> logic.onBackspace(); else -> logic.onChar(c.toString()) }
        }
        return editor.e.toString()
    }

    @Test fun theWordIsNotJoinedToTheOneBefore() {
        // what deleting the word and writing it anew does in such an editor
        assertEquals("Helloworld", typed("en", marks = false, "hello world \b"))
        assertEquals("Hello world", typed("en", marks = true, "hello world \b"))
        assertEquals("Merhaba dünya", typed("tr", marks = true, "merhaba dünya \b"))
        // the first backspace takes a correction back, the next one goes to the word
        assertEquals("So teh ", typed("en", marks = true, "so teh \b"))
        assertEquals("So teh", typed("en", marks = true, "so teh \b\b"))
        // a correction that joined two words
        assertEquals("Bu hiçbir ", typed("tr", marks = true, "bu hiç bir "))
        assertEquals("Bu hiç bir", typed("tr", marks = true, "bu hiç bir \b\b"))
    }

    @Test fun aPauseWhileDeletingRewritesNothing() {
        fun typist() = Typist("tr").also { it.logic.tinyfix = TinyfixInputTest.tinyfix }
        val t = typist().type("bende geldim a\b")
        t.logic.onTypingPause()
        assertEquals("Bende geldim ", t.toString())
        // typing on, the sentence is checked again
        t.type("ama ")
        t.logic.onTypingPause()
        assertEquals("Ben de geldim ama ", t.toString())
    }

    @Test fun aWordOnlyComeBackToIsNotCorrected() {
        val t = Typist("en")
        t.logic.settings.autoCorrect = false
        t.type("my freind ")
        t.logic.settings.autoCorrect = true
        assertEquals("My freind ", t.type("\b ").toString())
        // changing a letter makes it a word being typed again
        assertEquals("My friend ", t.type("\b\bd ").toString())
    }

    @Test fun knownWordsMissingFromTheDictionaryAreLeftAlone() {
        val tr = Fixtures.suggester("tr")
        for (w in listOf("düşünebilirdiniz", "gırtlaktan")) assertNull(w, tr.suggest(w).autoCorrection)
        // English tinyfix knows far more words than the dictionary: rare ones are not slips
        val t = Typist("en").also { it.logic.englishFix = TinyfixEnInputTest.english }
        assertEquals("The darting botch ", t.type("the darting botch ").toString())
        assertTrue(t.strip.toString(), t.strip.none { it.bold })
        // real slips and left-out apostrophes still are fixed
        assertEquals("Because I can't.", Typist("en").also { it.logic.englishFix = TinyfixEnInputTest.english }.type("becuase i cant.").toString())
    }
}
