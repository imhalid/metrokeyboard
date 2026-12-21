package com.metrokeyboard.engine

import java.io.BufferedReader
import java.io.InputStream
import java.util.Locale
import kotlin.math.ln
import kotlin.math.max

/**
 * In-memory frequency dictionary. Words are stored lowercase (with the language's own case rules,
 * so Turkish "I" is "ı"). Frequencies are turned into a 0..1 log score.
 */
class WordDictionary(val language: String) {
    val locale: Locale = localeFor(language)

    private val index = HashMap<String, Int>(65_536)
    private val words = ArrayList<String>(60_000)
    private val scores = ArrayList<Float>(60_000)
    /** words grouped by length for the fuzzy search */
    private val byLength = HashMap<Int, MutableList<Int>>()
    /** words grouped by (first letter, last letter) for the gesture decoder */
    private val byEnds = HashMap<Long, MutableList<Int>>()
    /** word ids in alphabetical order, for prefix lookups */
    private var sortedIds = IntArray(0)
    private var maxLog = 1.0

    val size get() = words.size

    fun load(input: InputStream) {
        val raw = ArrayList<Pair<String, Long>>(60_000)
        input.bufferedReader(Charsets.UTF_8).use { r: BufferedReader ->
            r.forEachLine { line ->
                val tab = line.indexOf('\t')
                if (tab > 0) {
                    raw += line.substring(0, tab) to (line.substring(tab + 1).trim().toLongOrNull() ?: 1L)
                }
            }
        }
        loadEntries(raw)
    }

    fun loadEntries(entries: List<Pair<String, Long>>) {
        maxLog = max(1.0, entries.maxOfOrNull { ln(it.second.toDouble() + 1) } ?: 1.0)
        for ((w, c) in entries) add(w, (ln(c.toDouble() + 1) / maxLog).toFloat())
        rebuildSorted()
    }

    /** @param copy replace the lookup lists instead of editing them (a word added while readers may hold them) */
    private fun add(rawWord: String, score: Float, copy: Boolean = false) {
        val w = lower(rawWord)
        if (w.isEmpty()) return
        val existing = index[w]
        if (existing != null) {
            if (score > scores[existing]) scores[existing] = score
            return
        }
        val id = words.size
        words += w
        scores += score
        index[w] = id
        val first = w.first()
        val last = w.last { it != '\'' }
        val key = endsKey(first, last)
        if (copy) {
            byLength[w.length] = ArrayList(byLength[w.length].orEmpty()).apply { add(id) }
            byEnds[key] = ArrayList(byEnds[key].orEmpty()).apply { add(id) }
        } else {
            byLength.getOrPut(w.length) { ArrayList() } += id
            byEnds.getOrPut(key) { ArrayList() } += id
        }
    }

    /** ids of the words added by [addUserWord] (not from the word list), still in the dictionary */
    private val userIds = HashSet<Int>()

    /** changes whenever a word is added or removed (indexes built over the ids compare it) */
    @Volatile var revision = 0
        private set

    /** false for the slot of a user word that was removed again */
    fun isActive(id: Int): Boolean = index[words[id]] == id

