package com.metrokeyboard.engine.tinyfix.morphology

import java.nio.ByteBuffer

/**
 * Port of tinyfix-tr src/morphology/index.ts: whether a lowercased Turkish form is valid by Turkish phonology and
 * morphotactics, its analyses, the generative prior count, and error-tolerant fuzzy search (fuzzy.ts).
 *
 * Building the stem index walks ~60k stems over the graph: do it on a worker thread. Not thread-safe.
 */
class TurkishMorphology private constructor(
    private val analyzer: MorphologicalAnalyzer,
    private val prior: MorphPrior?,
) {
    private val priorCache = HashMap<String, Double>()

    /** Is the lowercase (lowerTr) Turkish form valid by Turkish suffix rules? */
    fun isWord(form: String): Boolean = analyzer.isWord(form)

    /** For inspection and tests: the analyses found (stem, POS, morpheme sequence). */
    fun analyze(form: String): List<MorphAnalysis> = analyzer.analyze(form)

    /** Is the generative prior (stem frequency × suffix chain probability) loaded? */
    val hasPrior: Boolean get() = prior != null

    /** Expected corpus frequency of a valid form from stem frequency and suffix-chain probability; 0 without prior or when invalid. */
    fun priorCount(form: String): Double {
        val p = prior ?: return 0.0
        priorCache[form]?.let { return it }
        val est = p.expectedCount(analyzer.analyze(form))
        if (priorCache.size >= MAX_PRIOR_CACHE) priorCache.clear()
        priorCache[form] = est
        return est
    }

    /** Total corpus frequency of a stem+POS pair. */
    fun lemmaCount(stem: String, pos: String): Double = prior?.lemmaCount(stem, pos) ?: 0.0

    private var fuzzyEngine: FuzzyMorphSearch? = null

    /**
     * Error-tolerant search: valid Turkish forms (including ones the corpus never saw) within Turkish mark loss +
     * [maxEdits] (1 or 2) edits of [form], sorted by Turkish keyboard edit cost. The first call builds a stem trie.
     */
    fun fuzzySearch(form: String, maxEdits: Int = 1, maxResults: Int = 40): List<FuzzyMorphCandidate> {
        val engine = fuzzyEngine ?: FuzzyMorphSearch(analyzer.getStemIndex(), analyzer, prior).also { fuzzyEngine = it }
        return engine.search(form, maxEdits, maxResults)
    }

    internal fun analyzerForFuzzy(): MorphologicalAnalyzer = analyzer
    internal fun priorForFuzzy(): MorphPrior? = prior

    companion object {
        private const val MAX_PRIOR_CACHE = 16_384

        /** Builds from Zemberek .dict texts, with an optional prior. */
        fun fromDictionaries(texts: List<String>, prior: MorphPrior? = null): TurkishMorphology {
            val graph = MorphotacticsGraph.instance
            val items = Dictionary.parseDictionaries(texts)
            val stemIndex = Dictionary.buildStemIndex(items, graph)
            return TurkishMorphology(MorphologicalAnalyzer(stemIndex), prior)
        }

        /** Builds from a compact binary dictionary (AMR1/AMR2 `morph.bin`), read from position to limit. */
        fun fromBinary(bytes: ByteBuffer): TurkishMorphology {
            val graph = MorphotacticsGraph.instance
            val decoded = MorphBinary.parseBinaryDictionaryWithPrior(bytes)
            val stemIndex = Dictionary.buildStemIndex(decoded.items, graph)
            return TurkishMorphology(MorphologicalAnalyzer(stemIndex), decoded.prior)
        }

        fun fromBinary(bytes: ByteArray): TurkishMorphology = fromBinary(ByteBuffer.wrap(bytes))
    }
}
