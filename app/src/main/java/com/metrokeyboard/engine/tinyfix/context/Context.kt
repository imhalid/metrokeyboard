package com.metrokeyboard.engine.tinyfix.context

import com.metrokeyboard.engine.tinyfix.Js
import com.metrokeyboard.engine.tinyfix.Turkish
import com.metrokeyboard.engine.tinyfix.Turkish.hasTurkishMarks
import com.metrokeyboard.engine.tinyfix.Turkish.isAllUpper
import com.metrokeyboard.engine.tinyfix.Turkish.isUpperInitial
import com.metrokeyboard.engine.tinyfix.Turkish.lowerTr
import com.metrokeyboard.engine.tinyfix.morphology.MorphAnalysis

/*
 * Port of tinyfix-tr src/context.ts for the v3 subword Transformer (the only model the package ships): subword
 * tokenizer, 26-dim candidate features, subword packing and ContextModel.score(). The legacy char-conv packing
 * (pack(), 144-char tensors) is not ported.
 */

/** context.ts ContextKind. */
enum class ContextKind(val id: String) { MARKS("marks"), DE_DA("de_da"), KI("ki"), MI("mi"), TYPO("typo"), NAME("name") }

/** Per-candidate core-corrector evidence for `typo` context queries (context.ts TypoCandidateMeta). */
class TypoCandidateMeta(
    /** Core corrector score-base margin (0 for the typed word). */
    val coreMargin: Double,
    /** Keyboard/edit cost (0 for the typed word or a pure mark variant). */
    val slipCost: Double,
    /** Candidate differs from typed only in Turkish marks. */
    val isMarkVariant: Boolean = false,
)

/** Per-candidate evidence for `name` context queries (context.ts NameCandidateMeta). */
class NameCandidateMeta(
    val isProper: Boolean,
    val stemCapShare: Double,
    val aposShare: Double,
    val isGiven: Boolean,
    val atSentenceStart: Boolean,
)

/** One place in the text to judge: the words around it and the spans that could go there (typed first). */
class ContextQuery(
    val left: String,
    val right: String,
    val candidates: List<String>,
    /** Per-candidate features (FEATURE_DIM each), or null for zeros. */
    val features: List<DoubleArray>? = null,
)

/** Counts used by [ContextFeatures.build] (the TS code passes a Lexicon or a prior-aware stand-in). */
interface ContextCounts {
    fun count(form: String): Double
    fun pair(first: String, second: String): Double
}

/**
 * Packed model input for n rows: `[CLS] + left(≤24) + candidate(≤8) + right(≤20)`, zero padded to [seqLen]
 * (context.ts packSubwords). Row-major `n × seqLen` ids and segments (0 pad, 1 left incl. CLS, 2 candidate, 3 right),
 * `n × FEATURE_DIM` features.
 */
class PackedRows(val n: Int, val seqLen: Int, val subwords: IntArray, val segments: IntArray, val features: FloatArray)

/** Runs the context network on packed rows and returns one score per row. Implementations need not be thread-safe. */
interface ContextRunner {
    fun run(rows: PackedRows): FloatArray
}

/**
 * Scores the candidates of context queries; what the corrector's context pass calls (context.ts ContextModel, which
 * tests also fake by implementing this).
 */
interface ContextScorer {
    /** True for the v3 subword model, which also judges `name` queries. */
    val supportsNameContext: Boolean

    /** One score per candidate per query (float32 model scores widened to Double). */
    fun score(queries: List<ContextQuery>): List<DoubleArray>
}

/** context.ts ContextModel for a v3 subword runner. Not thread-safe when the runner is not. */
class ContextModel(private val vocab: SubwordVocab, private val runner: ContextRunner) : ContextScorer {
    override val supportsNameContext: Boolean get() = true

    override fun score(queries: List<ContextQuery>): List<DoubleArray> {
        if (queries.isEmpty()) return emptyList()
        val packed = ContextFeatures.packSubwords(vocab, queries)
        val flat = runner.run(packed)
        val out = ArrayList<DoubleArray>(queries.size)
        var index = 0
        for (query in queries) {
            out.add(DoubleArray(query.candidates.size) { flat[index + it].toDouble() })
            index += query.candidates.size
        }
        return out
    }
}

