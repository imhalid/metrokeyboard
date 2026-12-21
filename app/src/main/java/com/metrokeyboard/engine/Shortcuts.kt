package com.metrokeyboard.engine

import java.util.Locale

/**
 * Text shortcuts: the user's own "brb" -> "be right back", "@@" -> an e-mail address. A trigger is
 * one run of non-blank characters (it may be symbols only); it matches what was typed regardless of
 * case, with the keyboard language's casing rules (Turkish "İ" is "i", "I" is "ı").
 *
 * User data in app-private storage: the keyboard reads it everywhere, incognito fields included,
 * and never adds to it by itself.
 */
class Shortcuts {
    data class Entry(val trigger: String, val phrase: String)

    private val entries = ArrayList<Entry>()
    var dirty = false
        private set

    @Synchronized fun all(): List<Entry> = ArrayList(entries)
    @Synchronized fun isEmpty() = entries.isEmpty()
    @Synchronized fun size() = entries.size

    /**
     * Adds or changes a shortcut. [replacing] is the trigger of the entry being edited (it may be
     * renamed). A trigger already used by another entry is overwritten.
     * @return false when the trigger or phrase is not usable
     */
    @Synchronized fun put(trigger: String, phrase: String, replacing: String? = null): Boolean {
        val t = trigger.trim()
        if (!isValidTrigger(t) || phrase.isBlank()) return false
        val at = replacing?.let { r -> entries.indexOfFirst { it.trigger == r } } ?: -1
        val e = Entry(t, phrase)
        if (at >= 0) entries[at] = e else entries += e
        // one entry per trigger
        val key = sameKey(t)
        for (i in entries.indices.reversed()) {
            if (entries[i] !== e && sameKey(entries[i].trigger) == key) entries.removeAt(i)
        }
        dirty = true
        return true
    }

    @Synchronized fun remove(trigger: String) {
        if (entries.removeAll { it.trigger == trigger }) dirty = true
    }

    /** the shortcut whose trigger is [typed] (case-insensitive in [locale]) */
    @Synchronized fun find(typed: String, locale: Locale): Entry? {
        if (typed.isEmpty() || entries.isEmpty()) return null
        val k = fold(typed, locale)
        return entries.firstOrNull { fold(it.trigger, locale) == k }
    }

    @Synchronized fun serialize(): String = buildString {
        for (e in entries) append(escape(e.trigger)).append('\t').append(escape(e.phrase)).append('\n')
    }.also { dirty = false }

    @Synchronized fun deserialize(text: String) {
        entries.clear()
        for (line in text.lineSequence()) parseLine(line)?.let { entries += it }
        dirty = false
    }

    companion object {
        fun isValidTrigger(t: String) = t.isNotEmpty() && t.length <= MAX_TRIGGER && t.none { Character.isWhitespace(it) }

        const val MAX_TRIGGER = 32

        /**
         * The phrase as inserted for [typed]: a sentence-start capital ("Brb" at the start of a
         * sentence) carries over to the phrase; e-mail and web addresses are left exactly as stored.
         */
        fun phraseFor(entry: Entry, typed: String, locale: Locale): String {
            val p = entry.phrase
            val first = typed.firstOrNull { it.isLetter() } ?: return p
            if (!first.isUpperCase() || p.isEmpty() || !p[0].isLowerCase()) return p
            if ('@' in p || "://" in p || p.startsWith("www.")) return p
            return p.substring(0, 1).uppercase(locale) + p.substring(1)
        }

        /** "BRB" = "brb"; Turkish "İST" = "ist", "IŞIK" = "ışık"; a dotted capital İ typed elsewhere still finds "i" */
        fun fold(s: String, locale: Locale): String = s.lowercase(locale).replace("̇", "")

        private fun sameKey(t: String) = t.lowercase(Locale.ROOT).replace("̇", "")

        /** one entry per line: trigger TAB phrase, with \\ \t \n escaped */
        fun parseLine(line: String): Entry? {
            val tab = line.indexOf('\t')
            if (tab <= 0) return null
            val t = unescape(line.substring(0, tab)).trim()
            val p = unescape(line.substring(tab + 1).trimEnd('\r'))
            return if (isValidTrigger(t) && p.isNotBlank()) Entry(t, p) else null
        }

        fun formatLine(e: Entry): String = escape(e.trigger) + "\t" + escape(e.phrase)

        fun escape(s: String): String = buildString(s.length) {
            for (c in s) when (c) {
                '\\' -> append("\\\\")
                '\t' -> append("\\t")
                '\n' -> append("\\n")
                '\r' -> {}
                else -> append(c)
            }
        }

        fun unescape(s: String): String = buildString(s.length) {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) {
                        't' -> append('\t')
                        'n' -> append('\n')
                        '\\' -> append('\\')
                        else -> { append(c); append(s[i + 1]) }
                    }
                    i += 2
                } else {
                    append(c)
                    i++
                }
            }
        }
    }
}

/**
 * The plain text file the personal dictionary and the shortcuts are exported to and imported from:
 *
 * ```
 * # metro keyboard: personal dictionary and text shortcuts
 * [words en]
 * zorpify
 * [words tr]
 * kanka
 * [shortcuts]
 * brb<TAB>be right back
 * ```
 *
 * One learned word per line; shortcuts as trigger TAB phrase (\\, \t and \n escaped). Lines starting
 * with # and unknown sections are ignored, so the file can be edited by hand.
 */
object PersonalData {
    data class Content(val words: Map<String, List<String>>, val shortcuts: List<Shortcuts.Entry>)

    const val HEADER = "# tiletype keyboard: personal dictionary and text shortcuts"

    /** a word that can join the dictionary: one run of characters with a letter in it, not too long */
    fun isUsableWord(w: String): Boolean =
        w.isNotEmpty() && w.length <= InputLogic.MAX_WORD && w.none { Character.isWhitespace(it) } && w.any { it.isLetter() }

    fun write(c: Content): String = buildString {
        append(HEADER).append('\n')
        for ((lang, words) in c.words) {
            append("[words ").append(lang).append("]\n")
            for (w in words) append(w).append('\n')
        }
        append("[shortcuts]\n")
        for (e in c.shortcuts) append(Shortcuts.formatLine(e)).append('\n')
    }

    fun read(text: String): Content {
        val words = LinkedHashMap<String, MutableList<String>>()
        val shortcuts = ArrayList<Shortcuts.Entry>()
        var section: String? = null
        for (raw in text.removePrefix("﻿").lineSequence()) {
            val line = raw.trimEnd('\r')
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                section = trimmed.substring(1, trimmed.length - 1).trim().lowercase(Locale.ROOT)
                continue
            }
            val s = section ?: continue
            when {
                s == "shortcuts" -> Shortcuts.parseLine(line)?.let { shortcuts += it }
                s.startsWith("words ") -> {
                    val lang = s.removePrefix("words ").trim()
                    if (lang.isNotEmpty() && trimmed.none { Character.isWhitespace(it) } && trimmed.length <= InputLogic.MAX_WORD) {
                        words.getOrPut(lang) { ArrayList() } += trimmed
                    }
                }
            }
        }
        return Content(words, shortcuts)
    }
}
