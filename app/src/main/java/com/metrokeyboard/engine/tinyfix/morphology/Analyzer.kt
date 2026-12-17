package com.metrokeyboard.engine.tinyfix.morphology

import com.metrokeyboard.engine.tinyfix.Turkish.lowerTr
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.computeNextPhoneticAttrs
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.generateSurface
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.hasCircumflex
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.normalizeCircumflex
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.surfaceCacheKey

/**
 * Port of tinyfix-tr src/morphology/analyzer.ts: forward DFS over the morphotactics graph. Adapted from Zemberek's
 * RuleBasedAnalyzer (Apache 2.0): offset tracking into the normalized input, immutable linked PathNodes,
 * 64-entry per-transition surface caches, longest-stem-first early exit for isWord().
 * Not thread-safe (word cache, surface caches).
 */
class MorphologicalAnalyzer(private val stemIndex: StemIndex) {
    private val wordCache = HashMap<String, Boolean>()

    /** Exposes the underlying StemIndex for lazy fuzzy morphological search. */
    fun getStemIndex(): StemIndex = stemIndex

    /** Whether [form] is a valid Turkish word; bounded cache, longest-stem-first early-exit DFS when uncached. */
    fun isWord(form: String): Boolean {
        if (form.isEmpty()) return false
        wordCache[form]?.let { return it }

        val lower = lowerTr(form)
        if (lower != form) {
            val cachedLower = wordCache[lower]
            if (cachedLower != null) {
                remember(form, cachedLower)
                return cachedLower
            }
        }

        val valid = checkWordUncached(lower)
        remember(lower, valid)
        if (lower != form) remember(form, valid)
        return valid
    }

    /** All valid deduplicated morphological analyses for [form], in DFS order. */
    fun analyze(form: String): List<MorphAnalysis> {
        if (form.isEmpty()) return emptyList()
        val lower = lowerTr(form)
        if (lower.isEmpty()) return emptyList()

        val inputHasCircumflex = hasCircumflex(lower)
        val searchInput = if (inputHasCircumflex) normalizeCircumflex(lower) else lower
        val inputLen = searchInput.length
        val maxLen = minOf(inputLen, stemIndex.maxStemLength)

        val results = ArrayList<MorphAnalysis>()
        val seenKeys = HashSet<String>()
        val stack = ArrayList<PathNode>()

        for (len in 1..maxLen) {
            pushStems(stemIndex.stems[searchInput.substring(0, len)] ?: continue, inputHasCircumflex, lower, inputLen, stack)
        }

        while (stack.isNotEmpty()) {
            val node = stack.removeAt(stack.size - 1)
            if (node.pos == inputLen && node.state.terminal && (node.phonetic and PA_CANNOT_TERMINATE) == 0) {
                val analysis = pathToAnalysis(node)
                val dedupKey = "${analysis.stem}|${analysis.pos}|${analysis.morphemes.joinToString("+")}"
                if (seenKeys.add(dedupKey)) results.add(analysis)
            }
            if (node.depth >= MAX_SEARCH_DEPTH) continue
            expandNode(node, searchInput, inputLen, stack)
        }
        return results
    }

    private fun pushStems(entry: Any, inputHasCircumflex: Boolean, lower: String, inputLen: Int, stack: ArrayList<PathNode>) {
        if (entry is ArrayList<*>) {
            for (e in entry) {
                val st = e as StemTransition
                if (!inputHasCircumflex || matchesCircumflex(st, lower)) stack.add(makeInitialNode(st, inputLen))
            }
        } else {
            val st = entry as StemTransition
            if (!inputHasCircumflex || matchesCircumflex(st, lower)) stack.add(makeInitialNode(st, inputLen))
        }
    }

    private fun remember(key: String, value: Boolean) {
        if (wordCache.size >= MAX_CACHE_ENTRIES) wordCache.clear()
        wordCache[key] = value
    }

    private fun checkWordUncached(lower: String): Boolean {
        if (lower.isEmpty()) return false
        val inputHasCircumflex = hasCircumflex(lower)
        val searchInput = if (inputHasCircumflex) normalizeCircumflex(lower) else lower
        val inputLen = searchInput.length
        val maxLen = minOf(inputLen, stemIndex.maxStemLength)

        val stack = ArrayList<PathNode>()
        // Try longest stem prefixes first so uninflected / lightly-inflected words match immediately.
        for (len in maxLen downTo 1) {
            val entry = stemIndex.stems[searchInput.substring(0, len)] ?: continue
            pushStems(entry, inputHasCircumflex, lower, inputLen, stack)
            if (stack.isNotEmpty() && dfsAccepts(stack, searchInput, inputLen)) return true
        }
        return false
    }

    private fun dfsAccepts(stack: ArrayList<PathNode>, searchInput: String, inputLen: Int): Boolean {
        while (stack.isNotEmpty()) {
            val node = stack.removeAt(stack.size - 1)
            if (node.pos == inputLen && node.state.terminal && (node.phonetic and PA_CANNOT_TERMINATE) == 0) return true
            if (node.depth >= MAX_SEARCH_DEPTH) continue
            expandNode(node, searchInput, inputLen, stack)
        }
        return false
    }

