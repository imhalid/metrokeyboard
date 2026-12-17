package com.metrokeyboard.engine

import kotlin.math.min

/**
 * T9 predictive text: each key 2-9 stands for a few letters, the dictionary decides which word
 * a key sequence spells ("4663" -> good / home / gone ...). Exact matches come first, by
 * frequency and by how often the user wrote them; words that continue the sequence follow.
 */
class T9(val dict: WordDictionary, var history: UserHistory? = null) {

    /** letters on each key, in the order they are printed on it */
    val keys: Map<Char, String> = lettersFor(dict.language)
    private val digitOf = HashMap<Char, Char>().apply {
        for ((d, letters) in this@T9.keys) for (c in letters) put(c, d)
        put('\'', '1')   // "don't" = 366'8 -> typed as 3 6 6 1 8
    }

    // word ids sorted by their key sequence, rebuilt when the dictionary changes (learned / removed words)
    private var codes: Array<String?> = emptyArray()
    private var order = IntArray(0)
    private var builtFor = -1

    /** the key sequence of [word], or null when it has a letter that is on no key */
    fun digitsOf(word: String): String? {
        val b = StringBuilder(word.length)
        for (c in word) b.append(digitOf[c] ?: return null)
        return b.toString()
    }

    /**
     * Key presses the same (lowercase) [word] takes on an old multi-tap keypad: a letter is its
     * place on its key (s = 7777), the apostrophe its place on key 1, and two letters in a row on
     * the same key cost one more press (the "next" key, instead of waiting for the cursor). For the
     * keystrokes T9 saves ([TypingStats.Stat.SAVED_T9]).
     */
    fun multiTapPresses(word: String): Int {
        var n = 0
        var prevKey = ' '
        for (c in word) {
            val key: Char
            val place: Int
            if (c == '\'') {
                key = '1'; place = PUNCT.indexOf("'") + 1
            } else {
                val d = digitOf[c]
                if (d == null) { n++; prevKey = ' '; continue }
                key = d; place = keys[d]!!.indexOf(c) + 1
            }
            if (key == prevKey) n++
            n += place
            prevKey = key
        }
        return n
    }

    data class Result(
        /** words whose sequence is exactly the typed one, best first */
        val exact: List<String>,
        /** longer words that start with the sequence, best first */
        val longer: List<String>,
        /** what to show while typing: the best exact word, or the start of the best longer word */
        val shown: String,
    )

    fun lookup(seq: String, limit: Int = 8): Result = synchronized(dict) {
        ensureIndex()
        val exact = ArrayList<Pair<String, Float>>()
        val longer = ArrayList<Pair<String, Float>>()
        var i = lowerBound(seq)
        while (i < order.size) {
            val code = codes[order[i]] ?: break
            if (!code.startsWith(seq)) break
            val id = order[i]
            val w = dict.wordAt(id)
            val r = rank(id, w) - if (code.length > seq.length) 0.03f * min(code.length - seq.length, 6) else 0f
            if (code.length == seq.length) exact += w to r else longer += w to r
            i++
        }
        exact.sortByDescending { it.second }
        longer.sortByDescending { it.second }
        // the word the user picked last time for these keys comes first, like on the old phones
        history?.t9Choice(seq)?.let { chosen ->
            val k = exact.indexOfFirst { it.first == chosen }
            if (k > 0) exact.add(0, exact.removeAt(k))
        }
        val ex = exact.take(limit).map { it.first }
        val lo = longer.take(limit).map { it.first }
        val shown = ex.firstOrNull()
            ?: lo.firstOrNull()?.substring(0, seq.length)
            ?: fallback(seq)
        Result(ex, lo, shown)
    }

    /** no word at all: the first letter of every key, so the user still sees something */
    private fun fallback(seq: String): String = seq.map { d -> keys[d]?.firstOrNull() ?: d }.joinToString("")

    private fun rank(id: Int, w: String): Float {
        var r = dict.scoreAt(id)
        val h = history ?: return r
        val n = h.count(w)
        if (n > 0) r += min(0.3f, 0.06f * n)
        if (h.isLearned(w)) r += 0.2f
        return r
    }

    private fun ensureIndex() {
        val rev = dict.revision
        if (rev == builtFor) return
        val n = dict.size
        val c = arrayOfNulls<String>(n)
        for (id in 0 until n) c[id] = if (dict.isActive(id)) digitsOf(dict.wordAt(id)) else null
        // unmappable words sort last (null), then by sequence
        order = (0 until n).sortedWith { a, b ->
            val x = c[a]; val y = c[b]
            when {
                x == null && y == null -> 0
                x == null -> 1
                y == null -> -1
                else -> x.compareTo(y)
            }
        }.toIntArray()
        codes = c
        builtFor = rev
    }

    private fun lowerBound(seq: String): Int {
        var lo = 0
        var hi = order.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val code = codes[order[mid]]
            if (code != null && code < seq) lo = mid + 1 else hi = mid
        }
        return lo
    }

    companion object {
        /** punctuation on key 1, cycled by tapping it again */
        val PUNCT = listOf(".", ",", "?", "!", "'", "-")

        fun lettersFor(lang: String): Map<Char, String> = if (lang == "tr") mapOf(
            '2' to "abcç", '3' to "def", '4' to "gğhıi", '5' to "jkl",
            '6' to "mnoö", '7' to "pqrsş", '8' to "tuüv", '9' to "wxyz",
        ) else mapOf(
            '2' to "abc", '3' to "def", '4' to "ghi", '5' to "jkl",
            '6' to "mno", '7' to "pqrs", '8' to "tuv", '9' to "wxyz",
        )
    }
}
