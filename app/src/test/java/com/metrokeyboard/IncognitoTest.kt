package com.metrokeyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.metrokeyboard.engine.FieldOptions
import com.metrokeyboard.engine.Privacy
import com.metrokeyboard.engine.T9
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class IncognitoTest {
    private val text = InputType.TYPE_CLASS_TEXT

    @Test fun whichFieldsAreIncognito() {
        assertFalse(Privacy.isIncognito(text, 0))
        assertFalse(Privacy.isIncognito(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, EditorInfo.IME_ACTION_DONE))
        assertTrue(Privacy.isIncognito(text, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        assertTrue(Privacy.isIncognito(text, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_SEARCH))
        assertTrue(Privacy.isIncognito(text or InputType.TYPE_TEXT_VARIATION_PASSWORD, 0))
        assertTrue(Privacy.isIncognito(text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 0))
        assertTrue(Privacy.isIncognito(text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, 0))
        assertTrue(Privacy.isIncognito(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 0))
        assertFalse(Privacy.isIncognito(InputType.TYPE_CLASS_NUMBER, 0))
        // URI shares its variation bits with the numeric password variation
        assertFalse(Privacy.isPassword(text or InputType.TYPE_TEXT_VARIATION_URI))
    }

    private fun incognito(lang: String = "en") = Typist(lang).also { it.logic.startInput(FieldOptions(incognito = true)) }

    @Test fun nothingIsLearnedButSuggestionsWork() {
        val t = incognito()
        t.logic.settings.autoCorrect = false
        t.type("zorpify zorpify zorpify hello world hello world ")
        assertFalse(t.history.isLearned("zorpify"))
        assertEquals(0, t.history.count("hello"))
        assertTrue(t.history.predictions("hello", 3).isEmpty())
        assertFalse(t.history.dirty)
        // the dictionary still suggests
        t.type("keyb")
        assertTrue(t.strip.toString(), t.strip.any { it.text.equals("keyboard", ignoreCase = true) })
    }

    @Test fun autocorrectStillWorks() {
        val t = incognito()
        t.type("so teh ")
        assertEquals("So the ", t.toString())
        // undoing it doesn't remember the word either
        t.type("\b")
        assertEquals("So teh ", t.toString())
        assertFalse(t.history.isProtected("teh"))
    }

    @Test fun pickingAWordLearnsNothing() {
        val t = incognito()
        t.type("zorpify")
        t.logic.onPick(t.strip.first { it.literal })
        assertFalse(t.history.isLearned("zorpify"))
        assertEquals(0, t.history.count("zorpify"))
    }

    @Test fun gesturesAreNotRecorded() {
        val t = incognito()
        t.logic.onGesture(listOf("hello", "jello"))
        t.type(" ")
        assertEquals(0, t.history.count("hello"))
    }

    @Test fun t9ChoicesAreNotRemembered() {
        val t = incognito()
        t.logic.t9 = T9(t.dict, t.history)
        for (d in "4355") t.logic.onT9Key(d)
        t.logic.onT9Next()
        t.type(" ")
        assertTrue(t.history.serialize().isEmpty())
    }

    @Test fun normalFieldsStillLearn() {
        val t = Typist("en")
        t.type("hello world ")
        assertEquals(1, t.history.count("hello"))
        assertEquals(listOf("world"), t.history.predictions("hello", 3))
    }

    @Test fun pasteInsertsVerbatim() {
        val t = Typist("en").type("see ")
        t.logic.onPaste("teh link")
        assertEquals("See teh link", t.toString())
        t.type(" ok")
        assertEquals("See teh link ok", t.toString())
        // pasting ends a word being typed without correcting it
        val t2 = Typist("en").type("teh")
        t2.logic.onPaste("!")
        assertEquals("Teh!", t2.toString())
    }

    @Test fun clipsAreJudgedByTheFieldThatIsStillFocused() {
        val ime = com.metrokeyboard.ime.MetroIME()
        val incognito = com.metrokeyboard.ime.MetroIME::class.java.getDeclaredField("incognito").apply { isAccessible = true }
        val info = EditorInfo().apply { inputType = text; imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
        ime.onStartInput(info, false)
        // hidden or not, a clip copied while the incognito field has the focus is not remembered
        assertTrue(incognito.getBoolean(ime))
        // once no field is focused, clips copied elsewhere are not that field's
        ime.onFinishInput()
        assertFalse(incognito.getBoolean(ime))
    }

    @Test fun clipboardHistoryIsNotBackedUp() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:fullBackupContent=\"@xml/backup_rules\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
        val excluded = Regex("""<exclude domain="file" path="clipboard.txt" />""")
        assertEquals(1, excluded.findAll(File("src/main/res/xml/backup_rules.xml").readText()).count())
        // cloud backup and device transfer
        assertEquals(2, excluded.findAll(File("src/main/res/xml/data_extraction_rules.xml").readText()).count())
    }
}
