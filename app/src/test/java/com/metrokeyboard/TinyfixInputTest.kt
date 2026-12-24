package com.metrokeyboard

import com.metrokeyboard.tinyfix.TinyfixTestData

import com.metrokeyboard.engine.FieldOptions
import com.metrokeyboard.engine.InputLogic
import com.metrokeyboard.engine.Shortcuts
import com.metrokeyboard.engine.Tinyfix
import com.metrokeyboard.engine.tinyfix.TinyfixAssets
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch

/** Turkish typing with tinyfix wired into the typing logic (the per-word check, undo, the sentence pass). */
class TinyfixInputTest {
    companion object {
        private val dir = File("src/main/assets/tinyfix")

        val tinyfix: Tinyfix by lazy {
            Tinyfix.load(
                TinyfixAssets.mapFile(File(TinyfixTestData.modelDir, "lexicon.bin")),
                TinyfixAssets.mapFile(File(TinyfixTestData.modelDir, "morph.bin")),
                File(TinyfixTestData.modelDir, "known.tsv").readText(),
            )
        }
    }

    /** words the tests made tinyfix ignore don't leak into other tests */
    @After fun forget() = tinyfix.clearIgnored()

    private fun typist(options: FieldOptions = FieldOptions(), editor: FakeEditor = FakeEditor()) =
        Typist("tr", editor).also {
            it.logic.tinyfix = tinyfix
            it.logic.startInput(options)
        }

    /** a worker that runs only when the test says so; suggestions and posts stay synchronous */
    private class ManualWorker : InputLogic.Background {
        val queued = ArrayList<() -> Unit>()
        override fun run(task: () -> Unit) = task()
        override fun post(task: () -> Unit) = task()
        override fun runSlow(task: () -> Unit) { queued += task }
        fun runAll() { while (queued.isNotEmpty()) queued.removeAt(0)() }
    }

    @Test fun validRareInflectionIsNotCorrected() {
        // the dictionary alone doesn't know it, but only the ending differs from a word it knows: left as typed
        assertEquals(null, Fixtures.suggester("tr").suggest("düşünebilirdiniz").autoCorrection)
        assertEquals("Bunu düşünebilirdiniz ", Typist("tr").type("bunu düşünebilirdiniz ").toString())
        // the morphology knows it: and the typing goes on the same with tinyfix
        val t = typist().type("bunu düşünebilirdiniz ")
        assertEquals("Bunu düşünebilirdiniz ", t.toString())
        // the bar shows it as a word (bold, nothing to learn), and typing it again doesn't learn it
        t.type("düşünebilirdiniz")
        assertTrue(t.strip.toString(), t.strip.none { it.literal })
        assertEquals("düşünebilirdiniz", t.strip.first { it.bold }.text)
        t.type(" düşünebilirdiniz ")
        assertFalse(t.history.isLearned("düşünebilirdiniz"))
    }

    @Test fun deDaJoinReachesIntoCommittedText() {
        // "masa " was already committed when "da" was typed: both become "masada"
        assertEquals("Kitabı masada ", typist().type("kitabı masa da ").toString())
        assertEquals("Hiçbir ", typist().type("hiç bir ").toString())
    }

    @Test fun apostropheForNames() {
        assertEquals("Ankara'ya ", typist().type("ankaraya ").toString())
        assertEquals("Yarın Ankara'ya gideceğim", typist().type("yarın ankaraya gideceğim").toString())
        // without the sentence rules a lowercase name is left as typed
        val t = typist()
        t.logic.settings.sentenceRules = false
        assertEquals("Yarın ankaraya ", t.type("yarın ankaraya ").toString())
        // question particle typed together
        assertEquals("Geliyor musun?", typist().type("geliyormusun?").toString())
    }

