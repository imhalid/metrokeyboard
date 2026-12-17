package com.metrokeyboard.engine.tinyfix.morphology

import com.metrokeyboard.engine.tinyfix.Js
import com.metrokeyboard.engine.tinyfix.morphology.Phonetics.normalizeCircumflex
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Port of tinyfix-tr src/morphology/binary.ts (decoder only): `AMR1`/`AMR2` morphology dictionaries.
 * Decoding reconstructs the exact DictionaryItem list (sorted by UTF-8 root bytes) produced by the encoder,
 * plus the optional MorphPrior block (AMR2).
 */
object MorphBinary {
    private const val MAGIC_0 = 0x41 // 'A'
    private const val MAGIC_1 = 0x4d // 'M'
    private const val MAGIC_2 = 0x52 // 'R'
    private const val MAGIC_3 = 0x31 // '1'
    private const val FORMAT_VERSION_V1 = 1
    private const val FORMAT_VERSION_V2 = 2

    private val PRIMARY_POS_LIST = listOf(
        "Noun", "Adj", "Verb", "Pron", "Adv", "Conj", "Ques", "Postp", "Det", "Num", "Dup", "Interj", "Punc",
    )
    private val SECONDARY_POS_LIST = listOf(
        "None", "ProperNoun", "Abbreviation", "Time", "PersonalPron", "DemonstrativePron", "QuantitivePron",
        "QuestionPron", "ReflexivePron", "Card", "Ord", "Dist", "PCDat", "PCAbl", "PCNom", "PCGen", "PCIns", "PCAcc",
    )

    private const val LEMMA_MODE_MASK = 0x03
    private const val LEMMA_MODE_ROOT = 0
    private const val LEMMA_MODE_VERB_MAK = 1
    private const val LEMMA_MODE_VERB_MEK = 2
    private const val FLAG_HAS_PRON = 1 shl 2
    private const val FLAG_HAS_REF = 1 shl 3
    private const val FLAG_HAS_INDEX = 1 shl 4
    private const val FLAG_HAS_KEY = 1 shl 5

    private fun defaultItemKey(root: String, lemma: String, primaryPos: String, secondaryPos: String, attributes: Int): String {
        if ((attributes and RA_DUMMY) != 0) return "${root}_Noun_CompoundRoot"
        val normLemma = normalizeCircumflex(lemma)
        return if (secondaryPos == "None") "${normLemma}_$primaryPos" else "${normLemma}_${primaryPos}_$secondaryPos"
    }

    class Decoded(val items: List<DictionaryItem>, val prior: MorphPrior?)

    /** Decodes an `AMR1` or `AMR2` payload; [input] is read from its position to its limit. */
    fun parseBinaryDictionaryWithPrior(input: ByteBuffer): Decoded {
        // Work on a zero-based little-endian view so offsets match the TypeScript ones.
        val bytes = input.slice().order(ByteOrder.LITTLE_ENDIAN)
        val length = bytes.limit()
        fun u8(i: Int) = bytes.get(i).toInt() and 0xFF
        if (length < 19 || u8(0) != MAGIC_0 || u8(1) != MAGIC_1 || u8(2) != MAGIC_2 || u8(3) != MAGIC_3) {
            throw IllegalArgumentException("autr: Geçersiz biçimbilim ikili başlığı (AMR1 bekleniyordu).")
        }
        val version = u8(4)
        if (version != FORMAT_VERSION_V1 && version != FORMAT_VERSION_V2) {
            throw IllegalArgumentException("autr: Desteklenmeyen biçimbilim biçim sürümü: $version.")
        }

        var offset = 5
        val itemCount = bytes.getInt(offset); offset += 4
        val attrPaletteLen = bytes.getShort(offset).toInt() and 0xFFFF; offset += 2
        val attrPalette = IntArray(attrPaletteLen)
        for (i in 0 until attrPaletteLen) {
            attrPalette[i] = bytes.getInt(offset)
            offset += 4
        }
        val rootsByteLen = bytes.getInt(offset); offset += 4
        val extrasByteLen = bytes.getInt(offset); offset += 4

        val wideAttr = attrPaletteLen > 255
        val attrColLen = if (wideAttr) itemCount * 2 else itemCount

        val prefixOff = offset; offset += itemCount
        val suffixOff = offset; offset += itemCount
        val rootOff0 = offset; offset += rootsByteLen
        val posSecOff = offset; offset += itemCount
        val attrOff = offset; offset += attrColLen
        val flagsOff = offset; offset += itemCount
        val extrasOff = offset
        val priorOffset = offset + extrasByteLen

        val curRootBytes = ByteArray(256)
        val items = ArrayList<DictionaryItem>(itemCount)
        val pendingRefs = ArrayList<IntArray>()
        val secCount = SECONDARY_POS_LIST.size

        var rootOff = 0
        var extOff = 0

        fun readVarint(): Int {
            var result = 0
            var shift = 0
            while (true) {
                val b = u8(extrasOff + extOff++)
                result = result or ((b and 0x7f) shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
        }

        fun readString(): String {
            val len = readVarint()
            val s = Js.decodeUtf8(bytes, extrasOff + extOff, len)
            extOff += len
            return s
        }

        for (i in 0 until itemCount) {
            val p = u8(prefixOff + i)
            val s = u8(suffixOff + i)
            for (j in 0 until s) curRootBytes[p + j] = bytes.get(rootOff0 + rootOff + j)
            rootOff += s
            val root = Js.decodeUtf8(curRootBytes, 0, p + s)

            val ps = u8(posSecOff + i)
            val primaryPos = PRIMARY_POS_LIST[ps / secCount]
            val secondaryPos = SECONDARY_POS_LIST[ps % secCount]
            val aIdx = if (wideAttr) u8(attrOff + i * 2) or (u8(attrOff + i * 2 + 1) shl 8) else u8(attrOff + i)
            val attributes = attrPalette[aIdx]
            val flags = u8(flagsOff + i)

            val lemma = when (flags and LEMMA_MODE_MASK) {
                LEMMA_MODE_ROOT -> root
                LEMMA_MODE_VERB_MAK -> "${root}mak"
                LEMMA_MODE_VERB_MEK -> "${root}mek"
                else -> readString()
            }
            val pronunciation = if ((flags and FLAG_HAS_PRON) != 0) readString() else root
            if ((flags and FLAG_HAS_REF) != 0) pendingRefs.add(intArrayOf(i, readVarint()))
            val index = if ((flags and FLAG_HAS_INDEX) != 0) readVarint() else 0
            val key = if ((flags and FLAG_HAS_KEY) != 0) readString() else defaultItemKey(root, lemma, primaryPos, secondaryPos, attributes)

            items.add(DictionaryItem(key, lemma, root, pronunciation, primaryPos, secondaryPos, attributes, index, null))
        }

        for ((itemIdx, refIdx) in pendingRefs.map { it[0] to it[1] }) {
            val item = items.getOrNull(itemIdx)
            val ref = items.getOrNull(refIdx)
            if (item != null && ref != null) item.referenceItem = ref
        }

        val prior = if (version == FORMAT_VERSION_V2 && priorOffset < length) MorphPrior.decode(bytes, priorOffset, items) else null
        return Decoded(items, prior)
    }

    fun parseBinaryDictionary(input: ByteBuffer): List<DictionaryItem> = parseBinaryDictionaryWithPrior(input).items
}
