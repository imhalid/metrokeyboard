package com.metrokeyboard.engine.tinyfix.morphology

import com.metrokeyboard.engine.tinyfix.Turkish
import com.metrokeyboard.engine.tinyfix.Turkish.lowerTr
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.computeNextPhoneticAttrs
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.generateSurface
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.surfaceCacheKey

/**
 * Port of tinyfix-tr src/morphology/fuzzy.ts: error-tolerant morphological search over the stem index + morphotactics
 * graph. Finds valid Turkish words within 1 or 2 mark-folded Damerau-Levenshtein edits (plus Turkish mark
 * restoration), including unseen inflected forms ("duzenblemiyor" -> "düzenlemiyor").
 *
 * Result order is part of the contract (the corrector's candidate map order breaks ties): the stem trie is built in
 * stem-index insertion order, DFS order and budgets follow the TypeScript exactly. Not thread-safe (DP slab, cache,
 * shared surface caches).
 */
data class FuzzyMorphCandidate(
    /** Morphologically valid lowercase Turkish word. */
    val word: String,
    /** Mark-folded Damerau-Levenshtein edit distance (0 = mark restoration only, 1 or 2 = edits). */
    val foldedEdits: Int,
    /** Rich Turkish Q-keyboard + mark-loss edit cost. */
    val editCost: Double,
)

object FuzzyCost {
    private const val VOWELS = "aeıioöuü"
    private val VOICING_PAIRS = setOf("dt", "td", "bp", "pb", "cç", "çc", "gk", "kg", "gğ", "ğg")
    private val MARK_RESTORE_PAIRS = setOf("cç", "gğ", "iı", "oö", "sş", "uü")
    private val MARK_STRIP_PAIRS = setOf("çc", "ğg", "ıi", "öo", "şs", "üu")
    private const val TURKISH_MARKS = "çğıöşü"

    internal fun isVowel(c: Char) = VOWELS.indexOf(c) >= 0

    private fun near(a: Char, b: Char) = Turkish.areNearKeys(a.toString(), b.toString())

    private fun charSubCost(typedCh: Char, candCh: Char, typedIndex: Int): Double {
        if (typedCh == candCh) return 0.0
        val pair = "$typedCh$candCh"
        if (pair in MARK_RESTORE_PAIRS || (typedIndex == 0 && typedCh == 'ı' && candCh == 'i')) return 0.35
        if (pair in MARK_STRIP_PAIRS) return 1.25
        val lead = if (typedIndex == 0) 0.45 else 0.0
        if (near(typedCh, candCh)) return 0.8 + lead
        if (isVowel(typedCh) && isVowel(candCh)) return 1.1 + lead
        if (pair in VOICING_PAIRS) return 1.25 + lead
        return 1.8 + lead
    }

