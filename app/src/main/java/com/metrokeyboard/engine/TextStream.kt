package com.metrokeyboard.engine

import kotlin.math.max
import kotlin.math.min

/**
 * Lets dictated text flow in letter by letter instead of jumping a whole word at a time.
 *
 * The recogniser hands over its best guess so far ([setTarget]); [shown] catches up with it a few
 * characters per frame ([advance]). The pace is steady while little is waiting
 * ([msPerChar] per character) and speeds up when a long stretch arrives at once, so the text is
 * never more than about [catchUpMs] behind what was heard. When the recogniser revises earlier
 * words, [shown] steps back to where they differ and the new letters flow in from there.
 */
class TextStream(
    private val msPerChar: Float = 24f,
    private val catchUpMs: Float = 320f,
) {
    var target = ""
        private set
    var shown = ""
        private set
    private var budget = 0f
    /** characters per ms, fixed when new text arrives so a long stretch flows at an even pace */
    private var pace = 1f / msPerChar

    val caughtUp: Boolean get() = shown == target

    fun setTarget(text: String) {
        target = text
        val common = commonPrefix(shown, text)
        if (common < shown.length) shown = shown.substring(0, common)
        pace = max(1f / msPerChar, (target.length - shown.length) / catchUpMs)
    }

    /** moves [shown] on by [elapsedMs] of flow; true if it changed */
    fun advance(elapsedMs: Long): Boolean {
        if (caughtUp) { budget = 0f; return false }
        val backlog = target.length - shown.length
        budget += elapsedMs.coerceAtLeast(0L) * pace
        val n = min(budget.toInt(), backlog)
        if (n <= 0) return false
        budget -= n
        var end = shown.length + n
        // never show half of a surrogate pair
        if (end < target.length && Character.isHighSurrogate(target[end - 1])) end++
        shown = target.substring(0, end)
        if (caughtUp) budget = 0f
        return true
    }

    /** shows everything at once */
    fun flush() { shown = target; budget = 0f }

    fun reset() { target = ""; shown = ""; budget = 0f }

    private fun commonPrefix(a: String, b: String): Int {
        val n = min(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        // don't keep a lone high surrogate whose pair changed
        if (i > 0 && i < a.length && Character.isHighSurrogate(a[i - 1])) i--
        return i
    }
}
