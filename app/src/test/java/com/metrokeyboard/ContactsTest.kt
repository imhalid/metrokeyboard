package com.metrokeyboard

import com.metrokeyboard.engine.Contact
import com.metrokeyboard.engine.ContactBook
import com.metrokeyboard.engine.FieldOptions
import com.metrokeyboard.engine.OtpCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsTest {
    private val book = ContactBook().apply {
        replace(listOf(
            Contact("Ali Veli", "0555 111 22 33"),
            Contact("Şükrü Öztürk", "+90 532 444 55 66"),
            Contact("Alper Kaya", "0505 777 88 99", starred = true),
            Contact("Mehmet Ali", "0544 000 11 22"),
            Contact("Ali Veli", "05551112233"),          // the same number again, written another way
            Contact("Halil", "0533 999 99 99"),
        ))
    }

    private fun typist(options: FieldOptions = FieldOptions(mentions = true), contacts: ContactBook? = book) =
        Typist("tr").also {
            it.logic.contacts = contacts
            it.logic.startInput(options)
        }

    // ---------------------------------------------------------------- matching

    @Test fun findsByNameStartThenWordStartThenAnywhereStarredFirst() {
        assertEquals(listOf("Alper Kaya", "Ali Veli", "Mehmet Ali", "Halil"), book.find("al").map { it.name })
        // Turkish letters and case are folded both ways
        assertEquals(listOf("Şükrü Öztürk"), book.find("sukru").map { it.name })
        assertEquals(listOf("Şükrü Öztürk"), book.find("ÖZT").map { it.name })
        assertTrue(book.find("zzz").isEmpty())
    }

    @Test fun sameNameAndNumberIsListedOnce() {
        assertEquals(1, book.find("ali v").size)
    }

    @Test fun anEmptyQueryListsStarredContactsFirst() {
        assertEquals("Alper Kaya", book.find("").first().name)
        assertEquals(3, book.find("", limit = 3).size)
    }

    // ---------------------------------------------------------------- in the keyboard

    @Test fun atAndANameOffersContactsAndPickingInsertsNameAndNumber() {
        val t = typist()
        t.type("ara @ali")
        assertEquals(listOf("Ali Veli", "Mehmet Ali", "Halil"), t.strip.map { it.contact?.name })
        assertEquals("Ali Veli · 0555 111 22 33", t.strip.first().text)
        t.logic.onPick(t.strip.first())
        assertEquals("Ara Ali Veli (0555 111 22 33) ", t.toString())
        // the bar goes back to words
        assertTrue(t.strip.none { it.contact != null })
    }

    @Test fun atAloneListsContacts() {
        val t = typist()
        t.type("@")
        assertEquals("Alper Kaya", t.strip.first().contact?.name)
        t.logic.onPick(t.strip.first())
        assertEquals("Alper Kaya (0505 777 88 99) ", t.toString())
    }

    @Test fun theNameAfterAtIsNotAutocorrected() {
        val t = typist()
        t.type("@alpr ")
        assertEquals("@alpr ", t.toString())
    }

    @Test fun noMatchFallsBackToWords() {
        val t = typist()
        t.type("@zzz")
        assertTrue(t.strip.none { it.contact != null })
    }

    @Test fun anAtInsideAWordIsAnAddressNotAMention() {
        val t = typist()
        t.type("ali@ali")
        assertTrue(t.strip.none { it.contact != null })
    }

    @Test fun onlyWhereTheFieldAllowsItAndContactsAreThere() {
        typist(options = FieldOptions(mentions = false)).type("@ali").also { t -> assertTrue(t.strip.none { it.contact != null }) }
        typist(contacts = null).type("@ali").also { t -> assertTrue(t.strip.none { it.contact != null }) }
    }

    @Test fun worksInFieldsWithoutSuggestions() {
        val t = typist(options = FieldOptions(suggestions = false, autoCorrect = false, mentions = true))
        t.type("@meh")
        assertEquals(listOf("Mehmet Ali"), t.strip.map { it.contact?.name })
        t.logic.onPick(t.strip.first())
        assertEquals("Mehmet Ali (0544 000 11 22) ", t.toString())
    }

    // ---------------------------------------------------------------- SMS codes

    @Test fun findsTheCodeInTypicalMessages() {
        assertEquals("482913", OtpCodes.extract("Doğrulama kodunuz: 482913. Kimseyle paylaşmayınız."))
        assertEquals("4829", OtpCodes.extract("Your verification code is 4829"))
        assertEquals("482913", OtpCodes.extract("G-482913 is your Google verification code."))
        assertEquals("482913", OtpCodes.extract("Code: 482 913"))
        assertEquals("123456", OtpCodes.extract("Tek kullanımlık şifreniz 123456 olup 3 dk geçerlidir. Tutar: 250,00 TL"))
        // the code, not the amount or the card digits
        assertEquals("739201", OtpCodes.extract("1.250 TL tutarındaki işleminiz için onay kodu 739201. Kart no **** 4417"))
    }

    @Test fun noCodeWithoutAKeywordOrInAmountsDatesAndPhoneNumbers() {
        assertNull(OtpCodes.extract("Yarın 14:30'da görüşelim, adres 1234. sokak"))
        assertNull(OtpCodes.extract("Kargo takip kodu bilgisi: 12.05.2025 tarihinde teslim edildi"))
        assertNull(OtpCodes.extract("Onay için 1500 TL ödeme alındı"))
        assertNull(OtpCodes.extract("Bizi arayın: 0850 222 33 44 kod sorunları için"))
    }
}
