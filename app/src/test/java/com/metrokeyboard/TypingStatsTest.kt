package com.metrokeyboard

import com.metrokeyboard.engine.FieldOptions
import com.metrokeyboard.engine.InputLogic
import com.metrokeyboard.engine.Milestone
import com.metrokeyboard.engine.Milestones
import com.metrokeyboard.engine.ShiftState
import com.metrokeyboard.engine.Shortcuts
import com.metrokeyboard.engine.StatsFormat
import com.metrokeyboard.engine.StripItem
import com.metrokeyboard.engine.T9
import com.metrokeyboard.engine.TypingStats
import com.metrokeyboard.engine.TypingStats.Stat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class TypingStatsTest {
    /** 18 dec 2026, noon UTC */
    private var now = LocalDate.of(2026, 12, 18).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val day = 86_400_000L

    private fun stats() = TypingStats(clock = { now }, zone = { ZoneOffset.UTC })

    private val reached = ArrayList<Milestone>()

    private fun typist(lang: String = "en", s: TypingStats = stats()) = Typist(lang).also { t ->
        t.logic.stats = s
        t.logic.clock = { now }
        val strip = t.logic.listener!!
        t.logic.listener = object : InputLogic.Listener {
            override fun onStrip(items: List<StripItem>) = strip.onStrip(items)
            override fun onShift(state: ShiftState) {}
            override fun onMilestones(reached: List<Milestone>) { this@TypingStatsTest.reached += reached }
        }
    }

    private val Typist.stats get() = logic.stats!!

    // ------------------------------------------------------------------ counting from the typing logic

    @Test fun tappedWordsAndCharacters() {
        val t = typist().type("hello world ")
        assertEquals("Hello world ", t.toString())
        assertEquals(2, t.stats.total[Stat.WORDS_TAPPED])
        assertEquals(2, t.stats.total.words)
        // 5 + space + 5 + space
        assertEquals(12, t.stats.total[Stat.CHARS])
        assertEquals(0, t.stats.total.saved)
        assertEquals(2, t.stats.day(t.stats.today()).words)
    }

    @Test fun pickingACompletionCountsOnceWithTheLettersSaved() {
        val t = typist().type("keyb")
        t.logic.onPick(t.strip.first { it.text.equals("keyboard", ignoreCase = true) })
        assertTrue(t.toString(), t.toString().equals("Keyboard ", ignoreCase = true))
        assertEquals(1, t.stats.total[Stat.WORDS_SUGGESTED])
        assertEquals(0, t.stats.total[Stat.WORDS_TAPPED])
        // 8 letters, 4 typed; the pick's tap is the space it inserted
        assertEquals(4, t.stats.total[Stat.SAVED_SUGGESTION])
        t.type("is ")
        assertEquals(2, t.stats.total.words)
    }

    @Test fun pickingWhatWasTypedIsATypedWord() {
        val t = typist().type("zorpify")
        t.logic.onPick(t.strip.first { it.literal })
        assertEquals(1, t.stats.total[Stat.WORDS_TAPPED])
        assertEquals(0, t.stats.total[Stat.WORDS_SUGGESTED])
        assertEquals(0, t.stats.total.saved)
    }

    @Test fun flowedWordsCountWhenTheyStay() {
        val t = typist()
        t.logic.onGesture(listOf("hello", "jello"), traceUm = 30_000)
        // taken back with one backspace: no word, but the finger did travel
        t.type("\b")
        assertEquals(0, t.stats.total[Stat.WORDS_FLOW])
        assertEquals(30_000, t.stats.total[Stat.FLOW_DISTANCE_UM])
        t.logic.onGesture(listOf("hello", "jello"), traceUm = 40_000)
        // swapping for an alternative keeps it one word
        t.logic.onPick(t.strip.first { it.text.equals("jello", ignoreCase = true) })
        t.logic.onGesture(listOf("world"), traceUm = 50_000)
        t.type(".")
        assertEquals(2, t.stats.total[Stat.WORDS_FLOW])
        assertEquals(4 + 4, t.stats.total[Stat.SAVED_FLOW])
        assertEquals(120_000, t.stats.total[Stat.FLOW_DISTANCE_UM])
        assertEquals(0, t.stats.total[Stat.WORDS_TAPPED])
    }

    @Test fun multiTapPresses() {
        val en = T9(Fixtures.dict("en"))
        assertEquals(5, en.multiTapPresses("the"))       // 8 44 33
        assertEquals(9, en.multiTapPresses("good"))      // 4 666 (next) 666 3
        assertEquals(14, en.multiTapPresses("hello"))    // 44 33 555 (next) 555 666
        assertEquals(13, en.multiTapPresses("don't"))    // 3 666 (next) 66 11111 8
        val tr = T9(Fixtures.dict("tr"))
        assertEquals(5 + 4, tr.multiTapPresses("iç"))      // i is 5th on 4, ç 4th on 2
        assertEquals(1 + 5 + 1, tr.multiTapPresses("gi"))   // g, i on the same key: one "next" between
    }

    @Test fun t9WordsSaveTheMultiTapPresses() {
        val t = typist()
        t.logic.t9 = T9(t.dict, t.history)
        for (d in "4663") t.logic.onT9Key(d)
        t.logic.onT9Next()
        val word = t.logic.composingText.lowercase()
        t.type(" ")
        assertEquals(1, t.stats.total[Stat.WORDS_T9])
        assertEquals((t.logic.t9!!.multiTapPresses(word) - 5).toLong(), t.stats.total[Stat.SAVED_T9])
        assertEquals(0, t.stats.total[Stat.WORDS_TAPPED])
    }

    @Test fun shortcutExpansionAndItsUndo() {
        val t = typist()
        t.logic.shortcuts = Shortcuts().apply { put("brb", "be right back") }
        t.logic.settings.expandShortcuts = true
        t.type("brb ")
        assertEquals("Be right back ", t.toString())
        assertEquals(1, t.stats.total[Stat.SHORTCUTS])
        assertEquals(3, t.stats.total[Stat.WORDS_SHORTCUT])
        assertEquals(10, t.stats.total[Stat.SAVED_SHORTCUT])
        assertEquals(0, t.stats.total[Stat.WORDS_TAPPED])
        t.type("\b")
        assertEquals("brb ", t.toString().lowercase())
        assertEquals(0, t.stats.total[Stat.SHORTCUTS])
        assertEquals(0, t.stats.total[Stat.WORDS_SHORTCUT])
        assertEquals(0, t.stats.total[Stat.SAVED_SHORTCUT])
    }

    @Test fun autocorrectionsAndUndo() {
        val t = typist().type("so teh ")
        assertEquals("So the ", t.toString())
        assertEquals(1, t.stats.total[Stat.AUTOCORRECTIONS])
        assertEquals(2, t.stats.total[Stat.WORDS_TAPPED])
        t.type("\b")
        assertEquals("So teh ", t.toString())
        assertEquals(1, t.stats.total[Stat.CORRECTIONS_UNDONE])
        assertEquals(0, t.stats.total.correctionsKept)
        // the words are still the two typed ones
        assertEquals(2, t.stats.total.words)
    }

    @Test fun backspacingIntoAWordDoesNotCountItAgain() {
        val t = typist().type("hello ")
        t.type("\b\b\b").type("p ")
        assertEquals("Help ", t.toString())
        assertEquals(1, t.stats.total[Stat.WORDS_TAPPED])
    }

    @Test fun fieldsWithoutSuggestionsStillCountWords() {
        val t = typist()
        t.logic.startInput(FieldOptions(suggestions = false, autoCorrect = false))
        t.type("abc 123 def.")
        assertEquals(2, t.stats.total[Stat.WORDS_TAPPED])
    }

    @Test fun emojiPastesAndVoice() {
        val t = typist()
        t.logic.onEmoji("😀")
        t.logic.onEmoji("👍🏽")
        t.logic.onPaste("pasted text")
        t.logic.onDictated(" merhaba nasılsın")
        t.logic.onVoiceListened(4_000)
        assertEquals(2, t.stats.total[Stat.EMOJI])
        assertEquals(2, t.stats.total[Stat.CHARS])
        assertEquals(1, t.stats.total[Stat.PASTES])
        assertEquals(2, t.stats.total[Stat.WORDS_VOICE])
        assertEquals(4_000, t.stats.total[Stat.VOICE_MS])
    }

    @Test fun incognitoRecordsNothing() {
        val t = typist()
        t.logic.startInput(FieldOptions(incognito = true))
        t.logic.shortcuts = Shortcuts().apply { put("brb", "be right back") }
        t.logic.settings.expandShortcuts = true
        t.type("so teh brb hello ")
        t.logic.onGesture(listOf("world"), traceUm = 10_000)
        t.type(" ")
        t.logic.onEmoji("😀")
        t.logic.onPaste("x")
        t.logic.onDictated("bir iki")
        t.logic.onVoiceListened(1_000)
        assertTrue(t.stats.total.isEmpty())
        assertFalse(t.stats.dirty)
        assertTrue(reached.isEmpty())
    }

    @Test fun statsOffCountsNothing() {
        val t = Typist("en")
        t.type("hello world ")
        assertNull(t.logic.stats)
    }

    @Test fun typingSpeedIgnoresPauses() {
        val t = typist()
        // 60 characters a key press apart (600 ms), then a long pause, then 60 more
        for (i in 0 until 2) {
            repeat(60) { k -> now += 600; t.type(if (k % 5 == 4) " " else "word"[k % 5].toString()) }
            now += 60_000
        }
        val s = t.stats.total
        assertEquals(120, s[Stat.CHARS])
        // 59 gaps of 600 ms in each burst; the minute-long pause isn't typing
        assertEquals(2 * 59 * 600L, s[Stat.ACTIVE_MS])
        assertEquals(120 / 5.0 / (2 * 59 * 600 / 60_000.0), s.wpm!!, 0.01)
    }

    // ------------------------------------------------------------------ days, streak, persistence

    @Test fun daysRollOverAndTheStreakCounts() {
        val s = stats()
        s.add(Stat.WORDS_TAPPED, 5)
        now += day
        s.add(Stat.WORDS_TAPPED, 7)
        now += day
        s.add(Stat.WORDS_FLOW, 1)
        assertEquals(3, s.currentStreak())
        assertEquals(1, s.day(s.today()).words)
        assertEquals(7, s.day(s.today() - 1).words)
        // nothing typed today yet: yesterday's streak still stands
        now += day
        assertEquals(3, s.currentStreak())
        now += 2 * day
        assertEquals(0, s.currentStreak())
        s.add(Stat.WORDS_TAPPED, 1)
        assertEquals(1, s.currentStreak())
        assertEquals(3, s.bestStreak)
        // the chart: 30 days, today last
        val last = s.lastDays()
        assertEquals(30, last.size)
        assertEquals(s.today(), last.last().first)
        assertEquals(14, last.sumOf { it.second.words })
        // older days fall out of the per-day history; totals stay
        now += 40 * day
        s.add(Stat.EMOJI, 1)
        assertEquals(0, s.lastDays().sumOf { it.second.words })
        assertEquals(14, s.total.words)
    }

    @Test fun serializeRoundTrip() {
        val s = stats()
        s.add(Stat.WORDS_TAPPED, 120)
        s.add(Stat.FLOW_DISTANCE_UM, 1_234_567)
        now += day
        s.add(Stat.WORDS_T9, 3)
        s.add(Stat.SAVED_T9, 9)
        s.checkMilestones()
        assertTrue(s.dirty)
        val text = s.serialize()
        assertFalse(s.dirty)
        assertTrue(text, text.startsWith("${TypingStats.HEADER} ${TypingStats.VERSION}\n"))

        val back = stats().apply { deserialize(text) }
        assertEquals(s.total.v.toList(), back.total.v.toList())
        assertEquals(s.since, back.since)
        assertEquals(2, back.currentStreak())
        assertEquals(2, back.bestStreak)
        assertEquals(120, back.day(back.today() - 1)[Stat.WORDS_TAPPED])
        assertEquals(3, back.day(back.today())[Stat.WORDS_T9])
        assertEquals(s.today(), back.reachedOn("words_100"))
        assertEquals(text, back.serialize())
        // a newer file's unknown stats and lines are skipped; a foreign file reads as nothing
        val newer = stats().apply { deserialize(text.replace("total ", "total future=5 ") + "something else\n") }
        assertEquals(120, newer.total[Stat.WORDS_TAPPED])
        assertTrue(stats().apply { deserialize("hello\nw_tap=3") }.total.isEmpty())
    }

    @Test fun resetForgetsEverything() {
        val s = stats()
        s.add(Stat.WORDS_TAPPED, 200)
        s.checkMilestones()
        s.reset()
        assertTrue(s.total.isEmpty())
        assertNull(s.reachedOn("words_100"))
        assertEquals(0, s.currentStreak())
        assertEquals(s.today(), s.since)
    }

    // ------------------------------------------------------------------ distance

    @Test fun traceDistance() {
        // 400 px across at 400 dpi: one inch
        val xs = floatArrayOf(0f, 100f, 400f)
        val ys = floatArrayOf(0f, 0f, 0f)
        assertEquals(25_400, TypingStats.traceMicrometres(xs, ys, 3, 400f, 400f))
        // a 3-4-5 triangle with different densities across and down: 900 px / 300 dpi, 800 px / 200 dpi
        assertEquals(5 * 25_400L, TypingStats.traceMicrometres(floatArrayOf(0f, 900f), floatArrayOf(0f, 800f), 2, 300f, 200f))
        assertEquals(0, TypingStats.traceMicrometres(xs, ys, 1, 400f, 400f))
        assertEquals(0, TypingStats.traceMicrometres(xs, ys, 3, 0f, 400f))
    }

    @Test fun distanceFormat() {
        assertEquals("8 mm", StatsFormat.distance(8_000))
        assertEquals("4.2 cm", StatsFormat.distance(42_000))
        assertEquals("12.5 m", StatsFormat.distance(12_500_000))
        assertEquals("250 m", StatsFormat.distance(250_400_000))
        assertEquals("1.27 km", StatsFormat.distance(1_270_000_000))
        assertEquals("12,5 m", StatsFormat.distance(12_500_000, java.util.Locale.forLanguageTag("tr")))
        assertEquals("1,234", StatsFormat.count(1234))
        assertEquals("1.234", StatsFormat.count(1234, java.util.Locale.forLanguageTag("tr")))
    }

    // ------------------------------------------------------------------ milestones

    @Test fun milestonesAreReachedOnce() {
        val s = stats()
        s.add(Stat.WORDS_TAPPED, 99)
        assertTrue(s.checkMilestones().isEmpty())
        val words100 = Milestones.byId("words_100")!!
        assertEquals(0.99f, words100.progress(s), 0.001f)
        s.add(Stat.WORDS_VOICE, 1)
        assertEquals(listOf("words_100"), s.checkMilestones().map { it.id })
        assertEquals(s.today(), s.reachedOn("words_100"))
        assertTrue(s.checkMilestones().isEmpty())
        // several at once, in list order
        s.add(Stat.WORDS_TAPPED, 1_000)
        s.add(Stat.FLOW_DISTANCE_UM, 10_000_000)
        assertEquals(listOf("words_1000", "flow_1m", "flow_10m"), s.checkMilestones().map { it.id })
        assertEquals(1f, words100.progress(s))
    }

    @Test fun milestoneTiers() {
        val s = stats()
        fun reachedAfter(stat: Stat, n: Long): List<String> { s.add(stat, n); return s.checkMilestones().map { it.id } }
        assertEquals(listOf("saved_1000"), reachedAfter(Stat.SAVED_FLOW, 1_000))
        assertEquals(listOf("t9_100"), reachedAfter(Stat.WORDS_T9, 100).filter { it.startsWith("t9") })
        assertEquals(listOf("emoji_1"), reachedAfter(Stat.EMOJI, 1))
        // corrections kept: undone ones don't count
        s.add(Stat.AUTOCORRECTIONS, 100)
        s.add(Stat.CORRECTIONS_UNDONE, 1)
        assertTrue("fixes_100" !in s.checkMilestones().map { it.id })
        assertEquals(listOf("fixes_100"), reachedAfter(Stat.SENTENCE_FIXES, 1))
        // a week of typing
        repeat(6) { s.add(Stat.WORDS_TAPPED, 1); now += day }
        assertTrue(s.checkMilestones().none { it.id == "streak_7" })
        assertTrue("streak_7" in reachedAfter(Stat.WORDS_TAPPED, 1))
    }

    @Test fun typingReportsMilestones() {
        val t = typist()
        t.stats.add(Stat.WORDS_TAPPED, 99)
        t.stats.checkMilestones()
        t.type("hello ")
        assertEquals(listOf("words_100"), reached.map { it.id })
        t.logic.onEmoji("😀")
        assertEquals(listOf("words_100", "emoji_1"), reached.map { it.id })
    }

    @Test fun everyMilestoneHasAUniqueIdAndLowercaseText() {
        assertEquals(Milestones.all.size, Milestones.all.map { it.id }.toSet().size)
        for (m in Milestones.all) {
            assertEquals(m.title, m.title.lowercase())
            assertEquals(m.description, m.description.lowercase())
            assertTrue(m.target > 0)
        }
    }
}
