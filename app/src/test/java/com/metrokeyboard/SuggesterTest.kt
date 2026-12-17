package com.metrokeyboard

import com.metrokeyboard.engine.UserHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggesterTest {
    private val en = Fixtures.suggester("en")
    private val tr = Fixtures.suggester("tr")

    private fun corr(s: com.metrokeyboard.engine.Suggester, w: String) = s.suggest(w).autoCorrection

    @Test fun dictionariesLoad() {
        assertTrue(Fixtures.dict("en").size > 40_000)
        assertTrue(Fixtures.dict("tr").size > 40_000)
        assertTrue(Fixtures.dict("en").contains("the"))
        assertTrue(Fixtures.dict("tr").contains("günaydın"))
    }

    @Test fun englishTypos() {
        val cases = mapOf(
            "teh" to "the", "becuase" to "because", "recieve" to "receive", "thier" to "their",
            "wierd" to "weird", "dont" to "don't", "im" to "I'm", "cant" to "can't", "helo" to "hello",
            "freind" to "friend", "tommorow" to "tomorrow", "beleive" to "believe", "untill" to "until",
            "wiht" to "with", "abotu" to "about", "realy" to "really", "goign" to "going", "jsut" to "just",
            "probaly" to "probably", "definately" to "definitely", "thsi" to "this", "yuo" to "you",
            "whta" to "what", "srue" to "sure", "eveyr" to "every", "peopel" to "people",
            // neighbouring-key slips
            "hwllo" to "hello", "thw" to "the", "gpod" to "good", "nesr" to "near",
            "ypu" to "you", "liek" to "like", "knwo" to "know", "wnat" to "want",
        )
        val failures = cases.filter { (typo, want) -> corr(en, typo) != want }
            .map { (typo, want) -> "$typo -> ${corr(en, typo)} (want $want) ${en.suggest(typo).candidates.take(4)}" }
        assertTrue("failures:\n" + failures.joinToString("\n"), failures.size <= 2)
    }

    @Test fun validWordsAreLeftAlone() {
        for (w in listOf("the", "form", "from", "fun", "of", "on", "in", "is", "it", "were", "where", "went", "want", "there", "their", "hello", "keyboard", "phone", "ill"))
            assertNull("$w was corrected to ${corr(en, w)}", corr(en, w))
        for (w in listOf("bir", "su", "şu", "ve", "ben", "sen", "evet", "hayır", "kalem", "telefon", "klavye", "bugün"))
            assertNull("$w was corrected to ${corr(tr, w)}", corr(tr, w))
    }

    @Test fun englishLoneICapitalised() {
        assertEquals("I", corr(en, "i"))
        assertEquals("I'm", corr(en, "im"))
        assertEquals("I'll", en.suggest("i'll").autoCorrection)
    }

    @Test fun turkishMissingAccents() {
        val cases = mapOf(
            "gunaydin" to "günaydın", "tesekkur" to "teşekkür", "nasilsin" to "nasılsın", "cok" to "çok",
            "guzel" to "güzel", "simdi" to "şimdi", "degil" to "değil", "icin" to "için", "soyle" to "söyle",
            "gorusuruz" to "görüşürüz", "ogretmen" to "öğretmen", "cunku" to "çünkü", "musun" to "musun",
            "tamam" to "tamam", "merhab" to "merhaba", "arkadas" to "arkadaş", "konusmak" to "konuşmak",
        )
        val failures = cases.filter { (typo, want) -> (corr(tr, typo) ?: typo) != want }
            .map { (typo, want) -> "$typo -> ${corr(tr, typo)} (want $want) ${tr.suggest(typo).candidates.take(4)}" }
        assertTrue("failures:\n" + failures.joinToString("\n"), failures.size <= 1)
    }

    @Test fun casePreserved() {
        assertEquals("The", corr(en, "Teh"))
        assertEquals("THE", corr(en, "TEH"))
        assertEquals("Günaydın", corr(tr, "Gunaydin"))
        assertEquals("GÜNAYDIN", corr(tr, "GUNAYDIN"))
        assertEquals("İçin", corr(tr, "İcin"))
    }

    @Test fun completionsOffered() {
        val c = en.suggest("keyb").candidates
        assertTrue(c.toString(), c.any { it == "keyboard" })
        val t = tr.suggest("teşek").candidates
        assertTrue(t.toString(), t.any { it.startsWith("teşekkür") })
        // no autocorrect to long completions
        assertNull(en.suggest("keyb").autoCorrection)
    }

    @Test fun stripOrderCorrectionFirstThenLiteral() {
        val r = en.suggest("teh")
        assertEquals("the", r.candidates[0])
        assertEquals("teh", r.candidates[1])
    }

    @Test fun learnedWordsAreSuggestedAndNotCorrected() {
        val h = UserHistory()
        val d = Fixtures.freshDict("en")
        val s = Fixtures.suggester("en", h, d)
        assertTrue(s.suggest("claudeish").autoCorrection != "claudeish")
        h.learn("claudeish"); d.addUserWord("claudeish")
        assertNull(s.suggest("claudeish").autoCorrection)
        assertTrue(s.suggest("claudei").candidates.contains("claudeish"))
    }

    @Test fun protectedWordsAreNotCorrectedAgain() {
        val h = UserHistory()
        val s = Fixtures.suggester("en", h)
        assertEquals("the", s.suggest("teh").autoCorrection)
        h.protect("teh")
        assertNull(s.suggest("teh").autoCorrection)
    }

    @Test fun speedIsInteractive() {
        val words = listOf("becuase", "tommorow", "definately", "gunaydin", "keyboard", "a", "th")
        repeat(3) { en.suggest("warm"); tr.suggest("isinma") }
        val t0 = System.nanoTime()
        repeat(20) { for (w in words) en.suggest(w); tr.suggest("gorusuruz") }
        val perCall = (System.nanoTime() - t0) / 1e6 / (20 * (words.size + 1))
        assertTrue("too slow: $perCall ms", perCall < 25.0)
    }

    @Test fun nonLettersAreNotCorrected() {
        assertNull(en.suggest("abc123").autoCorrection)
        assertNull(en.suggest("2nd").autoCorrection)
    }

    @Test fun halfTypedWordsAreNotTurnedIntoOtherWords() {
        // stopping in the middle of a common word must not commit a different short word on space
        for (w in listOf("merh", "teşe", "güna", "söy", "şim"))
            assertNull("$w -> ${corr(tr, w)}", corr(tr, w))
        for (w in listOf("yest", "wou", "gove", "tomo", "peo", "beli"))
            assertNull("$w -> ${corr(en, w)}", corr(en, w))
        // a word missing only its last letter is still completed
        assertEquals("nasıl", corr(tr, "nası"))
        assertEquals("değil", corr(tr, "deği"))
    }

    @Test fun oneSpellingPerWordInTheBar() {
        val c = tr.suggest("nas").candidates.map { it.lowercase() }
        assertTrue(c.toString(), "nasıl" in c && "nasil" !in c)
        // but the typed word's own accented spelling is always offered
        assertTrue(tr.suggest("cok").candidates.map { it.lowercase() }.contains("çok"))
    }

    @Test fun subtitleFragmentsAreNotWords() {
        for (w in listOf("nasıi", "değii", "bukadar", "nası")) assertTrue(w, !Fixtures.dict("tr").contains(w))
        for (w in listOf("tomo", "beca", "abou")) assertTrue(w, !Fixtures.dict("en").contains(w))
    }
}