    /**
     * User-learned words join the dictionary with a modest frequency. Like [removeUserWord] it
     * replaces the lookup lists, so a search going on meanwhile (the suggestion thread) isn't disturbed.
     */
    fun addUserWord(word: String, score: Float = 0.45f) = synchronized(this) {
        val before = words.size
        add(word, score, copy = true)
        if (words.size != before) {
            userIds += before
            revision++
            // slot the new id into alphabetical order instead of re-sorting everything
            val w = words[before]
            var lo = 0
            var hi = sortedIds.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (words[sortedIds[mid]] < w) lo = mid + 1 else hi = mid
            }
            val next = IntArray(sortedIds.size + 1)
            System.arraycopy(sortedIds, 0, next, 0, lo)
            next[lo] = before
            System.arraycopy(sortedIds, lo, next, lo + 1, sortedIds.size - lo)
            sortedIds = next
        }
    }

    /**
     * Takes a word added by [addUserWord] out of the dictionary again (words of the word list stay).
     * Its slot is left unused; the lookup lists are replaced, not edited, so a reader holding the
     * old ones is not disturbed.
     * @return true when the word was removed
     */
    fun removeUserWord(word: String): Boolean = synchronized(this) {
        val w = lower(word)
        val id = index[w] ?: return false
        if (id !in userIds) return false
        userIds -= id
        index.remove(w)
        byLength[w.length]?.let { l -> byLength[w.length] = l.filter { it != id }.toMutableList() }
        val key = endsKey(w.first(), w.last { it != '\'' })
        byEnds[key]?.let { l -> byEnds[key] = l.filter { it != id }.toMutableList() }
        sortedIds = sortedIds.filter { it != id }.toIntArray()
        revision++
        true
    }

    private fun rebuildSorted() {
        val order = words.toTypedArray()
        val ids = HashMap<String, Int>(order.size * 2)
        order.forEachIndexed { i, w -> ids[w] = i }
        order.sort()
        sortedIds = IntArray(order.size) { ids[order[it]]!! }
    }

    fun contains(word: String): Boolean = synchronized(this) { index.containsKey(lower(word)) }

    fun score(word: String): Float = synchronized(this) { index[lower(word)]?.let { scores[it] } ?: 0f }

    fun wordAt(id: Int) = words[id]
    /** every word id in alphabetical order (do not modify) */
    fun alphabeticalIds(): IntArray = sortedIds

    /** position in [alphabeticalIds] of the first word >= [s] */
    fun lowerBound(s: String): Int {
        var lo = 0
        var hi = sortedIds.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (words[sortedIds[mid]] < s) lo = mid + 1 else hi = mid
        }
        return lo
    }
    fun scoreAt(id: Int) = scores[id]

    fun idsOfLength(len: Int): List<Int> = byLength[len].orEmpty()

    fun idsWithEnds(first: Char, last: Char): List<Int> = byEnds[endsKey(first, last)].orEmpty()

    /** Words starting with [prefix] (excluding the prefix itself), most frequent first. */
    fun completions(prefix: String, limit: Int): List<String> {
        val p = lower(prefix)
        if (p.isEmpty() || limit <= 0) return emptyList()
        // first id whose word is >= p
        var lo = 0
        var hi = sortedIds.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (words[sortedIds[mid]] < p) lo = mid + 1 else hi = mid
        }
        // keep the best [limit] by score without sorting the whole range (one-letter prefixes match thousands)
        val bestIds = IntArray(limit)
        val bestScores = FloatArray(limit) { -1f }
        var count = 0
        var i = lo
        while (i < sortedIds.size) {
            val id = sortedIds[i]
            val w = words[id]
            if (!w.startsWith(p)) break
            i++
            if (w.length == p.length) continue
            val sc = scores[id]
            if (count < limit) {
                var k = count++
                while (k > 0 && bestScores[k - 1] < sc) { bestScores[k] = bestScores[k - 1]; bestIds[k] = bestIds[k - 1]; k-- }
                bestScores[k] = sc; bestIds[k] = id
            } else if (sc > bestScores[limit - 1]) {
                var k = limit - 1
                while (k > 0 && bestScores[k - 1] < sc) { bestScores[k] = bestScores[k - 1]; bestIds[k] = bestIds[k - 1]; k-- }
                bestScores[k] = sc; bestIds[k] = id
            }
        }
        return (0 until count).map { words[bestIds[it]] }
    }

    fun lower(s: String): String = s.lowercase(locale)

    /** The form a dictionary word is shown in: English "i", "i'm" ... are always capitalised. */
    fun display(word: String): String =
        if (language == "en" && (word == "i" || word.startsWith("i'"))) "I" + word.substring(1) else word

    private fun endsKey(a: Char, b: Char): Long = (a.code.toLong() shl 32) or b.code.toLong()

    companion object {
        fun localeFor(language: String): Locale = when (language) {
            "tr" -> Locale.forLanguageTag("tr-TR")
            else -> Locale.US
        }
    }
}
