package com.metrokeyboard

import com.metrokeyboard.engine.PersonalData
import com.metrokeyboard.engine.Shortcuts
import com.metrokeyboard.engine.T9
import com.metrokeyboard.engine.UserHistory
import com.metrokeyboard.ime.Engines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalDictionaryTest {

    private fun learnedTypist(): Typist {
        val t = Typist("en")
        t.logic.settings.autoCorrect = false
        t.type("zorpify zorpify hello zorpify ")
        assertTrue(t.history.isLearned("zorpify"))
        assertTrue(t.dict.contains("zorpify"))
        return t
    }

    @Test fun deletingAWordRemovesItFromSuggestionsPairsAndT9() {
        val t = learnedTypist()
        val b = Engines.Bundle(t.dict, t.history)
        val t9 = T9(t.dict, t.history)
        val keys = t9.digitsOf("zorpify")!!
        assertTrue(t9.lookup(keys).exact.contains("zorpify"))
        assertTrue(t.logic.suggester!!.suggest("zorp").candidates.contains("zorpify"))
        assertEquals(listOf("zorpify"), t.history.predictions("hello", 3))

        Engines.forgetWord(b, "zorpify")

        assertFalse(t.history.isLearned("zorpify"))
        assertFalse(t.dict.contains("zorpify"))
        assertEquals(0, t.history.count("zorpify"))
        assertTrue(t.history.predictions("hello", 3).isEmpty())
        assertTrue(t.history.predictions("zorpify", 3).isEmpty())
        assertFalse(t.logic.suggester!!.suggest("zorp").candidates.any { it.equals("zorpify", ignoreCase = true) })
        assertFalse(t9.lookup(keys).exact.contains("zorpify"))
        assertFalse("serialized history still mentions it", t.history.serialize().contains("zorpify"))
        // typing the next word doesn't bring it back as a prediction either
        t.type("hello ")
        assertFalse(t.strip.any { it.text == "zorpify" })
    }

    @Test fun addingByHandAndAddingBack() {
        val t = learnedTypist()
        val b = Engines.Bundle(t.dict, t.history)
        Engines.forgetWord(b, "zorpify")
        assertTrue(Engines.addWord(b, "zorpify"))
        assertFalse(Engines.addWord(b, "zorpify"))
        assertTrue(t.dict.contains("zorpify"))
        assertTrue(t.logic.suggester!!.suggest("zorp").candidates.contains("zorpify"))
        val t9 = T9(t.dict, t.history)
        assertTrue(t9.lookup(t9.digitsOf("zorpify")!!).exact.contains("zorpify"))

        // Turkish, added by hand: suggested and never corrected
        val tr = Typist("tr")
        Engines.addWord(Engines.Bundle(tr.dict, tr.history), "kankiş")
        assertTrue(tr.logic.suggester!!.suggest("kanki").candidates.contains("kankiş"))
        assertNull(tr.logic.suggester!!.suggest("kankiş").autoCorrection)
    }

    @Test fun wordsOfTheWordListStayInTheDictionary() {
        val t = Typist("en").type("hello world hello ")
        val b = Engines.Bundle(t.dict, t.history)
        t.history.learn("hello")
        Engines.forgetWord(b, "hello")
        assertFalse(t.history.isLearned("hello"))
        assertEquals(0, t.history.count("hello"))
        assertTrue(t.history.predictions("hello", 3).isEmpty())
        assertTrue(t.dict.contains("hello"))
        assertFalse(t.dict.removeUserWord("hello"))
    }

    @Test fun forgetAlsoDropsT9ChoicesAndProtection() {
        val h = UserHistory()
        h.setT9Choice("4663", "home")
        h.setT9Choice("843", "the")
        h.protect("home")
        h.recordWord("home", "go")
        h.recordWord("sweet", "home")
        h.forget("home")
        assertNull(h.t9Choice("4663"))
        assertEquals("the", h.t9Choice("843"))
        assertFalse(h.isProtected("home"))
        assertTrue(h.predictions("go", 3).isEmpty())
        assertTrue(h.predictions("home", 3).isEmpty())
        assertEquals(1, h.count("sweet"))
        val back = UserHistory().apply { deserialize(h.serialize()) }
        assertFalse(back.serialize().contains("home"))
    }

    // ---------------------------------------------------------------- export / import file

    @Test fun exportFormatRoundTrips() {
        val content = PersonalData.Content(
            words = linkedMapOf("en" to listOf("zorpify", "don't"), "tr" to listOf("kankiş", "ığdır")),
            shortcuts = listOf(
                Shortcuts.Entry("brb", "be right back"),
                Shortcuts.Entry("@@", "halid@example.com"),
                Shortcuts.Entry("adr", "Kadıköy\n34710\tİstanbul \\ TR"),
            ),
        )
        val text = PersonalData.write(content)
        assertTrue(text.startsWith(PersonalData.HEADER))
        assertTrue(text.contains("[words tr]\nkankiş\nığdır\n"))
        assertTrue(text.contains("brb\tbe right back\n"))
        assertEquals(content, PersonalData.read(text))
    }

    @Test fun importIsForgivingAboutHandEditedFiles() {
        val text = "﻿stray line before any section\r\n" +
            "# a comment\r\n" +
            "[Words EN]\r\n" +
            "  zorpify  \r\n" +
            "two words\r\n" +
            "\r\n" +
            "[something else]\n" +
            "ignored\n" +
            "[shortcuts]\n" +
            "brb\tbe right back\r\n" +
            "no tab here\n" +
            "two words\tnot a trigger\n" +
            "\tno trigger\n" +
            "[words tr]\n" +
            "kanka\n"
        val c = PersonalData.read(text)
        assertEquals(mapOf("en" to listOf("zorpify"), "tr" to listOf("kanka")), c.words)
        assertEquals(listOf(Shortcuts.Entry("brb", "be right back")), c.shortcuts)
        assertEquals(PersonalData.Content(emptyMap(), emptyList()), PersonalData.read(""))
    }

    @Test fun usableWords() {
        assertTrue(PersonalData.isUsableWord("kankiş"))
        assertTrue(PersonalData.isUsableWord("don't"))
        assertTrue(PersonalData.isUsableWord("covid19"))
        assertFalse(PersonalData.isUsableWord(""))
        assertFalse(PersonalData.isUsableWord("two words"))
        assertFalse(PersonalData.isUsableWord("1234"))
        assertFalse(PersonalData.isUsableWord("@@"))
        assertFalse(PersonalData.isUsableWord("a".repeat(49)))
    }

    @Test fun addingAWordDoesNotDisturbASearchGoingOn() {
        // the settings add (or import) words while the suggestion thread walks these lists
        val d = Fixtures.freshDict("en")
        val byLength = d.idsOfLength(7)
        val byEnds = d.idsWithEnds('z', 'y')
        var n = 0
        for (id in byLength) if (n++ == 0) d.addUserWord("zorpify")
        for (id in byEnds) d.addUserWord("zappity")
        assertTrue(d.idsOfLength(7).any { d.wordAt(it) == "zorpify" })
        assertTrue(d.idsWithEnds('z', 'y').any { d.wordAt(it) == "zappity" })
    }
}