    /**
     * Turkish Q-keyboard + mark-loss + transposition edit cost between [typed] and [cand]. Lower is closer: ~0.35 for
     * a missing Turkish mark, ~0.6-0.95 for a single typo, ~1.2-1.8 for two errors.
     */
    fun turkishEditCost(typed: String, cand: String): Double {
        val m = typed.length
        val n = cand.length
        if (m == 0) return n.toDouble()
        if (n == 0) return m.toDouble()
        if (typed == cand) return 0.0

        val stride = n + 1
        val dp = DoubleArray((m + 1) * stride)
        for (i in 1..m) {
            val ch = typed[i - 1]
            val prev = if (i > 1) typed[i - 2] else null
            val next = if (i < m) typed[i] else null
            val isDup = ch == prev || ch == next
            val isNear = (prev != null && near(ch, prev)) || (next != null && near(ch, next))
            val delCost = if (isDup) 0.65 else if (isNear) 0.85 else if (TURKISH_MARKS.indexOf(ch) >= 0) 2.4 else 1.9
            dp[i * stride] = dp[(i - 1) * stride] + delCost + (if (i == 1) 0.45 else 0.0)
        }
        for (j in 1..n) {
            val ch = cand[j - 1]
            val isDup = j > 1 && ch == cand[j - 2]
            val insCost = if (isDup) 0.65 else 0.95
            dp[j] = dp[j - 1] + insCost + (if (j == 1) 0.45 else 0.0)
        }

        for (i in 1..m) {
            val tc = typed[i - 1]
            val tPrev = if (i > 1) typed[i - 2] else null
            val tNext = if (i < m) typed[i] else null
            val isDupDel = tc == tPrev || tc == tNext
            val isNearDel = (tPrev != null && near(tc, tPrev)) || (tNext != null && near(tc, tNext))
            val delCost = (if (isDupDel) 0.65 else if (isNearDel) 0.85 else if (TURKISH_MARKS.indexOf(tc) >= 0) 2.4 else 1.9) +
                (if (i == 1) 0.45 else 0.0)
            val rowOff = i * stride
            val prevOff = (i - 1) * stride

            for (j in 1..n) {
                val cc = cand[j - 1]
                val sub = dp[prevOff + j - 1] + charSubCost(tc, cc, i - 1)
                val del = dp[prevOff + j] + delCost

                val betweenConsonants = tNext != null && !isVowel(tc) && !isVowel(tNext)
                val isDupIns = cc == tc || cc == tNext
                val insBase = if (betweenConsonants && isVowel(cc)) 0.6 else if (isDupIns) 0.65 else 0.95
                val ins = dp[rowOff + j - 1] + insBase

                var best = if (sub < del) (if (sub < ins) sub else ins) else if (del < ins) del else ins

                if (i >= 2 && j >= 2) {
                    val tcPrev = typed[i - 2]
                    val ccPrev = cand[j - 2]
                    val c1 = charSubCost(tcPrev, cc, i - 2)
                    val c2 = charSubCost(tc, ccPrev, i - 1)
                    if (c1 <= 0.35 && c2 <= 0.35) {
                        val trans = dp[(i - 2) * stride + j - 2] + 0.7 + c1 + c2 + (if (i == 2) 0.35 else 0.0)
                        if (trans < best) best = trans
                    }
                }

                dp[rowOff + j] = best
            }
        }
        return dp[m * stride + n]
    }
}

class FuzzyMorphSearch(stemIndex: StemIndex, private val analyzer: MorphologicalAnalyzer, private val prior: MorphPrior?) {
    private class TrieNode {
        val keys = ArrayList<Int>()
        val children = ArrayList<TrieNode>()
        var stems: ArrayList<StemTransition>? = null
    }

    private class ExactNode(
        prev: PathNode?, stemTransition: StemTransition, state: MorphemeState, surface: String, pos: Int,
        inputLength: Int, phonetic: Int, depth: Int, hasSurface: Boolean, hasDerivation: Boolean,
        currentGroupHasSurface: Boolean, lastDerivation: MorphemeState?,
        @JvmField val word: String,
        @JvmField val derivCount: Int,
    ) : PathNode(
        prev, stemTransition, state, surface, pos, inputLength, phonetic, depth, hasSurface, hasDerivation,
        currentGroupHasSurface, lastDerivation,
    )

    private class FuzzyNode(
        prev: PathNode?, stemTransition: StemTransition, state: MorphemeState, surface: String, pos: Int,
        inputLength: Int, phonetic: Int, depth: Int, hasSurface: Boolean, hasDerivation: Boolean,
        currentGroupHasSurface: Boolean, lastDerivation: MorphemeState?,
        @JvmField val word: String,
        @JvmField val row: IntArray,
        @JvmField val prevRow: IntArray?,
        @JvmField val lastCode: Int,
        @JvmField val derivCount: Int,
    ) : PathNode(
        prev, stemTransition, state, surface, pos, inputLength, phonetic, depth, hasSurface, hasDerivation,
        currentGroupHasSurface, lastDerivation,
    )

    private class StemHit(
        val st: StemTransition,
        val row: IntArray,
        val prevRow: IntArray?,
        val lastCode: Int,
        val bestDist: Int,
        val lemmaScore: Double,
    )

    private val root = TrieNode()
    // Uint8Array in TS; every cell read in a search is written earlier in the same search and values stay < 256.
    private val dpSlab = IntArray((MAX_WORD_LEN + 6) * (MAX_WORD_LEN + 2))
    private val wordCodes = IntArray(MAX_WORD_LEN)
    private val cache = HashMap<String, List<FuzzyMorphCandidate>>()

