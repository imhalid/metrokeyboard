package com.metrokeyboard.engine

/**
 * Word-wise cursor movement for the text editing panel, on plain text in any of the keyboard's
 * languages. Positions are char indices into the text.
 *
 * One step crosses the blanks next to the cursor and then one run: a word (letters, digits,
 * accents, an apostrophe inside a word as in "Ankara'da" or "don't") or a run of other symbols
 * ("...", "@@", emoji). A line break is a step of its own, so a step never jumps to another line
 * unnoticed. Word-right stops at the end of a word, like word-left stops at its start, so both
 * select exactly one word when the select toggle is on.
 */
object TextNav {

    /** the position one word to the left of [pos] */
    fun wordLeft(text: CharSequence, pos: Int): Int {
        var i = pos.coerceIn(0, text.length)
        val start = i
        while (i > 0 && isBlank(text[i - 1])) i--
        if (i == 0) return 0
        if (text[i - 1] == '\n') return if (i < start) i else i - 1
        if (isWordAt(text, i - 1)) {
            while (i > 0 && isWordAt(text, i - 1)) i--
        } else {
            while (i > 0 && isOther(text, i - 1)) i--
        }
        return i
    }

    /** the position one word to the right of [pos] */
    fun wordRight(text: CharSequence, pos: Int): Int {
        var i = pos.coerceIn(0, text.length)
        val start = i
        while (i < text.length && isBlank(text[i])) i++
        if (i == text.length) return i
        if (text[i] == '\n') return if (i > start) i else i + 1
        if (isWordAt(text, i)) {
            while (i < text.length && isWordAt(text, i)) i++
        } else {
            while (i < text.length && isOther(text, i)) i++
        }
        return i
    }

    /** how many chars "delete word" removes from the end of [before] (the text up to the cursor) */
    fun deleteWordLength(before: CharSequence): Int = before.length - wordLeft(before, before.length)

    private fun isBlank(c: Char) = c != '\n' && Character.isWhitespace(c) || c == ' '

    private fun isWordAt(t: CharSequence, i: Int): Boolean {
        val c = t[i]
        if (InputLogic.isWordChar(c)) return true
        // an apostrophe between two letters belongs to the word
        return (c == '\'' || c == '’') && i > 0 && i + 1 < t.length &&
            InputLogic.isWordChar(t[i - 1]) && InputLogic.isWordChar(t[i + 1])
    }

    private fun isOther(t: CharSequence, i: Int): Boolean {
        val c = t[i]
        return c != '\n' && !isBlank(c) && !isWordAt(t, i)
    }
}
