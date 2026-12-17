package com.metrokeyboard

import com.metrokeyboard.engine.ClipboardHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardHistoryTest {
    private val hour = 60 * 60 * 1000L

    @Test fun newestFirstAndDeduplicated() {
        val h = ClipboardHistory()
        h.add("one", 1000)
        h.add("two", 2000)
        h.add("one", 3000)
        assertEquals(listOf("one", "two"), h.items(3000).map { it.text })
        assertEquals(3000L, h.items(3000).first().time)
    }

    @Test fun skipsEmptyText() {
        val h = ClipboardHistory()
        assertFalse(h.add("", 1))
        assertFalse(h.add("  \n", 1))
        assertTrue(h.isEmpty())
    }

    @Test fun keepsAtMostMaxUnpinned() {
        val h = ClipboardHistory(maxItems = 20)
        h.add("pinned", 0)
        h.setPinned("pinned", true)
        for (i in 1..30) h.add("clip $i", i * 10L)
        val items = h.items(400)
        assertEquals(21, items.size)
        assertEquals("pinned", items.first().text)
        assertEquals("clip 30", items[1].text)
        assertEquals("clip 11", items.last().text)
    }

    @Test fun unpinnedExpireAfterAnHourPinnedStay() {
        val h = ClipboardHistory()
        h.add("keep", 0)
        h.add("gone", 0)
        h.setPinned("keep", true)
        h.add("new", hour)
        assertEquals(listOf("keep", "gone", "new").toSet(), h.items(hour).map { it.text }.toSet())
        assertEquals(listOf("keep", "new"), h.items(hour + 1).map { it.text })
        assertEquals(listOf("keep"), h.items(3 * hour).map { it.text })
    }

    @Test fun pinnedFirstAndPinSurvivesRecopy() {
        val h = ClipboardHistory()
        h.add("a", 1)
        h.add("b", 2)
        h.setPinned("a", true)
        assertEquals(listOf("a", "b"), h.items(3).map { it.text })
        h.add("a", 4)
        assertTrue(h.items(5).first { it.text == "a" }.pinned)
        h.setPinned("a", false)
        h.add("c", 6)
        assertEquals(listOf("c", "a", "b"), h.items(7).map { it.text })
    }

    @Test fun removeAndClear() {
        val h = ClipboardHistory()
        h.add("a", 1); h.add("b", 2); h.add("c", 3)
        h.setPinned("b", true)
        h.remove("c")
        assertEquals(listOf("b", "a"), h.items(4).map { it.text })
        h.clearUnpinned()
        assertEquals(listOf("b"), h.items(4).map { it.text })
        h.remove("b")
        assertTrue(h.isEmpty())
    }

    @Test fun freshClipForTheChip() {
        val h = ClipboardHistory()
        assertNull(h.fresh(0))
        h.add("hello", 10_000)
        assertEquals("hello", h.fresh(10_000 + 59_000)?.text)
        assertNull(h.fresh(10_000 + 61_000))
        h.markFreshUsed()
        assertNull("already pasted from the chip", h.fresh(10_500))
        h.add("again", 20_000)
        assertEquals("again", h.fresh(20_100)?.text)
    }

    @Test fun serializeRoundTrip() {
        val h = ClipboardHistory()
        h.add("plain", 1)
        h.add("multi\nline\twith tab \\ and backslash", 2)
        h.add("pinned one", 3)
        h.setPinned("pinned one", true)
        val text = h.serialize()
        assertFalse(h.dirty)
        val r = ClipboardHistory()
        r.deserialize(text + "garbage line\nX\t1\tnope\n")
        assertEquals(h.items(10), r.items(10))
    }

    @Test fun captureRules() {
        assertTrue(ClipboardHistory.shouldCapture("text", sensitive = false, incognito = false, enabled = true))
        assertFalse(ClipboardHistory.shouldCapture("secret", sensitive = true, incognito = false, enabled = true))
        assertFalse(ClipboardHistory.shouldCapture("from a password field", sensitive = false, incognito = true, enabled = true))
        assertFalse(ClipboardHistory.shouldCapture("text", sensitive = false, incognito = false, enabled = false))
        assertFalse(ClipboardHistory.shouldCapture(null, sensitive = false, incognito = false, enabled = true))
        assertFalse(ClipboardHistory.shouldCapture(" ", sensitive = false, incognito = false, enabled = true))
    }
}
