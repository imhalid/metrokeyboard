package com.metrokeyboard

import com.metrokeyboard.engine.TextStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextStreamTest {
    /** advances in 16 ms frames until caught up; returns every text shown on the way */
    private fun run(s: TextStream, maxFrames: Int = 1000): List<String> {
        val seen = ArrayList<String>()
        var frames = 0
        while (!s.caughtUp && frames++ < maxFrames) if (s.advance(16)) seen += s.shown
        return seen
    }

    @Test fun lettersFlowInOneAtATimeAtAnEasyPace() {
        val s = TextStream(msPerChar = 24f, catchUpMs = 10_000f)
        s.setTarget("merhaba")
        val seen = run(s)
        assertEquals("merhaba", s.shown)
        // every step adds at most one letter at this pace, and each step extends the last
        seen.zipWithNext().forEach { (a, b) -> assertTrue(b.startsWith(a)); assertTrue(b.length - a.length <= 1) }
        assertEquals(7, seen.size)
    }

    @Test fun aLongStretchCatchesUpQuickly() {
        val s = TextStream(msPerChar = 24f, catchUpMs = 320f)
        s.setTarget(" bugün hava çok güzel ve biraz yürüyüşe çıkmak istiyorum")
        var frames = 0
        while (!s.caughtUp) { s.advance(16); frames++ }
        // ~320 ms rather than 56 letters × 24 ms
        assertTrue("took $frames frames", frames * 16 <= 420)
    }

    @Test fun aRevisionStepsBackToWhereTheTextsDiffer() {
        val s = TextStream()
        s.setTarget("özel kam")
        s.flush()
        s.setTarget("özel kamp alanları")
        assertEquals("özel kam", s.shown)
        s.setTarget("özel kemp")
        assertEquals("özel k", s.shown)
        run(s)
        assertEquals("özel kemp", s.shown)
    }

    @Test fun nothingToDoMeansNoChange() {
        val s = TextStream()
        assertFalse(s.advance(16))
        s.setTarget("a"); s.flush()
        assertFalse(s.advance(16))
        s.reset()
        assertEquals("", s.shown); assertEquals("", s.target)
    }

    @Test fun surrogatePairsAreNeverSplit() {
        val s = TextStream(msPerChar = 24f, catchUpMs = 10_000f)
        s.setTarget("a😀b")
        for (shown in run(s)) assertFalse(shown.isNotEmpty() && Character.isHighSurrogate(shown.last()))
        assertEquals("a😀b", s.shown)
    }
}