/** The 8,192-token subword vocabulary (assets/tinyfix/ctx_vocab.txt, from src/context-vocab.ts; line = id). */
class SubwordVocab(tokens: List<String>) {
    internal val idOf = HashMap<String, Int>(tokens.size * 2)
    internal val maxLen: Int

    init {
        var max = 1
        for ((i, tok) in tokens.withIndex()) {
            idOf[tok] = i
            if (!(tok.startsWith("<") && tok.endsWith(">")) && tok.length > max) max = tok.length
        }
        maxLen = max
    }

    val size: Int get() = idOf.size

    /** Greedy longest-match subword ids of [text] (context.ts encodeSubwords, bit-identical to py/build_tokenizer.py). */
    fun encode(text: String): IntArray {
        val norm = text.replace('’', '\'')
        val out = IntList()
        var i = 0
        val n = norm.length
        while (i < n) {
            val c = norm[i]
            // SUB_TOKEN_RE = /[LETTERS]+|[0-9]+|[^\s]/g (no u flag: one UTF-16 unit for the last branch).
            if (Turkish.isLetter(c)) {
                var end = i + 1
                while (end < n && Turkish.isLetter(norm[end])) end++
                word(norm, i, end, out)
                i = end
            } else if (c in '0'..'9') {
                var end = i + 1
                while (end < n && norm[end] in '0'..'9') end++
                out.add(SUB_NUM_ID)
                i = end
            } else if (Js.isWhitespace(c)) {
                i++
            } else {
                if (!Character.isLetter(c)) out.add(idOf[c.toString()] ?: SUB_UNK_ID)
                else word(norm, i, i + 1, out)
                i++
            }
        }
        return out.toArray()
    }

    private fun word(norm: String, start: Int, end: Int, out: IntList) {
        val tok = norm.substring(start, end)
        val afterApos = start > 0 && norm[start - 1] == '\''
        val low = lowerTr(tok)
        if (!afterApos) {
            if (isAllUpper(tok)) out.add(SUB_ALLCAP_ID) else if (isUpperInitial(tok)) out.add(SUB_CAP_ID)
        }
        encodePiece(low, !afterApos, out)
    }

    private fun encodePiece(low: String, wordStart: Boolean, out: IntList) {
        val n = low.length
        var pos = 0
        while (pos < n) {
            var found = -1
            var end: Int
            if (pos == 0 && wordStart) {
                end = minOf(n, maxLen - 1)
                while (end > 0) {
                    val tid = idOf[WORD_PREFIX + low.substring(0, end)]
                    if (tid != null) {
                        found = tid
                        break
                    }
                    end--
                }
            } else {
                end = minOf(n, pos + maxLen)
                while (end > pos) {
                    val tid = idOf[low.substring(pos, end)]
                    if (tid != null) {
                        found = tid
                        break
                    }
                    end--
                }
            }
            if (found != -1) {
                out.add(found)
                pos = end
            } else {
                out.add(SUB_UNK_ID)
                pos++
            }
        }
    }

    companion object {
        private const val WORD_PREFIX = "▁"
        const val SUB_PAD_ID = 0
        const val SUB_UNK_ID = 1
        const val SUB_CLS_ID = 2
        const val SUB_CAP_ID = 4
        const val SUB_ALLCAP_ID = 5
        const val SUB_NUM_ID = 6

        /** Parses ctx_vocab.txt (one token per line; no trailing newline). */
        fun parse(text: String): SubwordVocab = SubwordVocab(text.split('\n'))
    }
}

internal class IntList(capacity: Int = 32) {
    private var data = IntArray(capacity)
    var size = 0
        private set

    fun add(v: Int) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    fun toArray(): IntArray = data.copyOf(size)
}

/** Feature and packing functions of context.ts. */
object ContextFeatures {
    const val LEFT_SUB = 24
    const val SPAN_SUB = 8
    const val RIGHT_SUB = 20
    const val MAX_SUB_LEN = 64
    const val FEATURE_DIM = 26

    private val POSS_MORPHEMES = setOf("P1sg", "P2sg", "P3sg", "P1pl", "P2pl", "P3pl")
    private val FINITE_MORPHEMES = setOf("Prog1", "Prog2", "Past", "Narr", "Fut", "Aor", "Opt", "Desr", "Neces", "Imp")
    private val FUNC_POS = setOf("Pron", "Conj", "Postp", "Det")

