package com.metrokeyboard.engine.tinyfixen

import kotlin.math.exp

/** One proposed change: [confidence] is how sure the engine is, 0..1. */
class Correction(
    val original: String,
    val replacement: String,
    val confidence: Double,
    /** the word was spelled right but didn't fit the sentence */
    val usedContext: Boolean = false,
)

/** Scores candidate words for one position in a sentence: the model behind wrong-word fixes. */
interface WrongWordModel {
    /**
     * [rows] rows of candidates ([CANDIDATES] ids each, the typed word first), all read with the same words before
     * ([left], [LEFT_WINDOW] ids) and after ([right], [RIGHT_WINDOW] ids). Returns [CANDIDATES] scores per row.
     */
    fun score(left: IntArray, right: IntArray, candidates: IntArray, rows: Int): FloatArray

    companion object {
        const val LEFT_WINDOW = 16
        const val RIGHT_WINDOW = 4
        const val CANDIDATES = 9
    }
}

/** wrong-word.onnx run by [OnnxModel] */
class OnnxWrongWordModel(private val graph: OnnxModel) : WrongWordModel {
    override fun score(left: IntArray, right: IntArray, candidates: IntArray, rows: Int): FloatArray {
        val l = IntArray(rows * WrongWordModel.LEFT_WINDOW) { left[it % WrongWordModel.LEFT_WINDOW] }
        val r = IntArray(rows * WrongWordModel.RIGHT_WINDOW) { right[it % WrongWordModel.RIGHT_WINDOW] }
        val out = graph.run(
            mapOf(
                "left" to Tensor.ints(intArrayOf(rows, WrongWordModel.LEFT_WINDOW), l),
                "right" to Tensor.ints(intArrayOf(rows, WrongWordModel.RIGHT_WINDOW), r),
                "candidates" to Tensor.ints(intArrayOf(rows, WrongWordModel.CANDIDATES), candidates),
            ),
        )
        return out["scores"]!!.f!!
    }

    companion object {
        fun load(onnx: ByteArray) = OnnxWrongWordModel(OnnxModel.parse(onnx))
    }
}

/** How a nearby word compares with the typed one. */
class NearbyWord(
    val word: String,
    /** how much better this word fits than the typed word, as a log-odds difference */
    val margin: Double,
    /** how unlikely it is to type the given word when meaning this one */
    val cost: Double,
    /** the word is a known mix-up for the typed word */
    val isKnownMixup: Boolean,
)

class WrongWordSettings(
    /** a nearby word must beat the typed word by at least this much */
    val threshold: Double,
    /** how strongly an unlikely slip of the fingers counts against a nearby word */
    val costWeight: Double,
) {
    companion object {
        /** tuned to wrongly change at most about 1 correct word in 2,000 */
        val CAREFUL = WrongWordSettings(5.0, 0.5)
        /** what offlinepage.app uses and the published numbers describe: fixes more, about 1 wrong change in 1,750 */
        val BALANCED = WrongWordSettings(3.0, 1.5)
    }
}

/**
 * Compares a correctly spelled word with nearby real words, using the words on both sides of it. Also scores
 * spelling candidates for [Fixer]. Port of tinyfix's src/engine/wrongWord.ts (Caleb Fahlgren and paperweight, MIT).
 * Not thread-safe (it caches each word's neighbours).
 */
