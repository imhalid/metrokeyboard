package com.metrokeyboard.engine

/**
 * Recently copied text, newest first. Pinned clips are kept until unpinned or deleted; the rest
 * expire after [ttlMs] and only the newest [maxItems] of them are kept. Copying the same text
 * again moves it to the top (keeping its pin). Plain text persistence, like [UserHistory].
 */
class ClipboardHistory(
    val maxItems: Int = 20,
    val ttlMs: Long = 60 * 60 * 1000L,
) {
    data class Clip(val text: String, val time: Long, val pinned: Boolean = false)

    /** newest first */
    private val clips = ArrayList<Clip>()
    /** time of the clip whose chip was already used (pasted), so it isn't offered again */
    private var chipUsedTime = -1L
    var dirty = false
        private set

    /** @return true when the clip was stored */
    @Synchronized fun add(text: String, now: Long): Boolean {
        if (text.isBlank()) return false
        val t = if (text.length > MAX_CHARS) text.substring(0, MAX_CHARS) else text
        val old = clips.indexOfFirst { it.text == t }
        val pinned = old >= 0 && clips[old].pinned
        if (old >= 0) clips.removeAt(old)
        clips.add(0, Clip(t, now, pinned))
        trim(now)
        dirty = true
        return true
    }

    /** pinned clips first, then the rest; each newest first. Expired clips are dropped. */
    @Synchronized fun items(now: Long): List<Clip> {
        trim(now)
        return clips.filter { it.pinned } + clips.filter { !it.pinned }
    }

    /** the clip copied within [withinMs] (offered as a chip in the suggestion bar), unless already used */
    @Synchronized fun fresh(now: Long, withinMs: Long = FRESH_MS): Clip? {
        val c = clips.firstOrNull() ?: return null
        if (c.time == chipUsedTime || now - c.time > withinMs || now < c.time) return null
        return c
    }

    @Synchronized fun markFreshUsed() {
        chipUsedTime = clips.firstOrNull()?.time ?: -1L
    }

    @Synchronized fun setPinned(text: String, pinned: Boolean) {
        val i = clips.indexOfFirst { it.text == text }
        if (i < 0 || clips[i].pinned == pinned) return
        clips[i] = clips[i].copy(pinned = pinned)
        dirty = true
    }

    @Synchronized fun remove(text: String) {
        if (clips.removeAll { it.text == text }) dirty = true
    }

    /** "clear": everything except the pinned clips */
    @Synchronized fun clearUnpinned() {
        if (clips.removeAll { !it.pinned }) dirty = true
    }

    @Synchronized fun isEmpty() = clips.isEmpty()

    private fun trim(now: Long) {
        var unpinned = 0
        val it = clips.iterator()
        while (it.hasNext()) {
            val c = it.next()
            if (c.pinned) continue
            if (now - c.time > ttlMs || ++unpinned > maxItems) { it.remove(); dirty = true }
        }
    }

    /** one clip per line: `P|U <tab> time <tab> escaped text` */
    @Synchronized fun serialize(): String = buildString {
        for (c in clips) {
            append(if (c.pinned) 'P' else 'U').append('\t').append(c.time).append('\t').append(escape(c.text)).append('\n')
        }
    }.also { dirty = false }

    @Synchronized fun deserialize(text: String) {
        clips.clear()
        for (line in text.lineSequence()) {
            val p = line.split('\t', limit = 3)
            if (p.size < 3 || (p[0] != "P" && p[0] != "U")) continue
            val time = p[1].toLongOrNull() ?: continue
            val t = unescape(p[2])
            if (t.isEmpty() || clips.any { it.text == t }) continue
            clips += Clip(t, time, p[0] == "P")
        }
        dirty = false
    }

    companion object {
        const val FRESH_MS = 60_000L
        const val MAX_CHARS = 20_000

        /** whether a clip change should be stored at all (see the IME's clipboard listener) */
        fun shouldCapture(text: CharSequence?, sensitive: Boolean, incognito: Boolean, enabled: Boolean): Boolean =
            enabled && !sensitive && !incognito && !text.isNullOrBlank()

        private fun escape(s: String): String = buildString {
            for (c in s) when (c) {
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }

        private fun unescape(s: String): String = buildString {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) {
                        'n' -> append('\n')
                        'r' -> append('\r')
                        't' -> append('\t')
                        else -> append(s[i + 1])
                    }
                    i += 2
                } else { append(c); i++ }
            }
        }
    }
}
