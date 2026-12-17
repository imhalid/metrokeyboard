package com.metrokeyboard.engine

import java.util.Locale

/**
 * Shapes what the speech recogniser heard before it goes into the editor. seda writes spoken-form
 * Turkish: lowercase, no punctuation, numbers as words. Without the formatter model the keyboard
 * adds only what it does for typing too: a capital at the start of a sentence and a space between
 * the dictated text and the word before the cursor.
 */
object VoiceText {
    private val TR = Locale.forLanguageTag("tr")
    /** after these, dictated text follows without a space */
    private const val OPENERS = "([{\"'“‘«/-"

    /** the text before the cursor ends a sentence (or there is none): the next word gets a capital */
    fun atSentenceStart(before: String): Boolean {
        if (before.isEmpty()) return true
        if (before.last() == '\n') return true
        val t = before.trimEnd(' ', '\t')
        if (t.isEmpty()) return true
        return t.last() in ".!?…\n"
    }

    /** a space goes between the text before the cursor and what was said */
    fun needsSpace(before: String): Boolean {
        if (before.isEmpty()) return false
        val c = before.last()
        return !c.isWhitespace() && c !in OPENERS
    }

    /**
     * [heard] as it is inserted after [before] (the text before the cursor when the utterance
     * started). [capitalise]: sentence capitals are on for this field.
     */
    fun prepare(heard: String, before: String, capitalise: Boolean, locale: Locale = TR): String {
        val words = heard.trim().replace(Regex("\\s+"), " ")
        if (words.isEmpty()) return ""
        val shaped = if (capitalise && atSentenceStart(before)) words.replaceFirstChar { it.titlecase(locale) } else words
        return if (needsSpace(before)) " $shaped" else shaped
    }
}