    @Test fun undoRestoresBothWordsAndIgnoresThem() {
        val t = typist().type("hiç bir ")
        assertEquals("Hiçbir ", t.toString())
        t.type("\b")
        assertEquals("Hiç bir ", t.toString())
        // remembered for the next start and ignored by tinyfix (not only in this field)
        assertTrue(t.history.isProtected("hiç bir"))
        t.type("şey. hiç bir ")
        assertEquals("Hiç bir şey. Hiç bir ", t.toString())
        assertEquals("Hiç bir ", typist().type("hiç bir ").toString())
    }

    @Test fun sentencePassFixesWithBothSides() {
        // a sentence end runs it
        assertEquals("Ben de geldim.", typist().type("bende geldim.").toString())
        // "bende" alone is a word; "geldim" after it makes it "ben de"
        val t = typist().type("bende geldim ")
        assertEquals("Bende geldim ", t.toString())
        t.logic.onTypingPause()
        assertEquals("Ben de geldim ", t.toString())
        // backspace right after undoes the pass, and it isn't done again
        t.type("\b")
        assertEquals("Bende geldim ", t.toString())
        t.logic.onTypingPause()
        assertEquals("Bende geldim ", t.toString())
    }

    @Test fun sentencePassAppliesOnlyToUnchangedText() {
        val editor = FakeEditor()
        val t = typist(editor = editor)
        val worker = ManualWorker()
        t.logic.background = worker
        t.type("bende geldim ")
        t.logic.onTypingPause()
        assertEquals(1, worker.queued.size)
        // the text changes before the worker is done: nothing is applied
        editor.text.replace(0, 5, "Biz de")
        editor.cursor = editor.text.length
        worker.runAll()
        assertEquals("Biz de geldim ", t.toString())

        // typing on meanwhile: applied once the word being typed is finished, not inside it
        val t2 = typist().also { it.logic.background = worker }
        t2.type("bende geldim ")
        t2.logic.onTypingPause()
        t2.type("ama")
        worker.runAll()
        assertEquals("Bende geldim ama", t2.toString())
        t2.type(" ")
        assertEquals("Ben de geldim ama ", t2.toString())
        // backspace then deletes the space as usual (only an immediate pass is undoable)
        t2.type("\b")
        assertEquals("Ben de geldim ama", t2.toString())
    }

    @Test fun shortcutTriggerIsLeftAlone() {
        val t = typist()
        t.logic.shortcuts = Shortcuts().apply { put("cok", "Çok teşekkür ederim") }
        t.type("cok ")
        assertEquals("Cok ", t.toString())
        t.type("güzel.")
        assertEquals("Cok güzel.", t.toString())
        // without the shortcut it is a word without its Turkish letters
        assertEquals("Çok güzel.", typist().type("cok güzel.").toString())
    }

    @Test fun addressesAndCodeAreLeftAlone() {
        val t = typist()
        t.type("adresim ")
        t.logic.onPaste("www.ornek.com.tr")
        t.type(" ve mailim ")
        t.logic.onPaste("ali@ornek.com")
        t.type(" bende geldim ")
        t.logic.onTypingPause()
        assertEquals("Adresim www.ornek.com.tr ve mailim ali@ornek.com ben de geldim ", t.toString())
        assertTrue(Tinyfix.isCodeLike("www.ornek.com"))
        assertTrue(Tinyfix.isCodeLike("ali@ornek"))
        assertTrue(Tinyfix.isCodeLike("`kod`"))
        assertFalse(Tinyfix.isCodeLike("Ankara'ya"))
        assertFalse(Tinyfix.isCodeLike("geldim."))
    }

    @Test fun passwordFieldsAreNotCorrected() {
        val password = FieldOptions(suggestions = false, autoCorrect = false, autoCap = false, incognito = true, shortcuts = false)
        val t = typist(password).type("hiç bir cok ")
        t.logic.onTypingPause()
        assertEquals("hiç bir cok ", t.toString())
    }

