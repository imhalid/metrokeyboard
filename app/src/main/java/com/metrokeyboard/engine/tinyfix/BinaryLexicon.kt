package com.metrokeyboard.engine.tinyfix

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Port of tinyfix-tr src/lexicon-binary.ts (decoder only): the `ALX1` lexicon.
 * Columnar 1-byte-alphabet front-coded unigrams, split-CSR bigrams keyed by unigram ids, Bloom tiers for rare
 * protection-only forms. Reads straight from [bytes] (may be a memory-mapped asset); only the CSR tables and the
 * block/bucket index are decoded onto the heap.
 *
 * Not thread-safe: [findExactId] keeps a one-entry cache (as in TypeScript).
 */
class BinaryLexicon(bytes: ByteBuffer) {
    private val buf: ByteBuffer = bytes.duplicate().order(ByteOrder.LITTLE_ENDIAN)
    private val base: Int = buf.position()

    private val blockSize: Int
    private val wordCount: Int
    private val totalFormCount: Int
    private val totalPairCount: Int
    private val capMax: Int
    private val quantTable: DoubleArray
    private val alphabetSize: Int
    private val charToByte = IntArray(65536)
    private val byteToChar: Array<String>
    private val prefixOff: Int
    private val suffixOff: Int
    private val charsOff: Int
    private val countsOff: Int
    private val capsOff: Int
    private val blkCharOff: IntArray
    private val bktLo: IntArray
    private val bktHi: IntArray
    private val byFirst: CsrTable
    private val bySecond: CsrTable
    private val blooms: List<BloomTier>
    private val queryBuf = IntArray(MAX_WORD_LEN)
    private var lastForm: String = ""
    private var lastId = -2

    private class CsrTable(val keys: IntArray, val offsets: IntArray, val values: IntArray, val countsOff: Int)
    private class BloomTier(val returnCount: Int, val kHashes: Int, val wordCount: Int, val nBits: Long, val bitsOff: Int)

    private fun u8(off: Int): Int = buf.get(base + off).toInt() and 0xFF
    private fun u16(off: Int): Int = buf.getShort(base + off).toInt() and 0xFFFF
    private fun u32(off: Int): Int {
        val v = buf.getInt(base + off)
        require(v >= 0) { "autr: ALX1 field too large" }
        return v
    }

