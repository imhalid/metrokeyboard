package com.metrokeyboard.engine

import com.metrokeyboard.keyboard.KeyboardGeometry
import java.util.TreeSet
import kotlin.math.abs
import kotlin.math.min

data class Candidate(val word: String, val rank: Float, val cost: Float, val isCompletion: Boolean)

data class SuggestResult(
    val typed: String,
    /** typed word is a dictionary or learned word */
    val typedIsWord: Boolean,
    /** what pressing space will commit instead of [typed], or null to keep it */
    val autoCorrection: String?,
    /** ordered candidates, already in the typed word's case */
    val candidates: List<String>,
    /** each candidate's rank, in the same order; used to merge the languages being typed at once */
    val ranks: List<Float> = emptyList(),
) {
    companion object {
        val EMPTY = SuggestResult("", false, null, emptyList())

        /**
         * One suggestion bar out of the same word looked up in every language being typed at once.
         * Candidates merge on their ranks, which each language measures the same way (how common the
         * word is in its own list). A word that is a plain word of one language is never corrected
         * into another's: only a language that knows the word may correct it ("cok" -> "çok").
         */
        fun merge(results: List<SuggestResult>, limit: Int): SuggestResult {
            val usable = results.filter { it.typed.isNotEmpty() }
            if (usable.size <= 1) return usable.firstOrNull() ?: EMPTY
            val typedRaw = usable.first().typed
            val typedIsWord = usable.any { it.typedIsWord }
            val source = if (typedIsWord) usable.filter { it.typedIsWord } else usable
            val correction = source
                .filter { it.autoCorrection != null }
                .maxByOrNull { it.ranks.firstOrNull() ?: Float.NEGATIVE_INFINITY }
                ?.autoCorrection

            // the best rank wins for a word more than one language offers
            val best = LinkedHashMap<String, Float>()
            for (r in usable) r.candidates.forEachIndexed { i, w ->
                val rank = r.ranks.getOrNull(i) ?: 0f
                best[w] = best[w]?.coerceAtLeast(rank) ?: rank
            }
            val head = when {
                correction != null -> listOf(correction, typedRaw)
                typedIsWord -> listOf(source.first { it.typedIsWord }.candidates.firstOrNull() ?: typedRaw)
                else -> listOf(typedRaw)
            }
            val out = ArrayList<String>(limit)
            val ranks = ArrayList<Float>(limit)
            fun add(w: String) {
                if (w in out || out.size >= limit) return
                out += w
                ranks += best[w] ?: 0f
            }
            head.forEach { add(it) }
            best.entries.sortedByDescending { it.value }.forEach { add(it.key) }
            return SuggestResult(typedRaw, typedIsWord, correction, out, ranks)
        }
    }
}

/**
 * Spelling correction and completion for tap typing.
 *
 * Every dictionary word of a similar length is compared with a weighted Damerau-Levenshtein
 * distance whose costs come from the keyboard itself: hitting a neighbouring key is cheap,
 * forgetting an accent (c/ç, s/ş, i/ı, ...) is almost free, a missing apostrophe is free-ish.
 */