    @Test fun incognitoCorrectsButLearnsNothing() {
        val t = typist(FieldOptions(incognito = true)).type("hiç bir ")
        assertEquals("Hiçbir ", t.toString())
        t.type("\b")
        assertEquals("Hiç bir ", t.toString())
        assertFalse(t.history.isProtected("hiç bir"))
        assertFalse(t.history.dirty)
        // left alone for the rest of this field...
        t.type("şey. hiç bir ")
        assertEquals("Hiç bir şey. Hiç bir ", t.toString())
        // ...but tinyfix didn't learn it
        assertEquals("Hiçbir ", typist().type("hiç bir ").toString())
        // a valid word typed again and again is not learned either
        val t2 = typist(FieldOptions(incognito = true)).type("düşünebilirdiniz düşünebilirdiniz düşünebilirdiniz ")
        assertFalse(t2.history.isLearned("düşünebilirdiniz"))
        assertEquals(0, t2.history.count("düşünebilirdiniz"))
    }

    @Test fun unknownWordGetsTinyfixSuggestions() {
        val t = typist()
        t.logic.settings.autoCorrect = false
        t.type("gelcem")
        // tinyfix flags it and ranks Turkish words for it, after the dictionary's first candidate
        val flagged = tinyfix.wordResult("gelcem", 0, true, flags = true)!!.suggestions
        assertTrue(flagged.toString(), flagged.size >= 3)
        assertEquals(flagged.take(3).map { it.replaceFirstChar { c -> c.uppercaseChar() } }, t.strip.drop(1).take(3).map { it.text })
    }

    @Test fun dictatedPhraseGetsTurkishRules() {
        assertEquals("yarın Ankara'ya gideceğim", tinyfix.fixPhrase("", "yarın ankaraya gideceğim", true))
        assertEquals(" kitabı okudun mu", tinyfix.fixPhrase("Bugün", " kitabı okudunmu", true))
        // the first word's capital is the keyboard's business
        assertEquals("herkes geliyor mu", tinyfix.fixPhrase("", "herkez geliyormu", true))
    }

    @Test fun sentencePassLeavesTextThatWasNotTyped() {
        // a field that already has text: tapping at its end and pausing changes nothing
        val editor = FakeEditor().apply { text.append("Dün ankaraya gittim herkez oradaydı"); cursor = text.length }
        val t = typist(editor = editor)
        t.logic.onCursorMovedExternally()
        t.logic.onTypingPause()
        assertEquals("Dün ankaraya gittim herkez oradaydı", t.toString())
        // what is typed after it is checked, the text before it still is not
        t.type(". bende geldim ")
        t.logic.onTypingPause()
        assertEquals("Dün ankaraya gittim herkez oradaydı. Ben de geldim ", t.toString())
        // pasted text stays as it is, also at the next pause
        val t2 = typist()
        t2.logic.onPaste("bende geldim")
        t2.logic.onTypingPause()
        assertEquals("bende geldim", t2.toString())
        t2.type(" ")
        t2.logic.onTypingPause()
        assertEquals("bende geldim ", t2.toString())
        // typed in front of a word (the cursor is inside the text): no pass
        val e3 = FakeEditor().apply { text.append("x"); cursor = 0 }
        val t3 = typist(editor = e3).type("bende geldim ")
        t3.logic.onTypingPause()
        assertEquals("Bende geldim x", t3.toString())
    }

    @Test fun fixInsideTheWordKeepsTheWordsFront() {
        assertEquals("Bugün ali'yle'yedi ", typist().type("bugün ali'yle'ydi ").toString())
        val t = typist().type("rock'n'herkez ")
        assertEquals("Rock'n'herkes ", t.toString())
        // undo gives back the whole word as typed
        t.type("\b")
        assertEquals("Rock'n'herkez ", t.toString())
    }