    init {
        val length = buf.remaining()
        if (length < 57 || u8(0) != MAGIC_0 || u8(1) != MAGIC_1 || u8(2) != MAGIC_2 || u8(3) != MAGIC_3) {
            throw IllegalArgumentException("autr: Geçersiz sözlük ikili başlığı (ALX1 bekleniyordu).")
        }
        val version = u8(4)
        if (version != FORMAT_VERSION) throw IllegalArgumentException("autr: Desteklenmeyen sözlük biçim sürümü: $version.")

        var off = 5
        blockSize = u8(off++)
        val exactCountMax = u8(off++)
        val countBuckets = u16(off); off += 2
        val countMaxVal = buf.getInt(base + off).toLong() and 0xFFFFFFFFL; off += 4
        capMax = u8(off++)
        quantTable = buildQuantTable(exactCountMax, countBuckets, countMaxVal.toDouble())

        val alphabetByteLen = u16(off); off += 2
        val alphabet = Js.decodeUtf8(buf, base + off, alphabetByteLen)
        off += alphabetByteLen

        alphabetSize = alphabet.length + 1
        byteToChar = Array(alphabetSize) { "" }
        for (i in alphabet.indices) {
            val ch = alphabet[i]
            charToByte[ch.code] = i + 1
            byteToChar[i + 1] = ch.toString()
        }

        wordCount = u32(off); off += 4
        val charsByteLen = u32(off); off += 4

        val csr1Groups = u32(off); off += 4
        val csr1Pairs = u32(off); off += 4
        val csr1MetaLen = u32(off); off += 4
        val csr1InnerLen = u32(off); off += 4
        val csr2Groups = u32(off); off += 4
        val csr2Pairs = u32(off); off += 4
        val csr2MetaLen = u32(off); off += 4
        val csr2InnerLen = u32(off); off += 4

        val bloomCount = u8(off++)
        val bloomMeta = ArrayList<IntArray>() // returnCount, kHashes, wordCount, byteLen
        for (i in 0 until bloomCount) {
            val returnCount = u8(off++)
            val kHashes = u8(off++)
            val bloomWords = u32(off); off += 4
            val byteLen = u32(off); off += 4
            bloomMeta.add(intArrayOf(returnCount, kHashes, bloomWords, byteLen))
        }

        val n = wordCount
        prefixOff = off; off += n
        suffixOff = off; off += n
        charsOff = off; off += charsByteLen
        countsOff = off; off += n
        capsOff = off; off += n

        val d1 = decodeCsrPartition(off, csr1Groups, csr1Pairs, csr1MetaLen, csr1InnerLen)
        byFirst = d1.first
        off = d1.second
        val d2 = decodeCsrPartition(off, csr2Groups, csr2Pairs, csr2MetaLen, csr2InnerLen)
        bySecond = d2.first
        off = d2.second

        val tiers = ArrayList<BloomTier>()
        var bloomWordTotal = 0
        for (m in bloomMeta) {
            tiers.add(BloomTier(m[0], m[1], m[2], m[3].toLong() * 8, off))
            off += m[3]
            bloomWordTotal += m[2]
        }
        blooms = tiers
        totalFormCount = n + bloomWordTotal
        totalPairCount = csr1Pairs + csr2Pairs

        // Block offsets & 2-byte prefix bucket table in a single pass.
        val blkSize = blockSize
        val nBlocks = if (n == 0) 0 else (n + blkSize - 1) / blkSize
        blkCharOff = IntArray(nBlocks)
        val cSize = alphabetSize
        val totalBuckets = cSize * cSize
        val bucketStart = IntArray(totalBuckets) { -1 }
        val bucketEnd = IntArray(totalBuckets) { -1 }

        var charPos = 0
        for (blk in 0 until nBlocks) {
            blkCharOff[blk] = charPos
            val b = blk * blkSize
            val end = if (b + blkSize < n) b + blkSize else n
            val len0 = u8(suffixOff + b)
            val b0 = if (len0 > 0) u8(charsOff + charPos) else 0
            val b1 = if (len0 > 1) u8(charsOff + charPos + 1) else 0
            val bkt = b0 * cSize + b1
            if (bucketStart[bkt] == -1) bucketStart[bkt] = blk
            bucketEnd[bkt] = blk + 1
            for (i in b until end) charPos += u8(suffixOff + i)
        }

        bktLo = IntArray(totalBuckets)
        bktHi = IntArray(totalBuckets)
        var lastSeen = 0
        for (bkt in 0 until totalBuckets) {
            if (bucketStart[bkt] != -1) {
                bktLo[bkt] = if (bucketStart[bkt] > 0) bucketStart[bkt] - 1 else 0
                bktHi[bkt] = bucketEnd[bkt]
                lastSeen = bucketEnd[bkt] - 1
            } else {
                bktLo[bkt] = lastSeen
                bktHi[bkt] = if (lastSeen + 1 < nBlocks) lastSeen + 1 else nBlocks
            }
        }
    }

    val size: Int get() = totalFormCount
    val exactSize: Int get() = wordCount
    val pairCount: Int get() = totalPairCount

    private fun decodeCsrPartition(startOffset: Int, groupCount: Int, pairCount: Int, metaLen: Int, innerLen: Int): Pair<CsrTable, Int> {
        val keys = IntArray(groupCount)
        val offsets = IntArray(groupCount + 1)
        val values = IntArray(pairCount)

        var mOff = startOffset
        val metaEnd = startOffset + metaLen
        var iOff = metaEnd
        val innerEnd = metaEnd + innerLen

        var curKey = 0
        var curPair = 0
        for (g in 0 until groupCount) {
            var dk = 0
            var shift = 0
            while (true) {
                val b = u8(mOff++)
                dk = dk or ((b and 0x7f) shl shift)
                if ((b and 0x80) == 0) break
                shift += 7
            }
            curKey += dk
            keys[g] = curKey
            offsets[g] = curPair

            var deg = 0
            shift = 0
            while (true) {
                val b = u8(mOff++)
                deg = deg or ((b and 0x7f) shl shift)
                if ((b and 0x80) == 0) break
                shift += 7
            }

            var curVal = 0
            for (j in 0 until deg) {
                var dv = 0
                shift = 0
                while (true) {
                    val b = u8(iOff++)
                    dv = dv or ((b and 0x7f) shl shift)
                    if ((b and 0x80) == 0) break
                    shift += 7
                }
                curVal += dv
                values[curPair++] = curVal
            }
        }
        offsets[groupCount] = curPair
        return Pair(CsrTable(keys, offsets, values, innerEnd), innerEnd + pairCount)
    }