class WrongWordChecker(
    private val model: WrongWordModel,
    /** lines of wrong-word-vocab.txt, most common word first */
    private val vocabulary: List<String>,
    /** lines of wrong-word-confusions.txt: a typed word, then the words people meant by it */
    confusions: List<String>,
    var settings: WrongWordSettings = WrongWordSettings.BALANCED,
) : ContextScorer {
    private val ids = HashMap<String, Int>(vocabulary.size * 2)
    private val targets = ArrayList<Int>()
    private val trie: WordTrie
    private val neighbors = HashMap<Int, List<Int>>()
    private val knownMixups = HashMap<Int, List<Int>>()

    init {
        vocabulary.forEachIndexed { index, token ->
            ids[token] = index
            if (index >= SPECIAL_TOKENS && token.length >= 2 && WORD.matches(token)) targets += index
        }
        trie = WordTrie(targets.map { vocabulary[it] })
        for (line in confusions) {
            val parts = line.split(" ").map { ids[it] }
            val typed = parts.firstOrNull() ?: continue
            knownMixups[typed] = parts.drop(1).filterNotNull()
        }
    }

    private fun tokenId(token: String): Int = when {
        token == "<name>" -> NAME
        token.isNotEmpty() && token[0] in '0'..'9' -> NUMBER
        else -> ids[token] ?: UNKNOWN
    }

    private fun nearbyIds(id: Int): List<Int> {
        neighbors[id]?.let { return it }
        val oneEdit = trie.search(vocabulary[id], 1).map { targets[it.index] }.filter { it != id }.sorted()
        val found = ((knownMixups[id] ?: emptyList()) + oneEdit).distinct().take(MAX_NEIGHBORS)
        neighbors[id] = found
        return found
    }

    /** nearby words with how well each fits, or null when the word isn't one the model can judge */
    fun compare(textBefore: String, word: String, textAfter: String, onlyKnownMixups: Boolean = false): List<NearbyWord>? {
        val typed = ids[word.lowercase()] ?: return null
        if (typed < SPECIAL_TOKENS) return null
        val nearby = if (onlyKnownMixups) knownMixups[typed] ?: emptyList() else nearbyIds(typed)
        if (nearby.isEmpty()) return null
        val scores = runModel(textBefore, textAfter, listOf(listOf(typed) + nearby))
        val mixups = knownMixups[typed] ?: emptyList()
        return nearby.mapIndexed { index, id ->
            val nearbyWord = vocabulary[id]
            val cost = TypoCost.cost(word.lowercase(), nearbyWord)
            val isKnown = id in mixups
            NearbyWord(
                nearbyWord,
                (scores[index + 1] - scores[0]).toDouble(),
                if (isKnown) minOf(cost, MAX_KNOWN_MIXUP_COST) else cost,
                isKnown,
            )
        }
    }

    /** scores spelling candidates by how well they fit the text before them; the first word is the misspelling itself */
    override fun score(textBefore: String, words: List<String>): List<Double> {
        val wordIds = listOf(UNKNOWN) + words.drop(1).map { ids[it.lowercase()] ?: UNKNOWN }
        val rows = wordIds.chunked(MAX_NEIGHBORS).map { listOf(PAD) + it }
        val scores = runModel(textBefore, "", rows)
        return wordIds.indices.map { scores[(it / MAX_NEIGHBORS) * CANDIDATES + (it % MAX_NEIGHBORS) + 1].toDouble() }
    }

    private fun runModel(textBefore: String, textAfter: String, rows: List<List<Int>>): FloatArray {
        val before = tokenize(textBefore, true).map { tokenId(it) }
        val left = if (before.size >= LEFT) before.takeLast(LEFT) else pad(listOf(START) + before, LEFT)
        val right = pad(tokenize(textAfter, false).take(RIGHT).map { tokenId(it) }.reversed(), RIGHT)
        val candidates = IntArray(rows.size * CANDIDATES)
        rows.forEachIndexed { r, row -> row.forEachIndexed { c, id -> candidates[r * CANDIDATES + c] = id } }
        return model.score(left.toIntArray(), right.toIntArray(), candidates, rows.size)
    }

    private fun hasKnownMixups(word: String, textBefore: String): Boolean {
        val id = ids[word.lowercase()] ?: return false
        if (!knownMixups.containsKey(id) || !LISTED_WORD.matches(word)) return false
        if (word.length > 1 && word == word.uppercase()) return false
        val capitalized = word[0].toString() != word[0].lowercase()
        return !capitalized || Rules.isSentenceStart(textBefore)
    }

    /** whether a word is judged at all, and if so whether only against its known mix-ups; null: leave it alone */
    fun judgedAgainst(word: String, textBefore: String): Judged? = when {
        Rules.isCheckable(word, textBefore) -> Judged.NEARBY
        hasKnownMixups(word, textBefore) -> Judged.KNOWN_MIXUPS
        else -> null
    }

    enum class Judged { NEARBY, KNOWN_MIXUPS }

    private fun value(item: NearbyWord, typed: String, typedHasMixups: Boolean): Double {
        val v = item.margin - settings.costWeight * item.cost
        if (item.isKnownMixup) return v + KNOWN_MIXUP_BONUS
        var penalty = if (typedHasMixups) OTHER_WORD_PENALTY else 0.0
        if (differsOnlyInEnding(typed, item.word)) penalty += INFLECTION_PENALTY
        return v - penalty
    }

    /** a fix when a nearby word fits the sentence clearly better than the one typed */
    fun check(textBefore: String, word: String, textAfter: String): Correction? {
        val judged = judgedAgainst(word, textBefore) ?: return null
        val nearby = compare(textBefore, word, textAfter, judged == Judged.KNOWN_MIXUPS) ?: return null
        val typedHasMixups = nearby.any { it.isKnownMixup }
        val best = nearby.maxByOrNull { value(it, word.lowercase(), typedHasMixups) } ?: return null
        if (value(best, word.lowercase(), typedHasMixups) < settings.threshold) return null
        return Correction(word, Rules.matchCase(word, best.word), 1.0 / (1.0 + exp(-best.margin)), usedContext = true)
    }

    companion object {
        private const val LEFT = WrongWordModel.LEFT_WINDOW
        private const val RIGHT = WrongWordModel.RIGHT_WINDOW
        private const val MAX_NEIGHBORS = 8
        private const val CANDIDATES = MAX_NEIGHBORS + 1

        private const val PAD = 0
        private const val UNKNOWN = 1
        private const val NUMBER = 2
        private const val START = 3
        private const val NAME = 4
        private const val SPECIAL_TOKENS = 5

        /** known mix-ups like "their" and "there" are likely even when they're far apart on the keyboard */
        private const val MAX_KNOWN_MIXUP_COST = 1.5
        /** a known mix-up needs to clear a lower bar than other nearby words, which are mostly slips of the fingers */
        private const val KNOWN_MIXUP_BONUS = 1.0
        /** for a word with known mix-ups, any other nearby word needs to clear a higher bar: "your" is rarely meant as "you" */
        private const val OTHER_WORD_PENALTY = 1.0
        /** a word that only differs by an ending needs to clear a higher bar, unless it's a known mix-up */
        private const val INFLECTION_PENALTY = 1.0
        private val INFLECTION_ENDINGS = setOf("", "s", "es", "d", "ed", "ing", "r", "er", "ly")
        private const val MIN_STEM = 3

        private val TOKEN = Regex("[A-Za-z]+(?:'[A-Za-z]+)?|\\d+(?:[.,]\\d+)*|\\n|[^\\s\\w]")
        private val SENTENCE_OPENERS = setOf(".", "!", "?", ":", "\"")
        private val WORD = Regex("^[a-z]+(?:'[a-z]+)?$")
        private val LISTED_WORD = Regex("^[A-Za-z]+(?:'[A-Za-z]+)?$")

        private fun pad(ids: List<Int>, length: Int): List<Int> = List(maxOf(0, length - ids.size)) { PAD } + ids

        /** pairs like "services" and "service" or "continued" and "continues" */
        fun differsOnlyInEnding(first: String, second: String): Boolean {
            var shared = 0
            while (shared < minOf(first.length, second.length) && first[shared] == second[shared]) shared++
            for (stem in shared downTo MIN_STEM) {
                if (first.substring(stem) in INFLECTION_ENDINGS && second.substring(stem) in INFLECTION_ENDINGS) return true
            }
            return false
        }

        /**
         * Lowercases words, except capitalized words mid-sentence, which become one name token. A line break ends a
         * sentence ("Notes" then "Their is..." isn't one run).
         */
        fun tokenize(text: String, startsSentence: Boolean): List<String> {
            val tokens = ArrayList<String>()
            for (m in TOKEN.findAll(text.replace('\u2019', '\''))) {
                val raw = m.value
                if (raw == "\n") {
                    if (tokens.isNotEmpty() && tokens.last() !in SENTENCE_OPENERS) tokens += "."
                    continue
                }
                val previous = tokens.lastOrNull()
                val atSentenceStart = if (previous == null) startsSentence else previous in SENTENCE_OPENERS
                val isPronoun = raw == "I" || raw.startsWith("I'")
                tokens += if (raw[0] in 'A'..'Z' && !atSentenceStart && !isPronoun) "<name>" else raw.lowercase()
            }
            return tokens
        }
    }
}