    @Test fun dictationComposingIsNotTouchedByASentencePass() {
        val editor = FakeEditor()
        val t = typist(editor = editor)
        val worker = ManualWorker()
        t.logic.background = worker
        // a dictated phrase was committed (by the IME, not the logic): the pass checks it
        editor.commit("bende geldim")
        t.logic.onDictated("bende geldim")
        t.logic.onTypingPause()
        assertEquals(1, worker.queued.size)
        // the next utterance is composing before the pass is back: it is dropped
        t.logic.onExternalComposing()
        editor.setComposing(" ve sonra")
        worker.runAll()
        t.logic.onTypingPause()
        worker.runAll()
        assertEquals("bende geldim ve sonra", t.toString())
        assertEquals(12, editor.compStart)
        // a paste meanwhile goes after the composing words, it doesn't replace them
        t.logic.onPaste("!")
        assertEquals("bende geldim ve sonra!", t.toString())
        // committed dictation gets the sentence pass
        val t2 = typist()
        t2.editor.commit("bende geldim")
        t2.logic.onDictated("bende geldim")
        t2.logic.onTypingPause()
        assertEquals("ben de geldim", t2.toString())
    }

    @Test fun busyEngineLeavesTheWordAsTyped() {
        val t = typist().type("bunu ")
        // a sentence pass or the spell checker holds tinyfix: the dictionary alone must not decide
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val busy = Thread {
            tinyfix.lock.lock()
            held.countDown()
            release.await()
            tinyfix.lock.unlock()
        }.apply { start() }
        held.await()
        try {
            t.type("düşünebilirdiniz ")
        } finally {
            release.countDown()
            busy.join()
        }
        assertEquals("Bunu düşünebilirdiniz ", t.toString())
    }

    @Test fun sentencePassUndoIsShortLivedAndStaysInTheField() {
        var now = 100_000L
        // a backspace long after the pass just deletes
        val t = typist().also { it.logic.clock = { now } }
        t.type("bende geldim ")
        t.logic.onTypingPause()
        assertEquals("Ben de geldim ", t.toString())
        now += 6_000
        t.type("\b")
        assertEquals("Ben de geldim", t.toString())
        // right after, it undoes the pass for this field ...
        val t2 = typist().also { it.logic.clock = { now } }
        t2.type("bende geldim ")
        t2.logic.onTypingPause()
        now += 1_000
        t2.type("\b")
        assertEquals("Bende geldim ", t2.toString())
        t2.logic.onTypingPause()
        assertEquals("Bende geldim ", t2.toString())
        // ... but nothing is remembered beyond it
        assertFalse(t2.history.isProtected("bende"))
        val t3 = typist().type("bende geldim ")
        t3.logic.onTypingPause()
        assertEquals("Ben de geldim ", t3.toString())
    }

    @Test fun sentenceStarts() {
        assertEquals(9, InputLogic.sentenceStart("Merhaba. Bu ", false))
        assertEquals(9, InputLogic.sentenceStart("Merhaba. ", false))
        assertEquals(0, InputLogic.sentenceStart("Merhaba", false))
        assertEquals(4, InputLogic.sentenceStart("ab\n\ncd", false))
        assertEquals(0, InputLogic.sentenceStart("3.5 kilo", false))
        assertEquals(4, InputLogic.sentenceStart("ail kelime", true))
    }

    @Test fun bilingualModeFixesTurkishCliticsAndProtectsEnglishWords() {
        fun bi() = typist().also { it.logic.extraSuggesters = listOf(Fixtures.suggester("en")) }
        // "da" and "nato" exist in en.txt too, yet they are Turkish words and still get tinyfix rules
        assertEquals("Kitabı masada ", bi().type("kitabı masa da ").toString())
        assertEquals("Hiçbir ", bi().type("hiç bir ").toString())
        assertEquals("NATO ", bi().type("nato ").toString())
        // English-only words stay untouched at space AND during the Turkish sentence pass
        val t = bi().type("download once sure ")
        assertEquals("Download once sure ", t.toString())
        t.logic.onTypingPause()
        assertEquals("Download once sure ", t.toString())
    }
}