    /**
     * 8-bit morphology mask (context.ts morphFeatureBits). [analyze] returns null when the validator has no analyze().
     */
    fun morphFeatureBits(word: String, isWord: ((String) -> Boolean)?, analyze: ((String) -> List<MorphAnalysis>?)?): Int {
        if (isWord == null) return 0
        val analyses = analyze?.invoke(word) ?: return if (isWord(word)) 1 else 0
        if (analyses.isEmpty()) return 0
        var bits = 1
        for (a in analyses) {
            when {
                a.pos == "Verb" -> bits = bits or 2
                a.pos == "Noun" -> bits = bits or 4
                a.pos == "Adj" || a.pos == "Adv" -> bits = bits or 8
                a.pos in FUNC_POS -> bits = bits or 16
            }
            for (m in a.morphemes) {
                when {
                    m == "Loc" || m == "Abl" -> bits = bits or 32
                    m in POSS_MORPHEMES -> bits = bits or 64
                    m in FINITE_MORPHEMES -> bits = bits or 128
                }
            }
        }
        return bits
    }

    /** 26-dim features per candidate (context.ts buildContextFeatures). */
    fun build(
        candidates: List<String>,
        kind: ContextKind,
        asciiContext: Boolean,
        counts: ContextCounts,
        isWord: ((String) -> Boolean)?,
        analyze: ((String) -> List<MorphAnalysis>?)?,
        typoMeta: List<TypoCandidateMeta>? = null,
        nameMeta: List<NameCandidateMeta>? = null,
    ): List<DoubleArray> {
        val logCounts = DoubleArray(candidates.size)
        val minLogs = DoubleArray(candidates.size)
        for ((i, cand) in candidates.withIndex()) {
            val low = lowerTr(cand)
            val space = low.indexOf(' ')
            if (space == -1) {
                val lc = StrictMath.log(counts.count(low) + 1)
                logCounts[i] = lc
                minLogs[i] = lc
            } else {
                val first = low.substring(0, space)
                val second = low.substring(space + 1)
                val pairC = counts.pair(first, second)
                val minW = minOf(counts.count(first), counts.count(second))
                logCounts[i] = StrictMath.log(pairC + 1)
                minLogs[i] = StrictMath.log(minW + 1)
            }
        }
        // Math.max(...logCounts) (NaN-propagating; -Infinity for none is guarded by the TS length check).
        var maxLc = if (candidates.isEmpty()) 0.0 else Double.NEGATIVE_INFINITY
        for (lc in logCounts) maxLc = jsMax(maxLc, lc)
        val typedLow = if (candidates.isNotEmpty()) lowerTr(candidates[0]) else ""
        var maxCoreMargin = Double.NEGATIVE_INFINITY
        if (kind == ContextKind.TYPO && typoMeta != null) {
            for (i in 1 until candidates.size) {
                val m = typoMeta.getOrNull(i)?.coreMargin ?: -10.0
                if (m > maxCoreMargin) maxCoreMargin = m
            }
        }
        if (!maxCoreMargin.isFinite()) maxCoreMargin = 0.0

        return candidates.mapIndexed { idx, cand ->
            val row = DoubleArray(FEATURE_DIM)
            val low = lowerTr(cand)
            val space = low.indexOf(' ')
            val head = if (space == -1) low else low.substring(0, space)
            val bits = morphFeatureBits(head, isWord, analyze)
            row[0] = logCounts[idx] / 15
            row[1] = (logCounts[idx] - maxLc) / 10
            row[2] = minLogs[idx] / 15
            row[3] = if (space != -1) 1.0 else 0.0
            row[4] = if (hasTurkishMarks(cand)) 1.0 else 0.0
            row[5] = if (asciiContext) 1.0 else 0.0
            when (kind) {
                ContextKind.MARKS -> row[6] = 1.0
                ContextKind.DE_DA -> row[7] = 1.0
                ContextKind.KI -> row[8] = 1.0
                ContextKind.MI -> row[9] = 1.0
                else -> {}
            }
            for (b in 0 until 8) row[10 + b] = ((bits shr b) and 1).toDouble()
            if (kind == ContextKind.TYPO) {
                row[18] = 1.0
                val meta = typoMeta?.getOrNull(idx)
                if (meta != null && idx > 0) {
                    row[19] = jsMax(-1.5, jsMin(1.5, meta.coreMargin / 10))
                    row[20] = jsMax(-1.5, jsMin(0.0, (meta.coreMargin - maxCoreMargin) / 10))
                    row[21] = jsMin(2.0, meta.slipCost / 5)
                    row[22] = if (low.length > typedLow.length) 1.0 else 0.0
                    row[23] = if (low.length < typedLow.length) 1.0 else 0.0
                    row[24] = if (low.length == typedLow.length && low != typedLow) 1.0 else 0.0
                    row[25] = if (meta.isMarkVariant) 1.0 else 0.0
                }
            } else if (kind == ContextKind.NAME) {
                val meta = nameMeta?.getOrNull(idx)
                if (meta != null) {
                    row[19] = if (meta.isProper) 1.0 else 0.0
                    row[20] = if (cand.contains('\'')) 1.0 else 0.0
                    row[21] = meta.stemCapShare
                    row[22] = meta.aposShare
                    row[23] = if (meta.isGiven) 1.0 else 0.0
                    row[24] = if (meta.isGiven) 0.0 else 1.0
                    row[25] = if (meta.atSentenceStart) 1.0 else 0.0
                }
            }
            row
        }
    }

