package com.metrokeyboard.engine

/** What the translate button works out by itself: which way to translate, and what to put back. */
object TranslateText {
    const val TURKISH = "tr"
    const val ENGLISH = "en"

    /** longer texts are not translated in one go: the user selects a part */
    const val MAX_CHARS = 3000

    private const val TURKISH_LETTERS = "çğışöüÇĞİŞÖÜ"

    fun other(lang: String) = if (lang == TURKISH) ENGLISH else TURKISH

    /**
     * The language [text] is written in, word by word: a Turkish letter, or the dictionary where the
     * word is the more common one. The language on the keys ([fallback]) decides a draw.
     */
    fun languageOf(text: String, turkish: WordDictionary?, english: WordDictionary?, fallback: String): String {
        var tr = 0f
        var en = 0f
        for (w in text.split(Regex("[^\\p{L}'’]+"))) {
            if (w.isEmpty()) continue
            if (w.any { it in TURKISH_LETTERS }) { tr += 1f; continue }
            val t = turkish?.let { it.score(it.lower(w)) } ?: 0f
            val e = english?.let { it.score(it.lower(w)) } ?: 0f
            // a word in both lists ("on", "an", "bana") counts by how much more common it is in one
            if (t > e) tr += t - e else en += e - t
        }
        return when {
            tr > en -> TURKISH
            en > tr -> ENGLISH
            else -> if (fallback == TURKISH) TURKISH else ENGLISH
        }
    }

    /** the blanks around each line, which the translator doesn't keep: (before, text, after) */
    fun split(line: String): Triple<String, String, String> {
        val body = line.trim()
        if (body.isEmpty()) return Triple(line, "", "")
        val at = line.indexOf(body)
        return Triple(line.substring(0, at), body, line.substring(at + body.length))
    }
}
