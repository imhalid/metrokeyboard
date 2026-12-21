package com.metrokeyboard.engine.tinyfixen

import kotlin.math.exp
import kotlin.math.ln

/** Scores how well each of [words] follows [textBefore]; the first word is the misspelling itself. */
interface ContextScorer {
    fun score(textBefore: String, words: List<String>): List<Double>
}

class FixerWeights(
    val frequency: Double = 0.5,
    val context: Double = 0.0,
    val keepCost: Double = 10.0,
    val minConfidence: Double = 0.7,
)

class WordEntry(val word: String, val count: Double)

class Candidate(val word: String, val cost: Double, val logFrequency: Double, val contextGain: Double)

/**
 * Spelling: an unknown word is matched against the 80,000-word list (a search for words within one or two edits, each
 * costed by how likely that slip is on a keyboard), with the model's help to choose when there is one.
 * Port of tinyfix's src/engine/fixer.ts (Caleb Fahlgren, MIT). Not thread-safe.
 */
class Fixer(
    private val words: List<WordEntry>,
    private val trie: WordTrie = WordTrie(words.map { it.word }),
    private val scorer: ContextScorer? = null,
    private val weights: FixerWeights = FixerWeights(),
    private val maxCandidates: Int = 12,
) {
    private val known = HashSet<String>(words.size * 2).also { set -> words.forEach { set += it.word } }
    private val totalCount = words.sumOf { it.count }

    /** words the user keeps: treated as correct, and a fixed rule doesn't fire for them again */
    private val undone = HashSet<String>()

    /** a word is correct from now on, for example after the user undoes a fix */
    fun rememberUndo(word: String) { undone += word.lowercase() }

    fun forget(word: String) { undone -= word.lowercase() }

    fun forgetAll() = undone.clear()

    fun wasUndone(word: String) = word.lowercase() in undone

    fun isKnown(word: String): Boolean {
        val lower = word.lowercase()
        val listed = { w: String -> w in known || w in undone }
        return listed(lower) || Rules.isNewerWord(lower) || Rules.isBritishSpelling(lower, listed)
    }

    /** spelling candidates for an unknown word, best first, or null when the word should be left alone */
    fun analyze(textBefore: String, word: String): List<Candidate>? {
        if (!Rules.isCheckable(word, textBefore) || isKnown(word)) return null
        val lower = word.lowercase()
        val maxEdits = if (lower.length <= 4) 1 else 2
        val ranked = trie.search(lower, maxEdits).map { m ->
            val entry = words[m.index]
            Candidate(entry.word, TypoCost.cost(lower, entry.word), ln(entry.count / totalCount), 0.0)
        }.sortedByDescending { it.logFrequency - it.cost }.take(maxCandidates)
        val s = scorer
        if (s == null || ranked.isEmpty()) return ranked
        val scores = s.score(textBefore, listOf(word) + ranked.map { Rules.matchCase(word, it.word) })
        val typedScore = scores[0]
        return ranked.mapIndexed { index, c -> Candidate(c.word, c.cost, c.logFrequency, scores[index + 1] - typedScore) }
    }

    /** a correction for the word just finished after [textBefore], or null to keep it */
    fun correct(textBefore: String, word: String, externalKnown: (String) -> Boolean = { false }): Correction? {
        val ruled = Rules.applyFixedRule(word)
        if (ruled != null && ruled != word && !wasUndone(word)) return Correction(word, ruled, 1.0)
        if (externalKnown(word)) return null
        val candidates = analyze(textBefore, word) ?: return null
        val pick = pickCandidate(candidates) ?: return null
        return Correction(word, Rules.matchCase(word, pick.first), pick.second)
    }

    private fun pickCandidate(candidates: List<Candidate>): Pair<String, Double>? {
        if (candidates.isEmpty()) return null
        val scored = candidates.map { it.word to (-it.cost + weights.frequency * it.logFrequency + weights.context * it.contextGain) }
        val best = scored.fold(scored[0]) { top, e -> if (e.second > top.second) e else top }
        val total = scored.sumOf { exp(it.second - best.second) } + exp(-weights.keepCost - best.second)
        val confidence = 1.0 / total
        return if (confidence >= weights.minConfidence) best.first to confidence else null
    }

    companion object {
        /** lines of words.txt: "word count" */
        fun parseWordList(text: String): List<WordEntry> {
            val out = ArrayList<WordEntry>(80_000)
            for (line in text.lineSequence()) {
                val t = line.trim()
                if (t.isEmpty()) continue
                val sp = t.indexOfFirst { it.isWhitespace() }
                if (sp <= 0) continue
                val count = t.substring(sp + 1).trim().toDoubleOrNull() ?: continue
                out += WordEntry(t.substring(0, sp), count)
            }
            return out
        }
    }
}