    private fun expandNode(node: PathNode, searchInput: String, inputLen: Int, stack: ArrayList<PathNode>) {
        val outgoing = node.state.outgoing
        val remaining = inputLen - node.pos
        val phonetic = node.phonetic

        for (i in outgoing.indices) {
            val tr = outgoing[i]

            // Fast-path empty (epsilon) transitions.
            if (!tr.hasSurface) {
                if (tr.condition != null && !tr.condition.invoke(node)) continue
                if (node.depth > 8 && exceedsStateRepeatLimit(node, tr.to.id)) continue
                stack.add(stepNode(node, tr, "", phonetic))
                continue
            }

            if (remaining == 0) continue

            // Fast bitmask check for vowel/consonant expectation before surface lookup.
            if ((phonetic and tr.forbiddenPhonetic) != 0) continue

            val cache = tr.cache
            val key = surfaceCacheKey(phonetic)
            if (!cache.known[key]) {
                val generated = generateSurface(tr.tokens, phonetic)
                cache.surfaces[key] = generated
                cache.known[key] = true
                if (generated != null) cache.nextPhonetic[key] = computeNextPhoneticAttrs(generated, phonetic, tr.lastToken)
            }
            val surface = cache.surfaces[key] ?: continue
            val nextPhonetic = cache.nextPhonetic[key]

            val surfLen = surface.length
            if (surfLen > remaining) continue
            if (surfLen > 0) {
                // Check first character before startsWith to reject mismatches in O(1).
                if (searchInput[node.pos] != surface[0]) continue
                if (surfLen > 1 && !searchInput.startsWith(surface, node.pos)) continue
            }

            if (tr.condition != null && !tr.condition.invoke(node)) continue
            if (node.depth > 8 && exceedsStateRepeatLimit(node, tr.to.id)) continue

            stack.add(stepNode(node, tr, surface, nextPhonetic))
        }
    }

    companion object {
        private const val MAX_REPEATING_STATE_COUNT = 3
        private const val MAX_SEARCH_DEPTH = 40
        private const val MAX_CACHE_ENTRIES = 65_536

        private fun exceedsStateRepeatLimit(node: PathNode, nextStateId: String): Boolean {
            var count = 0
            var cur: PathNode? = node
            while (cur != null) {
                if (cur.state.id == nextStateId) {
                    count++
                    if (count >= MAX_REPEATING_STATE_COUNT) return true
                }
                cur = cur.prev
            }
            return false
        }

        private fun matchesCircumflex(stemTransition: StemTransition, inputWithCircumflex: String): Boolean {
            val stemLen = stemTransition.surface.length
            var lemmaStem: String? = null
            for (i in inputWithCircumflex.indices) {
                val ch = inputWithCircumflex[i]
                if (ch != 'â' && ch != 'î' && ch != 'û') continue
                // Suffixes never carry circumflexes.
                if (i >= stemLen) return false
                if (lemmaStem == null) {
                    var item = stemTransition.item
                    val ref = item.referenceItem
                    if ((item.attributes and RA_DUMMY) != 0 && ref != null) item = ref
                    lemmaStem = if (item.primaryPos == "Verb" && (item.lemma.endsWith("mak") || item.lemma.endsWith("mek"))) {
                        item.lemma.substring(0, item.lemma.length - 3)
                    } else {
                        item.lemma
                    }
                }
                if (i >= lemmaStem.length || lemmaStem[i] != ch) return false
            }
            return true
        }

        private fun makeInitialNode(stem: StemTransition, inputLength: Int): PathNode = PathNode(
            prev = null,
            stemTransition = stem,
            state = stem.to,
            surface = stem.surface,
            pos = stem.surface.length,
            inputLength = inputLength,
            phonetic = stem.phonetic,
            depth = 0,
            hasSurface = false,
            hasDerivation = false,
            currentGroupHasSurface = false,
            lastDerivation = null,
        )

        private fun stepNode(prev: PathNode, transition: SuffixTransition, surface: String, nextPhonetic: Int): PathNode {
            val isDeriv = transition.to.derivative
            val hasSurf = surface.isNotEmpty()
            return PathNode(
                prev = prev,
                stemTransition = prev.stemTransition,
                state = transition.to,
                surface = surface,
                pos = prev.pos + surface.length,
                inputLength = prev.inputLength,
                phonetic = nextPhonetic,
                depth = prev.depth + 1,
                hasSurface = prev.hasSurface || hasSurf,
                hasDerivation = prev.hasDerivation || isDeriv,
                currentGroupHasSurface = if (isDeriv) false else prev.currentGroupHasSurface || hasSurf,
                lastDerivation = if (isDeriv) transition.to else prev.lastDerivation,
            )
        }

        private fun pathToAnalysis(endNode: PathNode): MorphAnalysis {
            val chain = ArrayList<PathNode>()
            var cur: PathNode? = endNode
            while (cur != null) {
                chain.add(cur)
                cur = cur.prev
            }
            var item = endNode.stemTransition.item
            val ref = item.referenceItem
            if ((item.attributes and RA_DUMMY) != 0 && ref != null) item = ref

            val morphemes = ArrayList<String>()
            // Skip the root state itself (last chain entry) and empty Pnon/Nom noise.
            for (i in chain.size - 2 downTo 0) {
                val m = chain[i].state.morpheme
                if (m === Morphemes.nom || m === Morphemes.pnon) continue
                morphemes.add(m.id)
            }
            return MorphAnalysis(item.root, item.primaryPos, morphemes)
        }
    }
}
