package com.metrokeyboard

import com.metrokeyboard.engine.TranslateText
import org.junit.Assert.assertEquals
import org.junit.Test

class TranslateTextTest {
    private fun lang(s: String, fallback: String = "en") =
        TranslateText.languageOf(s, Fixtures.dict("tr"), Fixtures.dict("en"), fallback)

    @Test fun findsTheLanguageWhateverIsOnTheKeys() {
        for (s in listOf("yarın görüşürüz", "merhaba nasilsin", "bana ne zaman geleceksin", "tamam", "Ben eve geldim, sen neredesin?"))
            assertEquals(s, "tr", lang(s, "en"))
        for (s in listOf("see you tomorrow", "how are you", "I am at home, where are you?", "ok thanks", "can you send me the file"))
            assertEquals(s, "en", lang(s, "tr"))
        // nothing to go by: the keyboard's language
        assertEquals("tr", lang("xqzw 123", "tr"))
        assertEquals("en", lang("xqzw 123", "en"))
    }

    @Test fun blanksAroundALineAreKept() {
        assertEquals(Triple("  ", "a b", " "), TranslateText.split("  a b "))
        assertEquals(Triple(" ", "", ""), TranslateText.split(" "))
    }
}