class Suggester(
    val dict: WordDictionary,
    geometry: KeyboardGeometry?,
    var history: UserHistory? = null,
) {
    var geometry: KeyboardGeometry? = geometry
        set(v) {
            // proximity only depends on the layout, not on the exact pixel size
            if (field?.layout?.id != v?.layout?.id) table = null
            field = v
        }

    /** substitution costs between every pair of letters, built once per keyboard geometry */
    private var table: FloatArray? = null
    private val slot = IntArray(TABLE_CHARS) { -1 }
    private var alphabet = CharArray(0)
    // DP rows, reused (calls are serialised on the dictionary lock)
    private var rowA = FloatArray(MAX_LEN + 2)
    private var rowB = FloatArray(MAX_LEN + 2)
    private var rowC = FloatArray(MAX_LEN + 2)

    /**
     * [checked]: a spelling engine that knows (nearly) every word of the language has the last word on
     * the correction, so an unknown word may be corrected more freely than on the word list alone.
     *
     * Thread-safe: the dictionary may be read by the keyboard's worker thread and the spell checker. */
    fun suggest(typedRaw: String, limit: Int = 8, allowAutoCorrect: Boolean = true, checked: Boolean = false): SuggestResult =
        synchronized(dict) { suggestLocked(typedRaw, limit, allowAutoCorrect, checked) }

    private fun suggestLocked(typedRaw: String, limit: Int, allowAutoCorrect: Boolean, checked: Boolean): SuggestResult {
        if (typedRaw.isEmpty()) return SuggestResult.EMPTY
        val typed = dict.lower(typedRaw)
        val inDict = dict.contains(typed) || history?.isLearned(typed) == true
        val pool = HashMap<String, Candidate>()

        if (typed.all { it.isLetter() || it == '\'' }) {
            fuzzy(typed, pool)
            for (c in dict.completions(typed, 12)) {
                val extra = c.length - typed.length
                val rank = rankOf(c, 0.04f * min(extra, 6))
                val prev = pool[c]
                if (prev == null || prev.rank < rank) pool[c] = Candidate(c, rank, 0f, true)
            }
        }
        // learned words that are not in the main dictionary
        history?.learnedWords()?.forEach { w ->
            if (w != typed && w.startsWith(typed) && w !in pool) pool[w] = Candidate(w, rankOf(w, 0.1f), 0f, true)
        }

        pool.remove(typed)
        val ordered = pool.values.sortedWith(compareByDescending<Candidate> { it.rank }.thenBy { it.word })

        val correction = if (allowAutoCorrect) pickAutoCorrection(typed, inDict, ordered, checked) else null

        val out = ArrayList<String>()
        val ranks = ArrayList<Float>()
        // "nasil" next to "nasıl" is noise: one spelling per word, the first (best ranked) one wins
        // (spellings of the typed word itself are always kept: "cok" must still offer "çok")
        val folded = HashSet<String>()
        val typedFold = fold(typed)
        fun push(w: String, rank: Float) {
            val shaped = applyCase(typedRaw, dict.display(w))
            if (shaped in out || out.size >= limit) return
            val f = fold(w)
            if (f != typedFold && !folded.add(f)) return
            out += shaped
            ranks += rank
        }
        val typedRank = rankOf(typed, 0f)
        if (correction != null) {
            push(correction, ordered.firstOrNull { it.word == correction }?.rank ?: rankOf(correction, 0f))
            if (typedRaw !in out) { out += typedRaw; ranks += typedRank }
        } else if (inDict) {
            push(typed, typedRank)
        } else {
            out += typedRaw
            ranks += typedRank
        }
        for (c in ordered) push(c.word, c.rank)
        return result(typedRaw, inDict, correction, out, ranks)
    }

    private fun result(typedRaw: String, inDict: Boolean, correction: String?, out: List<String>, ranks: List<Float> = emptyList()) =
        SuggestResult(typedRaw, inDict, correction?.let { applyCase(typedRaw, dict.display(it)) }, out, ranks)

    private fun pickAutoCorrection(typed: String, inDict: Boolean, ordered: List<Candidate>, checked: Boolean): String? {
        if (history?.isProtected(typed) == true) return null
        if (!typed.all { it.isLetter() || it == '\'' }) return null
        if (inDict) {
            // the typed word exists but is rare, while its accented twin is common: "cok" -> "çok"
            val typedScore = dict.score(typed)
            val accented = ordered.firstOrNull { !it.isCompletion && it.cost <= ACCENT_COST * 3 && isAccentVariant(typed, it.word) }
            if (accented != null && dict.score(accented.word) >= typedScore + 0.3f) return accented.word
            // the word list comes from real-world text, so it contains rare misspellings ("helo", "realy",
            // "tommorow"): a rare word one cheap slip away from a common one is treated as that slip
            // a word the user keeps writing as it is (2+ times) is theirs, however rare
            val ownWord = history?.isLearned(typed) == true || (history?.count(typed) ?: 0) >= 2
            if (typedScore < RARE && !ownWord && typed.length >= 3) {
                val maxCost = if (typedScore < VERY_RARE && typed.length >= 7) 1.15f else 0.6f
                val fix = ordered.firstOrNull { !it.isCompletion && it.cost <= maxCost && dict.score(it.word) >= typedScore + 0.3f }
                // a rare "word" that starts a common one is usually that word cut short ("gove" -> government)
                val startsCommon = ordered.any { it.isCompletion && dict.score(it.word) >= 0.55f }
                if (fix != null && (!startsCommon || addsOnlyMarks(typed, fix))) return fix.word
            }
            // English "i" -> "I"
            val shown = dict.display(typed)
            return if (shown != typed) typed else null
        }
        if (typed.length < 2) return null
        // a missing last letter is only filled in when that word is the obvious completion ("becaus")
        val topCompletion = ordered.firstOrNull { it.isCompletion }
        val best = ordered.firstOrNull {
            !it.isCompletion || (it === topCompletion && it.word.length == typed.length + 1)
        } ?: return null
        // the user stopped in the middle of a longer word ("keyb", "merh", "tomo"): leave it as typed
        // rather than turning it into a different short word ("key", "meth", "too")
        if (!best.isCompletion) {
            if (best.cost > 0.6f && typed.startsWith(best.word)) return null
            // a missing apostrophe or accent ("im" -> I'm, "cant" -> can't) is always fixed
            if (!addsOnlyMarks(typed, best) && isStartOfCommonWord(ordered, best.word)) return null
        }
        val cost = if (best.isCompletion) 1f else best.cost
        val learned = history?.isLearned(best.word) == true
        // missing accents and apostrophes are the one thing that is almost never a different word
        if (!best.isCompletion && addsOnlyMarks(typed, best)) return best.word.takeIf { learned || dict.score(it) >= 0.2f }
        // The typed word is unknown, which does not make it wrong: the list has no room for every name,
        // inflection and rare word. A wrong correction costs more than a missed one (the bar still
        // offers the word), so only a slip that is small for the word's length is corrected ...
        val maxCost = when {
            typed.length <= 3 -> 0.65f
            typed.length <= 5 -> 1.0f
            checked -> 1.35f
            else -> 1.25f
        }
        if (cost > maxCost) return null
        // ... into a word common enough to be what was meant (the bigger the change, the more common) ...
        val far = cost > 0.75f
        val common = if (checked) (if (far) 0.45f else 0.35f) else (if (far) 0.52f else 0.45f)
        if (!learned && dict.score(best.word) < common) return null
        // ... that no other word competes with ...
        val margin = if (checked) 0.04f else 0.07f
        if (ordered.any { it !== best && !it.isCompletion && it.rank > best.rank - margin && it.cost <= best.cost + 0.3f }) return null
        // ... and never a Turkish word into the same stem with another ending
        if (!checked && !learned && !best.isCompletion && dict.language == "tr" && changesEnding(typed, best.word)) return null
        return best.word
    }

    /**
     * the fix only puts back what is easy to leave out: an apostrophe ("im" -> I'm) or accents
     * ("cok" -> çok). Taking accents away ("söy" -> soy) does not count.
     */
    private fun addsOnlyMarks(typed: String, fix: Candidate): Boolean {
        if (fix.cost > NEAR_IDENTICAL) return false
        val w = fix.word
        if (w.replace("'", "") == typed) return true
        if (w.length != typed.length) return false
        for (i in typed.indices) {
            val a = typed[i]
            val b = w[i]
            if (a != b && (KeyboardGeometry.baseLetter(b) == b || KeyboardGeometry.baseLetter(a) != a)) return false
        }
        return true
    }

    /**
     * Only the ending differs, both ways a possible inflection of one stem ("götüreceğimi" next to
     * "götüreceğini"): Turkish has far more endings than any word list, so the typed one is likely meant.
     * A swap or an extra letter is a slip wherever it is.
     */
    private fun changesEnding(typed: String, fix: String): Boolean {
        var p = 0
        while (p < typed.length && p < fix.length && typed[p] == fix[p]) p++
        if (p < 3 || p < typed.length - ENDING) return false
        val a = typed.substring(p)
        val b = fix.substring(p)
        if (a.length == b.length && a.toCharArray().sorted() == b.toCharArray().sorted()) return false
        return a.length <= b.length
    }

    /** some completion of the typed letters is common, and at least about as common as [fix] */
    private fun isStartOfCommonWord(ordered: List<Candidate>, fix: String): Boolean {
        val fixScore = dict.score(fix)
        return ordered.any { it.isCompletion && dict.score(it.word).let { s -> s >= 0.6f || (s >= 0.5f && s >= fixScore - 0.15f) } }
    }

    private fun isAccentVariant(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        for (i in a.indices) if (a[i] != b[i] && KeyboardGeometry.baseLetter(a[i]) != KeyboardGeometry.baseLetter(b[i])) return false
        return true
    }

    private fun rankOf(word: String, cost: Float): Float {
        var r = dict.score(word) - COST_WEIGHT * cost
        val h = history
        if (h != null) {
            val n = h.count(word)
            if (n > 0) r += min(0.2f, 0.04f * n)
            if (h.isLearned(word) && !dict.contains(word)) r += 0.35f
        }
        return r
    }

    /**
     * Compares the typed word with every plausible dictionary word. Words are walked in alphabetical
     * order, so the distance rows of a shared prefix are computed once (like walking a trie), and a
     * prefix that is already too far from the typed word rules out every word that starts with it.
     */
    private fun fuzzy(typed: String, pool: HashMap<String, Candidate>) {
        val n = typed.length
        if (n > MAX_LEN) return
        ensureTable()
        val t0 = typed[0]
        val t1 = if (n > 1) typed[1] else '\u0000'
        // which first letters are worth a look: same, accent twin, neighbouring key, or swapped/extra first letter
        val okFirst = BooleanArray(alphabet.size)
        for ((k, c) in alphabet.withIndex()) okFirst[k] = c == t0 || c == t1 || subCost(t0, c) <= 0.6f
        val window = if (n <= 2) 1 else 2
        val minLen = (n - window).coerceAtLeast(1)
        val maxLen = n + window
        val stride = n + 1
        val d = matrix
        // row 0: the typed letters all deleted
        d[0] = 0f
        for (j in 1..n) d[j] = d[j - 1] + deleteCost(typed, j - 1)

        val ids = dict.alphabeticalIds()
        // only the blocks worth reading: words starting with a plausible letter, and for every other
        // letter x the words starting with x + typed[0] (the first letter was left out)
        val starts = TreeSet<Char>()
        for (c in alphabet) starts += c
        starts += t0
        val ranges = ArrayList<IntArray>()
        for (c in starts) {
            val si = if (c.code < TABLE_CHARS) slot[c.code] else -1
            val p = if (c == t0 || (si >= 0 && okFirst[si])) c.toString() else "$c$t0"
            val from = dict.lowerBound(p)
            val to = dict.lowerBound(p + '\uFFFF')
            if (to > from) ranges += intArrayOf(from, to)
        }
        var prev = ""           // the word whose rows are in the matrix
        var valid = 0           // rows 0..valid of [prev] are computed
        var dead = -1           // rows of [prev] beyond this prefix length are all over the bound
        for (range in ranges) {
          var pos = range[0]
          val end = range[1]
          while (pos < end) {
            val id = ids[pos]
            val w = dict.wordAt(id)
            val m = w.length
            pos++
            // shared prefix with the previous word: its rows can be reused
            var k = 0
            val lim = min(min(prev.length, m), valid)
            while (k < lim && prev[k] == w[k]) k++
            if (dead in 1..k) {
                // every word with this prefix is hopeless: jump past them all
                pos = maxOf(pos, dict.lowerBound(prev.substring(0, dead) + '\uFFFF'))
                continue
            }
            if (k >= maxLen && m > maxLen) {
                // longer than any candidate, and the rows that matter are already done
                pos = maxOf(pos, dict.lowerBound(prev.substring(0, maxLen) + '\uFFFF'))
                continue
            }
            if (m < minLen && k >= m) continue  // too short, and nothing new to compute
            val w0 = w[0]
            val si = if (w0.code < TABLE_CHARS) slot[w0.code] else -1
            if (!((si >= 0 && okFirst[si]) || w0 == t0 || (m > 1 && w[1] == t0))) continue
            dead = -1
            val top = min(m, maxLen)
            // min of the last reused row, for the transposition-aware cut below
            var lastMin = Float.MAX_VALUE
            val r0 = k * stride
            for (j in 0..n) if (d[r0 + j] < lastMin) lastMin = d[r0 + j]
            var i = k + 1
            while (i <= top) {
                val cb = w[i - 1]
                val row = i * stride
                val up = row - stride
                val ins = insertCost(w, i - 1)
                d[row] = d[up] + ins
                var rowMin = d[row]
                for (j in 1..n) {
                    val ca = typed[j - 1]
                    var best = d[up + j - 1] + subCost(ca, cb)
                    val del = d[row + j - 1] + deleteCost(typed, j - 1)
                    if (del < best) best = del
                    val insC = d[up + j] + ins
                    if (insC < best) best = insC
                    if (i > 1 && j > 1 && ca == w[i - 2] && typed[j - 2] == cb && ca != cb) {
                        val tr = d[up - stride + j - 2] + TRANSPOSE_COST
                        if (tr < best) best = tr
                    }
                    d[row + j] = best
                    if (best < rowMin) rowMin = best
                }
                // a swap can jump back to the row before, so both rows must be over the bound
                if (rowMin > MAX_COST && lastMin + TRANSPOSE_COST > MAX_COST) { dead = i; break }
                lastMin = rowMin
                i++
            }
            prev = w
            valid = if (dead > 0) dead else top
            if (dead > 0 || m < minLen || m > maxLen) continue
            val cost = d[m * stride + n]
            if (cost <= MAX_COST) pool[w] = Candidate(w, rankOfId(id, w, cost), cost, false)
          }
        }
    }

    private val matrix = FloatArray((MAX_LEN + 3) * (MAX_LEN + 1))

    private fun rankOfId(id: Int, word: String, cost: Float): Float {
        var r = dict.scoreAt(id) - COST_WEIGHT * cost
        val h = history
        if (h != null) {
            val c = h.count(word)
            if (c > 0) r += min(0.2f, 0.04f * c)
        }
        return r
    }

    private fun ensureTable() {
        if (table != null) return
        val chars = LinkedHashSet<Char>()
        for (len in 1..MAX_LEN) for (id in dict.idsOfLength(len)) for (c in dict.wordAt(id)) if (c.code < TABLE_CHARS) chars += c
        geometry?.letterKeys?.forEach { k -> k.def.output.firstOrNull()?.let { if (it.code < TABLE_CHARS) chars += it } }
        alphabet = chars.toCharArray()
        slot.fill(-1)
        alphabet.forEachIndexed { i, c -> slot[c.code] = i }
        val n = alphabet.size
        val t = FloatArray(n * n)
        for (i in 0 until n) for (j in 0 until n) t[i * n + j] = computeSubCost(alphabet[i], alphabet[j])
        table = t
    }

    /** Weighted restricted Damerau-Levenshtein with early exit once every path exceeds [bound]. */
    fun distance(a: String, b: String, bound: Float): Float {
        val n = a.length
        val m = b.length
        if (abs(n - m) > 3) return Float.MAX_VALUE
        if (m > MAX_LEN || n > MAX_LEN) return Float.MAX_VALUE
        var prev2 = rowA
        var prev = rowB
        var cur = rowC
        prev[0] = 0f
        for (j in 1..m) prev[j] = prev[j - 1] + insertCost(b, j - 1)
        for (i in 1..n) {
            val ca = a[i - 1]
            cur[0] = prev[0] + deleteCost(a, i - 1)
            var rowMin = cur[0]
            for (j in 1..m) {
                val cb = b[j - 1]
                var best = prev[j - 1] + subCost(ca, cb)
                val del = prev[j] + deleteCost(a, i - 1)
                if (del < best) best = del
                val ins = cur[j - 1] + insertCost(b, j - 1)
                if (ins < best) best = ins
                if (i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb && ca != cb) {
                    val tr = prev2[j - 2] + TRANSPOSE_COST
                    if (tr < best) best = tr
                }
                cur[j] = best
                if (best < rowMin) rowMin = best
            }
            if (rowMin > bound) return Float.MAX_VALUE
            val t = prev2; prev2 = prev; prev = cur; cur = t
        }
        return prev[m]
    }

    /** cost of a letter that is in the word but was not typed */
    private fun insertCost(b: String, j: Int): Float = when {
        b[j] == '\'' -> 0.15f
        j > 0 && b[j] == b[j - 1] -> 0.55f  // missed a double letter: "leter" -> "letter"
        else -> 1f
    }

    /** cost of a typed letter that is not in the word */
    private fun deleteCost(a: String, i: Int): Float = when {
        a[i] == '\'' -> 0.3f
        i > 0 && a[i] == a[i - 1] -> 0.55f  // key bounced: "helllo"
        // the finger caught the key next to the one it pressed: "helklo"
        i > 0 && subCost(a[i], a[i - 1]) == 0.6f || i + 1 < a.length && subCost(a[i], a[i + 1]) == 0.6f -> 0.7f
        else -> 1f
    }

    private fun subCost(x: Char, y: Char): Float {
        if (x == y) return 0f
        val t = table
        if (t != null && x.code < TABLE_CHARS && y.code < TABLE_CHARS) {
            val i = slot[x.code]
            val j = slot[y.code]
            if (i >= 0 && j >= 0) return t[i * alphabet.size + j]
        }
        return computeSubCost(x, y)
    }

    private fun computeSubCost(x: Char, y: Char): Float {
        if (x == y) return 0f
        if (KeyboardGeometry.baseLetter(x) == KeyboardGeometry.baseLetter(y)) return ACCENT_COST
        val d = geometry?.keyDistance(x, y) ?: return 1f
        return when {
            d <= 1.15f -> 0.6f
            d <= 1.65f -> 0.85f
            else -> 1f
        }
    }

    private fun fold(w: String): String {
        val b = StringBuilder(w.length)
        for (c in w) b.append(KeyboardGeometry.baseLetter(c))
        return b.toString()
    }

    /** "Teh" -> "The", "TEH" -> "THE", "teh" -> "the" (but dictionary display forms like "I" win). */
    fun applyCase(typed: String, word: String): String {
        if (typed.isEmpty() || word.isEmpty()) return word
        val letters = typed.filter { it.isLetter() }
        if (letters.length > 1 && letters.all { it.isUpperCase() }) return word.uppercase(dict.locale)
        if (typed[0].isUpperCase()) return word.substring(0, 1).uppercase(dict.locale) + word.substring(1)
        return word
    }

    companion object {
        const val MAX_COST = 2.0f
        const val ACCENT_COST = 0.2f
        const val TRANSPOSE_COST = 0.5f
        const val COST_WEIGHT = 0.55f
        const val RARE = 0.47f
        const val VERY_RARE = 0.36f
        /** letters at the end of a Turkish word that may be another suffix */
        const val ENDING = 4
        const val MAX_LEN = 30
        /** an apostrophe or one accent away */
        const val NEAR_IDENTICAL = 0.3f
        /** Latin, Latin-1 and Latin Extended-A/B: every letter of the shipped languages */
        const val TABLE_CHARS = 0x250
    }
}