    private fun lookupCsr(table: CsrTable, outerId: Int, innerId: Int): Int {
        val keys = table.keys
        var lo = 0
        var hi = keys.size - 1
        var group = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val k = keys[mid]
            if (k == outerId) {
                group = mid
                break
            }
            if (k < outerId) lo = mid + 1 else hi = mid - 1
        }
        if (group == -1) return 0

        var pLo = table.offsets[group]
        var pHi = table.offsets[group + 1] - 1
        val values = table.values
        while (pLo <= pHi) {
            val mid = (pLo + pHi) ushr 1
            val v = values[mid]
            if (v == innerId) return u8(table.countsOff + mid)
            if (v < innerId) pLo = mid + 1 else pHi = mid - 1
        }
        return 0
    }

    private fun bloomHas(tier: BloomTier, word: String): Boolean {
        var h1 = 0x811c9dc5.toInt()
        var h2 = 0x9e3779b9.toInt()
        for (i in word.indices) {
            val c = word[i].code
            h1 = (h1 xor c) * 0x01000193
            h2 = (h2 xor (c + i)) * 0x85ebca6b.toInt()
        }
        h1 = h1 xor (h1 ushr 16)
        h1 *= 0x85ebca6b.toInt()
        h1 = h1 xor (h1 ushr 13)
        h2 = h2 xor (h2 ushr 16)
        h2 *= 0xc2b2ae35.toInt()
        h2 = h2 xor (h2 ushr 16)
        for (i in 0 until tier.kHashes) {
            val idx = ((h1 + i * h2).toLong() and 0xFFFFFFFFL) % tier.nBits
            val byte = u8(tier.bitsOff + (idx ushr 3).toInt())
            if ((byte and (1 shl (idx and 7).toInt())) == 0) return false
        }
        return true
    }

    private fun findExactId(form: String): Int {
        if (form == lastForm && lastId != -2) return lastId
        val qLen = form.length
        if (qLen == 0 || qLen > MAX_WORD_LEN || wordCount == 0) return remember(form, -1)

        val qBuf = queryBuf
        for (i in 0 until qLen) {
            val code = charToByte[form[i].code]
            if (code == 0) return remember(form, -1)
            qBuf[i] = code
        }

        val b0 = qBuf[0]
        val b1 = if (qLen > 1) qBuf[1] else 0
        val bkt = b0 * alphabetSize + b1
        var lo = bktLo[bkt]
        var hi = bktHi[bkt] - 1
        val blkSize = blockSize

        var blk = lo
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val idx = mid * blkSize
            val cOff = blkCharOff[mid]
            val hLen = u8(suffixOff + idx)
            val m = if (hLen < qLen) hLen else qLen
            var cmp = 0
            for (j in 0 until m) {
                val diff = u8(charsOff + cOff + j) - qBuf[j]
                if (diff != 0) {
                    cmp = diff
                    break
                }
            }
            if (cmp == 0) cmp = hLen - qLen
            if (cmp == 0) return remember(form, idx)
            if (cmp < 0) {
                blk = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }

        val first = blk * blkSize
        val end = if (first + blkSize < wordCount) first + blkSize else wordCount
        var pos = blkCharOff[blk]
        val len0 = u8(suffixOff + first)
        var matched = 0
        run {
            val m = if (len0 < qLen) len0 else qLen
            while (matched < m && u8(charsOff + pos + matched) == qBuf[matched]) matched++
            if (matched == len0 && len0 == qLen) return remember(form, first)
            // If entry 0 is already > query, query cannot exist in this block.
            if (matched < m) {
                if (u8(charsOff + pos + matched) > qBuf[matched]) return remember(form, -1)
            } else if (len0 > qLen) {
                return remember(form, -1)
            }
        }
        pos += len0

        for (i in first + 1 until end) {
            val p = u8(prefixOff + i)
            val s = u8(suffixOff + i)
            if (p < matched) break
            if (p == matched) {
                var j = 0
                val rem = qLen - p
                val m = if (s < rem) s else rem
                while (j < m && u8(charsOff + pos + j) == qBuf[p + j]) j++
                matched = p + j
                if (j == m) {
                    if (s == rem) return remember(form, i)
                    if (s > rem) break
                } else if (u8(charsOff + pos + j) > qBuf[p + j]) {
                    break
                }
            }
            pos += s
        }
        return remember(form, -1)
    }

    private fun remember(form: String, id: Int): Int {
        lastForm = form
        lastId = id
        return id
    }

    fun count(form: String): Double {
        val id = findExactId(form)
        if (id != -1) return quantTable[u8(countsOff + id)]
        // Apostrophe forms are never stored in Bloom tail filters; skip probing them to prevent phantom matches.
        if (form.indexOf('\'') >= 0) return 0.0
        for (b in blooms) {
            if (bloomHas(b, form)) return b.returnCount.toDouble()
        }
        return 0.0
    }

    /** Returns the exact-table count only (skipping protection-only Bloom filters). */
    fun exactCount(form: String): Double {
        val id = findExactId(form)
        return if (id != -1) quantTable[u8(countsOff + id)] else 0.0
    }

    fun capitalShare(form: String): Double {
        val id = findExactId(form)
        if (id == -1 || capMax == 0) return 0.0
        return u8(capsOff + id).toDouble() / capMax
    }

    fun pair(first: String, second: String): Double {
        val id2 = findExactId(second)
        if (id2 == -1) return 0.0
        val id1 = findExactId(first)
        if (id1 == -1) return 0.0
        val q2 = lookupCsr(bySecond, id2, id1)
        if (q2 != 0) return quantTable[q2]
        val q1 = lookupCsr(byFirst, id1, id2)
        return if (q1 != 0) quantTable[q1] else 0.0
    }

    /** Reconstructs the exact-table entries as TSV (for debugging/diagnostics). */
    fun toTsv(): Pair<String, String> {
        val words = arrayOfNulls<String>(wordCount)
        val cur = IntArray(MAX_WORD_LEN)
        var charPos = 0
        val uLines = ArrayList<String>()
        for (i in 0 until wordCount) {
            val p = u8(prefixOff + i)
            val s = u8(suffixOff + i)
            for (j in 0 until s) cur[p + j] = u8(charsOff + charPos++)
            val sb = StringBuilder()
            for (j in 0 until p + s) sb.append(byteToChar[cur[j]])
            val w = sb.toString()
            words[i] = w
            val c = quantTable[u8(countsOff + i)]
            val cp = if (capMax == 0) 0.0 else Js.round((c * u8(capsOff + i)) / capMax)
            uLines.add("$w\t${jsNumberString(c)}\t${jsNumberString(cp)}")
        }
        val bLines = ArrayList<String>()
        for (g in byFirst.keys.indices) {
            val w1 = words[byFirst.keys[g]]
            for (p in byFirst.offsets[g] until byFirst.offsets[g + 1]) {
                bLines.add("$w1 ${words[byFirst.values[p]]}\t${jsNumberString(quantTable[u8(byFirst.countsOff + p)])}")
            }
        }
        for (g in bySecond.keys.indices) {
            val w2 = words[bySecond.keys[g]]
            for (p in bySecond.offsets[g] until bySecond.offsets[g + 1]) {
                bLines.add("${words[bySecond.values[p]]} $w2\t${jsNumberString(quantTable[u8(bySecond.countsOff + p)])}")
            }
        }
        return Pair(uLines.joinToString("\n"), bLines.joinToString("\n"))
    }

    companion object {
        private const val MAGIC_0 = 0x41 // 'A'
        private const val MAGIC_1 = 0x4c // 'L'
        private const val MAGIC_2 = 0x58 // 'X'
        private const val MAGIC_3 = 0x31 // '1'
        private const val FORMAT_VERSION = 1
        private const val MAX_WORD_LEN = 128

        private fun buildQuantTable(exactMax: Int, buckets: Int, maxVal: Double): DoubleArray {
            val table = DoubleArray(buckets)
            var i = 0
            while (i < exactMax && i < buckets) {
                table[i] = i.toDouble()
                i++
            }
            val logBuckets = buckets - exactMax
            if (logBuckets > 1 && exactMax > 0 && maxVal > exactMax) {
                val step = StrictMath.log(maxVal / exactMax) / (logBuckets - 1)
                for (k in 0 until logBuckets) {
                    val idx = exactMax + k
                    // Uint32Array store; indexes past the table end are ignored like a typed array.
                    if (idx in 0 until buckets) {
                        table[idx] = Js.toUint32(Js.round(exactMax * StrictMath.exp(k * step))).toDouble()
                    }
                }
            } else if (logBuckets == 1) {
                table[exactMax] = exactMax.toDouble()
            }
            return table
        }

        /** Integral counts print like JS numbers ("12", not "12.0"). */
        internal fun jsNumberString(x: Double): String =
            if (x == Math.floor(x) && !x.isInfinite() && Math.abs(x) < 1e21) x.toLong().toString() else x.toString()
    }
}
