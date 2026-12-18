package com.metrokeyboard

import com.metrokeyboard.engine.FieldOptions
import com.metrokeyboard.engine.SuggestResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Typing every chosen language at once: both dictionaries are looked up and the bars are merged. */
class BothLanguagesTest {

    /** the keyboard shows [main]'s keys, with [other] suggested beside it */
    private fun bilingual(main: String, other: String) = Typist(main).also {
        it.logic.extraSuggesters = listOf(Fixtures.suggester(other))
        it.logic.startInput(FieldOptions())
    }

    // ---------------------------------------------------------------- merging the bars

    private fun result(
        typed: String, isWord: Boolean, correction: String?, candidates: List<String>, ranks: List<Float>,
    ) = SuggestResult(typed, isWord, correction, candidates, ranks)

    @Test fun aPlainWordOfOneLanguageIsNeverCorrectedIntoTheOther() {
        val tr = result("cok", false, "çok", listOf("çok", "cok"), listOf(0.9f, 0.1f))
        val en = result("cok", true, null, listOf("cok"), listOf(0.5f))
        val m = SuggestResult.merge(listOf(tr, en), 8)
        assertNull(m.autoCorrection)
        assertTrue(m.typedIsWord)
        assertEquals("cok", m.candidates.first())
    }

    @Test fun theLanguageThatKnowsTheWordMayStillCorrectIt() {
        val tr = result("cok", true, "çok", listOf("çok", "cok"), listOf(0.9f, 0.2f))
        val en = result("cok", false, "sock", listOf("sock", "cok"), listOf(0.8f, 0.0f))
        val m = SuggestResult.merge(listOf(tr, en), 8)
        assertEquals("çok", m.autoCorrection)
        assertEquals(listOf("çok", "cok"), m.candidates.take(2))
    }

    @Test fun withNeitherKnowingItTheBetterRankedCorrectionWins() {
        val a = result("naber", false, "haber", listOf("haber", "naber"), listOf(0.45f, 0f))
        val b = result("naber", false, "number", listOf("number", "naber"), listOf(0.80f, 0f))
        assertEquals("number", SuggestResult.merge(listOf(a, b), 8).autoCorrection)
        assertEquals("number", SuggestResult.merge(listOf(b, a), 8).autoCorrection)
    }

    @Test fun candidatesOfBothLanguagesAreOrderedByRank() {
        val a = result("pro", false, null, listOf("pro", "problem"), listOf(0f, 0.4f))
        val b = result("pro", false, null, listOf("pro", "program", "process"), listOf(0f, 0.9f, 0.6f))
        val m = SuggestResult.merge(listOf(a, b), 8)
        assertEquals("pro", m.candidates.first())
        assertEquals(listOf("program", "process", "problem"), m.candidates.drop(1))
    }

    @Test fun oneLanguageComesThroughUnchanged() {
        val only = result("pro", false, null, listOf("pro", "problem"), listOf(0f, 0.4f))
        assertEquals(only, SuggestResult.merge(listOf(only), 8))
    }

    @Test fun theMergedBarKeepsToTheLimit() {
        val a = result("a", false, null, listOf("a", "ab", "ac", "ad"), listOf(0f, 0.4f, 0.3f, 0.2f))
        val b = result("a", false, null, listOf("a", "ax", "ay", "az"), listOf(0f, 0.9f, 0.8f, 0.7f))
        assertEquals(3, SuggestResult.merge(listOf(a, b), 3).candidates.size)
    }

    // ---------------------------------------------------------------- in the keyboard

    @Test fun englishWordsAreOfferedWhileTypingOnTheTurkishKeyboard() {
        // (at the start of a sentence the bar shows them capitalised)
        val t = bilingual("tr", "en")
        t.type("downlo")
        assertTrue("no english completion in ${t.strip.map { it.text }}", t.strip.any { it.text.equals("download", true) })
        // and Turkish still works on the same keys
        val u = bilingual("tr", "en")
        u.type("merha")
        assertTrue("no turkish completion in ${u.strip.map { it.text }}", u.strip.any { it.text.equals("merhaba", true) })
    }

    @Test fun turkishIsStillCorrectedWithEnglishBeside() {
        assertEquals("Çok ", bilingual("tr", "en").type("cok ").toString())
    }

    @Test fun anEnglishWordSurvivesSpaceOnTheTurkishKeyboard() {
        assertEquals("Download ", bilingual("tr", "en").type("download ").toString())
        assertEquals("Keyboard ", bilingual("tr", "en").type("keyboard ").toString())
    }

    @Test fun oneLanguageAloneBehavesExactlyAsBefore() {
        val alone = Typist("tr").type("cok ").toString()
        assertEquals(alone, bilingual("tr", "en").type("cok ").toString())
    }
}