    init {
        for ((surface, entry) in stemIndex.stems) {
            if (surface.isEmpty() || surface.length > MAX_WORD_LEN) continue
            var node = root
            var ok = true
            for (i in surface.indices) {
                val code = foldCode(surface[i])
                if (code >= 26) {
                    ok = false
                    break
                }
                val keys = node.keys
                var idx = -1
                for (k in keys.indices) {
                    if (keys[k] == code) {
                        idx = k
                        break
                    }
                }
                if (idx == -1) {
                    val next = TrieNode()
                    keys.add(code)
                    node.children.add(next)
                    node = next
                } else {
                    node = node.children[idx]
                }
            }
            if (!ok) continue
            val stems = node.stems ?: ArrayList<StemTransition>().also { node.stems = it }
            if (entry is ArrayList<*>) {
                for (e in entry) stems.add(e as StemTransition)
            } else {
                stems.add(entry as StemTransition)
            }
        }
    }

    /**
     * Valid Turkish words within [maxEdits] (1 or 2) mark-folded Damerau-Levenshtein edits of [form], verified with
     * analyzer.isWord() and sorted by editCost ascending (then foldedEdits).
     */
    fun search(form: String, maxEdits: Int = 1, maxResults: Int = 40): List<FuzzyMorphCandidate> {
        val word = lowerTr(form)
        val L = word.length
        if (L < 3 || L > MAX_WORD_LEN - 4) return emptyList()

        val cacheKey = "$maxEdits:$word"
        val cached = cache[cacheKey]
        if (cached != null) return if (cached.size <= maxResults) cached else cached.subList(0, maxResults)

        val wCodes = wordCodes
        for (i in 0 until L) wCodes[i] = foldCode(word[i])

        val stride = L + 1
        val slab = dpSlab
        for (j in 0..L) slab[j] = j

        val stemHits = ArrayList<StemHit>()
        val maxStemDepth = minOf(L + maxEdits, MAX_WORD_LEN)

        fun dfsTrie(node: TrieNode, depth: Int, lastCode: Int) {
            val rowOff = depth * stride
            val nodeStems = node.stems
            if (nodeStems != null && depth >= 1) {
                val loJ = if (depth > maxEdits) depth - maxEdits else 0
                val hiJ = if (depth + maxEdits < L) depth + maxEdits else L
                var best = maxEdits + 1
                for (j in loJ..hiJ) {
                    val v = slab[rowOff + j]
                    if (v < best) best = v
                }
                if (best <= maxEdits && (depth >= 2 || slab[rowOff + 1] == 0)) {
                    val rowCopy = slab.copyOfRange(rowOff, rowOff + stride)
                    val prevCopy = if (depth > 0) slab.copyOfRange((depth - 1) * stride, depth * stride) else null
                    for (st in nodeStems) {
                        val lemmaScore = prior?.stemTotal(st.item.root) ?: 0.0
                        stemHits.add(StemHit(st, rowCopy, prevCopy, lastCode, best, lemmaScore))
                    }
                }
            }

            if (depth >= maxStemDepth) return
            val nextDepth = depth + 1
            val nextOff = nextDepth * stride
            val prevOff = (depth - 1) * stride
            val loJ = if (nextDepth > maxEdits + 1) nextDepth - maxEdits - 1 else 1
            val hiJ = if (nextDepth + maxEdits + 1 < L) nextDepth + maxEdits + 1 else L

            val keys = node.keys
            val children = node.children
            for (k in keys.indices) {
                val code = keys[k]
                slab.fill(INF_DIST, nextOff, nextOff + stride)
                if (loJ == 1) slab[nextOff] = nextDepth

                var minVal = nextDepth
                for (j in loJ..hiJ) {
                    val sub = slab[rowOff + j - 1] + (if (wCodes[j - 1] == code) 0 else 1)
                    val del = slab[rowOff + j] + 1
                    val ins = slab[nextOff + j - 1] + 1
                    var v = if (sub < del) (if (sub < ins) sub else ins) else if (del < ins) del else ins
                    if (depth >= 1 && j >= 2 && wCodes[j - 1] == lastCode && wCodes[j - 2] == code) {
                        val trans = slab[prevOff + j - 2] + 1
                        if (trans < v) v = trans
                    }
                    slab[nextOff + j] = v
                    if (v < minVal) minVal = v
                }
                if (minVal <= maxEdits) dfsTrie(children[k], nextDepth, code)
            }
        }

        dfsTrie(root, 0, 26)

        stemHits.sortWith { a, b ->
            val d1 = a.bestDist - b.bestDist
            if (d1 != 0) return@sortWith d1
            val d2 = b.st.surface.length - a.st.surface.length
            if (d2 != 0) return@sortWith d2
            val d3 = b.lemmaScore - a.lemmaScore
            if (d3 > 0) 1 else if (d3 < 0) -1 else 0
        }

        val found = LinkedHashMap<String, Int>()
        val maxFstSteps = if (maxEdits <= 1) 1500 else 3500
        val maxStepsPerStem = if (maxEdits <= 1) 160 else 220
        val virtualInputLen = L + maxEdits + 1
        var fstSteps = 0

        fun expandExactFolded(st: StemTransition, startPosInW: Int, usedEdits: Int, stemLimit: Int) {
            val stack = ArrayList<ExactNode>()
            stack.add(
                ExactNode(null, st, st.to, st.surface, startPosInW, L, st.phonetic, 0, false, false, false, null, st.surface, 0),
            )
            while (stack.isNotEmpty() && fstSteps < stemLimit) {
                val node = stack.removeAt(stack.size - 1)
                fstSteps++
                if (node.pos == L && node.state.terminal && (node.phonetic and PA_CANNOT_TERMINATE) == 0) {
                    val prev = found[node.word]
                    if (prev == null || usedEdits < prev) found[node.word] = usedEdits
                }
                if (node.depth >= 14) continue
                val remaining = L - node.pos
                val outgoing = node.state.outgoing
                val phonetic = node.phonetic
                for (i in outgoing.indices) {
                    val tr = outgoing[i]
                    val isDeriv = tr.to.derivative
                    if (isDeriv && node.derivCount >= 2) continue
                    if (!tr.hasSurface) {
                        if (tr.condition != null && !tr.condition.invoke(node)) continue
                        if (node.depth > 4 && exceedsLocalRepeat(node, tr.to.id)) continue
                        stack.add(
                            ExactNode(
                                node, node.stemTransition, tr.to, "", node.pos, L, phonetic, node.depth + 1,
                                node.hasSurface, node.hasDerivation || isDeriv,
                                if (isDeriv) false else node.currentGroupHasSurface,
                                if (isDeriv) tr.to else node.lastDerivation,
                                node.word, node.derivCount + (if (isDeriv) 1 else 0),
                            ),
                        )
                        continue
                    }
                    if (remaining == 0 || (phonetic and tr.forbiddenPhonetic) != 0) continue
                    val surface = resolveSurface(tr, phonetic) ?: continue
                    val nextPhonetic = tr.cache.nextPhonetic[surfaceCacheKey(phonetic)]
                    val sLen = surface.length
                    if (sLen > remaining) continue
                    var matched = true
                    for (k in 0 until sLen) {
                        if (foldCode(surface[k]) != wCodes[node.pos + k]) {
                            matched = false
                            break
                        }
                    }
                    if (!matched) continue
                    if (tr.condition != null && !tr.condition.invoke(node)) continue
                    if (node.depth > 4 && exceedsLocalRepeat(node, tr.to.id)) continue
                    stack.add(
                        ExactNode(
                            node, node.stemTransition, tr.to, surface, node.pos + sLen, L, nextPhonetic, node.depth + 1,
                            true, node.hasDerivation || isDeriv, if (isDeriv) false else true,
                            if (isDeriv) tr.to else node.lastDerivation,
                            node.word + surface, node.derivCount + (if (isDeriv) 1 else 0),
                        ),
                    )
                }
            }
        }

        fun advanceOneCode(prevRow: IntArray, prevPrevRow: IntArray?, code: Int, prevCode: Int, candLen: Int): IntArray? {
            val loJ = if (candLen > maxEdits + 1) candLen - maxEdits - 1 else 1
            val hiJ = if (candLen + maxEdits + 1 < L) candLen + maxEdits + 1 else L
            val scratch = slab
            val scratchOff = (maxStemDepth + 2) * stride
            scratch.fill(INF_DIST, scratchOff, scratchOff + stride)
            if (loJ == 1) scratch[scratchOff] = candLen
            var minVal = if (candLen <= maxEdits) candLen else INF_DIST
            for (j in loJ..hiJ) {
                val sub = prevRow[j - 1] + (if (wCodes[j - 1] == code) 0 else 1)
                val del = prevRow[j] + 1
                val ins = scratch[scratchOff + j - 1] + 1
                var v = if (sub < del) (if (sub < ins) sub else ins) else if (del < ins) del else ins
                if (prevPrevRow != null && j >= 2 && prevCode < 26 && wCodes[j - 1] == prevCode && wCodes[j - 2] == code) {
                    val trans = prevPrevRow[j - 2] + 1
                    if (trans < v) v = trans
                }
                scratch[scratchOff + j] = v
                if (v < minVal) minVal = v
            }
            return if (minVal <= maxEdits) scratch.copyOfRange(scratchOff, scratchOff + stride) else null
        }

        var h = 0
        while (h < stemHits.size && fstSteps < maxFstSteps) {
            val hit = stemHits[h]
            h++
            val st = hit.st
            val stemLimit = minOf(maxFstSteps, fstSteps + maxStepsPerStem)

            if (hit.bestDist == maxEdits) {
                val sLen = st.surface.length
                val loJ = if (sLen > maxEdits) sLen - maxEdits else 0
                val hiJ = if (sLen + maxEdits < L) sLen + maxEdits else L
                var canBoundarySwap = false
                if (hit.prevRow != null && hit.lastCode < 26) {
                    var j = maxOf(1, loJ)
                    while (j <= hiJ && j < L) {
                        if (hit.prevRow[j - 1] < maxEdits && wCodes[j] == hit.lastCode) {
                            canBoundarySwap = true
                            break
                        }
                        j++
                    }
                }
                if (!canBoundarySwap) {
                    var j = loJ
                    while (j <= hiJ && fstSteps < stemLimit) {
                        if (hit.row[j] == maxEdits) expandExactFolded(st, j, maxEdits, stemLimit)
                        j++
                    }
                    continue
                }
            }

            val stack = ArrayList<FuzzyNode>()
            stack.add(
                FuzzyNode(
                    null, st, st.to, st.surface, st.surface.length, virtualInputLen, st.phonetic, 0, false, false, false,
                    null, st.surface, hit.row, hit.prevRow, hit.lastCode, 0,
                ),
            )

            while (stack.isNotEmpty() && fstSteps < stemLimit) {
                val node = stack.removeAt(stack.size - 1)
                fstSteps++

                val endDist = node.row[L]
                if (endDist <= maxEdits && node.state.terminal && (node.phonetic and PA_CANNOT_TERMINATE) == 0) {
                    val prev = found[node.word]
                    if (prev == null || endDist < prev) found[node.word] = endDist
                }

                if (node.depth >= 12) continue
                val outgoing = node.state.outgoing
                val phonetic = node.phonetic

                for (i in outgoing.indices) {
                    val tr = outgoing[i]
                    val isDeriv = tr.to.derivative
                    if (isDeriv && node.derivCount >= 2) continue

                    if (!tr.hasSurface) {
                        if (tr.condition != null && !tr.condition.invoke(node)) continue
                        if (node.depth > 4 && exceedsLocalRepeat(node, tr.to.id)) continue
                        stack.add(
                            FuzzyNode(
                                node, node.stemTransition, tr.to, "", node.pos, virtualInputLen, phonetic, node.depth + 1,
                                node.hasSurface, node.hasDerivation || isDeriv,
                                if (isDeriv) false else node.currentGroupHasSurface,
                                if (isDeriv) tr.to else node.lastDerivation,
                                node.word, node.row, node.prevRow, node.lastCode, node.derivCount + (if (isDeriv) 1 else 0),
                            ),
                        )
                        continue
                    }

                    if ((phonetic and tr.forbiddenPhonetic) != 0) continue
                    val surface = resolveSurface(tr, phonetic) ?: continue
                    val nextPhonetic = tr.cache.nextPhonetic[surfaceCacheKey(phonetic)]
                    val newLen = node.word.length + surface.length
                    if (newLen > L + maxEdits) continue

                    var curRow = node.row
                    var curPrev = node.prevRow
                    var curCode = node.lastCode
                    var curLen = node.word.length
                    var ok = true
                    for (k in surface.indices) {
                        val code = foldCode(surface[k])
                        curLen++
                        val nextRow = advanceOneCode(curRow, curPrev, code, curCode, curLen)
                        if (nextRow == null) {
                            ok = false
                            break
                        }
                        curPrev = curRow
                        curRow = nextRow
                        curCode = code
                    }
                    if (!ok) continue
                    if (tr.condition != null && !tr.condition.invoke(node)) continue
                    if (node.depth > 4 && exceedsLocalRepeat(node, tr.to.id)) continue

                    stack.add(
                        FuzzyNode(
                            node, node.stemTransition, tr.to, surface, newLen, virtualInputLen, nextPhonetic, node.depth + 1,
                            true, node.hasDerivation || isDeriv, if (isDeriv) false else true,
                            if (isDeriv) tr.to else node.lastDerivation,
                            node.word + surface, curRow, curPrev, curCode, node.derivCount + (if (isDeriv) 1 else 0),
                        ),
                    )
                }
            }
        }

        val verified = ArrayList<FuzzyMorphCandidate>()
        for ((cand, foldedEdits) in found) {
            if (cand == word || Math.abs(cand.length - L) > maxEdits) continue
            if (!analyzer.isWord(cand)) continue
            verified.add(FuzzyMorphCandidate(cand, foldedEdits, FuzzyCost.turkishEditCost(word, cand)))
        }
        verified.sortWith { a, b ->
            val d = a.editCost - b.editCost
            if (d > 0) 1 else if (d < 0) -1 else a.foldedEdits - b.foldedEdits
        }

        if (cache.size >= MAX_FUZZY_CACHE) cache.clear()
        cache[cacheKey] = verified
        return if (verified.size <= maxResults) verified else verified.subList(0, maxResults)
    }