    /** JS Math.max for two numbers (NaN wins, +0 > -0). */
    private fun jsMax(a: Double, b: Double): Double = if (a.isNaN() || b.isNaN()) Double.NaN else Math.max(a, b)

    private fun jsMin(a: Double, b: Double): Double = if (a.isNaN() || b.isNaN()) Double.NaN else Math.min(a, b)

    /** context.ts packSubwords. */
    fun packSubwords(vocab: SubwordVocab, queries: List<ContextQuery>): PackedRows {
        val n = queries.sumOf { it.candidates.size }
        val lefts = arrayOfNulls<IntArray>(n)
        val spans = arrayOfNulls<IntArray>(n)
        val rights = arrayOfNulls<IntArray>(n)
        val feats = arrayOfNulls<DoubleArray>(n)
        var maxLen = 4
        var r = 0
        for (query in queries) {
            val leftAll = vocab.encode(query.left)
            val left = if (leftAll.size > LEFT_SUB) leftAll.copyOfRange(leftAll.size - LEFT_SUB, leftAll.size) else leftAll
            val rightAll = vocab.encode(query.right)
            val right = if (rightAll.size > RIGHT_SUB) rightAll.copyOf(RIGHT_SUB) else rightAll
            for ((candIdx, cand) in query.candidates.withIndex()) {
                val spanAll = vocab.encode(cand)
                val span = if (spanAll.size > SPAN_SUB) spanAll.copyOf(SPAN_SUB) else spanAll
                val total = 1 + left.size + span.size + right.size
                if (total > maxLen) maxLen = total
                lefts[r] = left
                spans[r] = span
                rights[r] = right
                feats[r] = query.features?.getOrNull(candIdx)
                r++
            }
        }
        val seqLen = minOf(maxLen, MAX_SUB_LEN)
        val subwords = IntArray(n * seqLen)
        val segments = IntArray(n * seqLen)
        val features = FloatArray(n * FEATURE_DIM)
        for (row in 0 until n) {
            val base = row * seqLen
            var pos = base
            val limit = base + seqLen
            subwords[pos] = SubwordVocab.SUB_CLS_ID
            segments[pos] = 1
            pos++
            for ((part, segment) in arrayOf(lefts[row]!! to 1, spans[row]!! to 2, rights[row]!! to 3)) {
                var i = 0
                while (i < part.size && pos < limit) {
                    subwords[pos] = part[i]
                    segments[pos] = segment
                    pos++
                    i++
                }
            }
            // The rest stays 0 (SUB_PAD_ID, segment 0).
            val feat = feats[row]
            if (feat != null) {
                val fBase = row * FEATURE_DIM
                for (f in 0 until minOf(FEATURE_DIM, feat.size)) features[fBase + f] = feat[f].toFloat()
            }
        }
        return PackedRows(n, seqLen, subwords, segments, features)
    }
}
