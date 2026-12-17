package com.metrokeyboard

import com.metrokeyboard.engine.FieldOptions
import com.metrokeyboard.engine.Shortcuts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ShortcutsTest {
    private val tr = Locale.forLanguageTag("tr-TR")
    private val en = Locale.US

    private fun shortcuts(vararg pairs: Pair<String, String>) = Shortcuts().apply { for ((t, p) in pairs) put(t, p) }

    private fun typist(lang: String = "en", options: FieldOptions = FieldOptions(), expand: Boolean = false, pairs: List<Pair<String, String>>) =
        Typist(lang).also {
            it.logic.shortcuts = shortcuts(*pairs.toTypedArray())
            it.logic.settings.expandShortcuts = expand
            it.logic.startInput(options)
        }

    // ---------------------------------------------------------------- matching and storage

    @Test fun matchingIgnoresCaseWithTurkishRules() {
        val s = shortcuts("brb" to "be right back", "İst" to "İstanbul", "ışk" to "ışık", "@@" to "halid@example.com")
        assertEquals("be right back", s.find("BRB", en)?.phrase)
        assertEquals("be right back", s.find("Brb", tr)?.phrase)
        // Turkish: İ/i and I/ı are separate letters
        assertEquals("İstanbul", s.find("ist", tr)?.phrase)
        assertEquals("İstanbul", s.find("İST", tr)?.phrase)
        assertEquals("ışık", s.find("IŞK", tr)?.phrase)
        assertNull(s.find("işk", tr))
        // a dotted capital typed with the English layout still finds it
        assertEquals("İstanbul", s.find("ist", en)?.phrase)
        assertEquals("halid@example.com", s.find("@@", en)?.phrase)
        assertNull(s.find("@", en))
        assertNull(s.find("brbx", en))
    }

    @Test fun oneEntryPerTriggerAndEditing() {
        val s = shortcuts("brb" to "be right back")
        assertTrue(s.put("BRB", "be right back!"))
        assertEquals(listOf(Shortcuts.Entry("BRB", "be right back!")), s.all())
        // renaming while editing keeps one entry
        assertTrue(s.put("brb2", "later", replacing = "BRB"))
        assertEquals(listOf(Shortcuts.Entry("brb2", "later")), s.all())
        assertFalse(s.put("two words", "x"))
        assertFalse(s.put("ok", "  "))
        s.remove("brb2")
        assertTrue(s.isEmpty())
    }

    @Test fun serializationRoundTripsTabsNewlinesAndBackslashes() {
        val s = shortcuts("adr" to "Kadıköy\n34710\tİstanbul", "bs" to "a\\b", "@@" to "halid@example.com")
        val text = s.serialize()
        assertEquals(3, text.lines().count { it.isNotEmpty() })
        val back = Shortcuts().apply { deserialize(text) }
        assertEquals(s.all(), back.all())
        assertFalse(back.dirty)
    }

    @Test fun sentenceCapitalCarriesOverButAddressesStayAsTheyAre() {
        val brb = Shortcuts.Entry("brb", "be right back")
        assertEquals("Be right back", Shortcuts.phraseFor(brb, "Brb", en))
        assertEquals("be right back", Shortcuts.phraseFor(brb, "brb", en))
        assertEquals("İyi akşamlar", Shortcuts.phraseFor(Shortcuts.Entry("iyk", "iyi akşamlar"), "Iyk", tr))
        assertEquals("halid@example.com", Shortcuts.phraseFor(Shortcuts.Entry("eml", "halid@example.com"), "Eml", en))
        assertEquals("www.example.com", Shortcuts.phraseFor(Shortcuts.Entry("web", "www.example.com"), "Web", en))
    }

    // ---------------------------------------------------------------- in the keyboard

    @Test fun phraseIsTheFirstChipAndTappingItReplacesTheTrigger() {
        val t = typist("en", pairs = listOf("brb" to "be right back"))
        t.type("ok brb")
        val chip = t.strip.first()
        assertTrue(chip.expansion)
        assertEquals("be right back", chip.text)
        t.logic.onPick(chip)
        assertEquals("Ok be right back ", t.toString())
        // punctuation attaches to a picked phrase like to a picked word
        t.type(".")
        assertEquals("Ok be right back. ", t.toString())
    }

    @Test fun sentenceStartCapitalisesThePhrase() {
        val t = typist("tr", pairs = listOf("nbr" to "naber"))
        t.type("nbr")
        assertEquals("Nbr", t.toString())
        assertEquals("Naber", t.strip.first().text)
        t.logic.onPick(t.strip.first())
        assertEquals("Naber ", t.toString())
    }

    @Test fun symbolTriggersWork() {
        val t = typist("en", pairs = listOf("@@" to "halid@example.com"))
        t.type("mail me at @@")
        assertEquals(listOf("halid@example.com"), t.strip.map { it.text })
        t.logic.onPick(t.strip.first())
        assertEquals("Mail me at halid@example.com ", t.toString())
        // part of a longer run: no
        val u = typist("en", pairs = listOf("@@" to "halid@example.com"))
        u.type("x@@")
        assertTrue(u.strip.none { it.expansion })
    }

    @Test fun worksInFieldsWithoutSuggestionsButNeverInPasswords() {
        val email = FieldOptions(suggestions = false, autoCorrect = false, autoCap = false, spaceAfterPick = false)
        val t = typist("en", email, pairs = listOf("@@" to "halid@example.com"))
        t.type("@@")
        assertEquals(listOf("halid@example.com"), t.strip.map { it.text })
        t.logic.onPick(t.strip.first())
        assertEquals("halid@example.com", t.toString())

        val password = FieldOptions(suggestions = false, autoCorrect = false, autoCap = false, incognito = true, shortcuts = false)
        val p = typist("en", password, expand = true, pairs = listOf("brb" to "be right back"))
        p.type("brb ")
        assertEquals("brb ", p.toString())
        assertTrue(p.strip.isEmpty())
    }

    @Test fun theWordAloneMatchesAfterPunctuation() {
        val t = typist("en", pairs = listOf("brb" to "be right back"))
        t.type("(brb")
        val chip = t.strip.first()
        assertTrue(chip.expansion)
        t.logic.onPick(chip)
        assertEquals("(be right back ", t.toString())
    }

    @Test fun nothingInsideAWord() {
        val t = typist("en", pairs = listOf("brb" to "be right back"))
        t.editor.text.append("brbx")
        t.editor.cursor = 3
        t.logic.onCursorMovedExternally()
        assertTrue(t.strip.none { it.expansion })
    }

    @Test fun automaticExpansionOnSpaceAndBackspaceUndoesIt() {
        val t = typist("en", expand = true, pairs = listOf("brb" to "be right back"))
        t.type("ok brb")
        assertTrue("the chip is what space inserts", t.strip.first().bold)
        assertTrue(t.strip.drop(1).none { it.bold })
        t.type(" ")
        assertEquals("Ok be right back ", t.toString())
        t.type("\b")
        assertEquals("Ok brb ", t.toString())
        // it was not taken for a refused correction
        assertFalse(t.history.isProtected("brb"))
        // a plain backspace afterwards deletes normally
        t.type("\b")
        assertEquals("Ok brb", t.toString())
    }

    @Test fun offByDefaultSpaceKeepsTheTriggerAndDoesNotCorrectIt() {
        // "teh" is normally corrected to "the"
        assertEquals("So the ", Typist("en").type("so teh ").toString())
        val t = typist("en", pairs = listOf("teh" to "the end"))
        t.type("so teh")
        assertTrue(t.strip.first().expansion)
        assertTrue(t.strip.none { it.bold && !it.expansion && it.text == "the" })
        t.type(" ")
        assertEquals("So teh ", t.toString())
    }

    @Test fun usedInIncognitoFieldsWithoutRecordingAnything() {
        val t = typist("en", FieldOptions(incognito = true), expand = true, pairs = listOf("brb" to "be right back"))
        t.type("ok brb bye ")
        assertEquals("Ok be right back bye ", t.toString())
        assertFalse(t.history.dirty)
        assertEquals(1, t.logic.shortcuts!!.size())
    }
}