    companion object {
        private const val MAX_WORD_LEN = 48
        private const val MAX_FUZZY_CACHE = 4096
        private const val INF_DIST = 99

        /** Lowercase Turkish letters (and circumflexes) to ASCII codes 0..25; 26 = other. */
        private val FOLD_CODE = ByteArray(65536) { 26 }.also { t ->
            for (c in 97..122) t[c] = (c - 97).toByte()
            t['ç'.code] = ('c'.code - 97).toByte()
            t['ğ'.code] = ('g'.code - 97).toByte()
            t['ı'.code] = ('i'.code - 97).toByte()
            t['ö'.code] = ('o'.code - 97).toByte()
            t['ş'.code] = ('s'.code - 97).toByte()
            t['ü'.code] = ('u'.code - 97).toByte()
            t['â'.code] = ('a'.code - 97).toByte()
            t['î'.code] = ('i'.code - 97).toByte()
            t['û'.code] = ('u'.code - 97).toByte()
        }

        private fun foldCode(c: Char): Int = FOLD_CODE[c.code].toInt()

        /** fuzzy.ts resolveSurfaceAndNextPhonetic (surface part; next phonetic read from the same cache slot). */
        private fun resolveSurface(tr: SuffixTransition, phonetic: Int): String? {
            val cache = tr.cache
            val key = surfaceCacheKey(phonetic)
            if (!cache.known[key]) {
                val generated = generateSurface(tr.tokens, phonetic)
                cache.surfaces[key] = generated
                cache.known[key] = true
                if (generated != null) cache.nextPhonetic[key] = computeNextPhoneticAttrs(generated, phonetic, tr.lastToken)
            }
            return cache.surfaces[key]
        }

        private fun exceedsLocalRepeat(node: PathNode, stateId: String): Boolean {
            var count = 0
            var cur: PathNode? = node
            while (cur != null) {
                if (cur.state.id == stateId) {
                    count++
                    if (count >= 2) return true
                }
                cur = cur.prev
            }
            return false
        }
    }
}
