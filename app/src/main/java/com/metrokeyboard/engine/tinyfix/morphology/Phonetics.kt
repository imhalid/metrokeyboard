package com.metrokeyboard.engine.tinyfix.morphology

/**
 * Port of tinyfix-tr src/morphology/phonetics.ts: Turkish phonological helpers, phonetic attribute bitmasks and
 * suffix template surface generation. Adapted from Zemberek's TurkishAlphabet, AttributesHelper and
 * SurfaceTransition (Apache 2.0).
 */

const val PA_LAST_VOWEL = 1 shl 0
const val PA_LAST_CONSONANT = 1 shl 1
const val PA_VOWEL_FRONT = 1 shl 2
const val PA_VOWEL_BACK = 1 shl 3
const val PA_VOWEL_ROUND = 1 shl 4
const val PA_VOWEL_UNROUND = 1 shl 5
const val PA_LAST_VOICED = 1 shl 6
const val PA_LAST_VOICELESS = 1 shl 7
const val PA_LAST_VOICELESS_STOP = 1 shl 8
const val PA_FIRST_VOWEL = 1 shl 9
const val PA_FIRST_CONSONANT = 1 shl 10
const val PA_HAS_NO_VOWEL = 1 shl 11
const val PA_EXPECTS_VOWEL = 1 shl 12
const val PA_EXPECTS_CONSONANT = 1 shl 13
const val PA_CANNOT_TERMINATE = 1 shl 14
const val PA_LAST_LETTER_DROPPED = 1 shl 15
const val PA_MODIFIED_PRONOUN = 1 shl 16
const val PA_UNMODIFIED_PRONOUN = 1 shl 17

const val SURFACE_CACHE_SIZE = 64

// Suffix template token kinds.
const val TOKEN_LETTER = 0
const val TOKEN_A_VOWEL = 1
const val TOKEN_I_VOWEL = 2
const val TOKEN_APPEND = 3
const val TOKEN_DEVOICE_FIRST = 4
const val TOKEN_LAST_VOICED = 5
const val TOKEN_LAST_NOT_VOICED = 6

object Phonetics {
    fun isVowel(ch: Char): Boolean = when (ch) {
        'a', 'e', 'ı', 'i', 'o', 'ö', 'u', 'ü', 'â', 'î', 'û' -> true
        else -> false
    }

    /** String form for call sites that pass `str[i] ?? ""` in TypeScript: "" is not a vowel. */
    fun isVowel(ch: String): Boolean = ch.length == 1 && isVowel(ch[0])

    fun isFrontVowel(ch: Char): Boolean = when (ch) {
        'e', 'i', 'ö', 'ü', 'î' -> true
        else -> false
    }

    fun isRoundedVowel(ch: Char): Boolean = when (ch) {
        'o', 'ö', 'u', 'ü', 'û' -> true
        else -> false
    }

    fun isVoiceless(ch: Char): Boolean = when (ch) {
        'ç', 'f', 'h', 'k', 'p', 's', 'ş', 't' -> true
        else -> false
    }

    fun isVoicelessStop(ch: Char): Boolean = when (ch) {
        'ç', 'k', 'p', 't' -> true
        else -> false
    }

    fun isVoicelessStop(ch: String): Boolean = ch.length == 1 && isVoicelessStop(ch[0])

    fun voiceChar(ch: Char): Char = when (ch) {
        'p' -> 'b'
        'ç' -> 'c'
        't' -> 'd'
        'k' -> 'ğ'
        'g' -> 'ğ'
        else -> ch
    }

    fun devoiceChar(ch: String): String = when (ch) {
        "b" -> "p"
        "c" -> "ç"
        "d" -> "t"
        "g" -> "k"
        else -> ch
    }

    fun countVowels(word: CharSequence): Int {
        var count = 0
        for (i in 0 until word.length) if (isVowel(word[i])) count++
        return count
    }

    fun containsVowel(word: CharSequence): Boolean {
        for (i in 0 until word.length) if (isVowel(word[i])) return true
        return false
    }

    fun hasCircumflex(word: String): Boolean {
        for (c in word) if (c == 'â' || c == 'î' || c == 'û') return true
        return false
    }

    fun normalizeCircumflex(word: String): String {
        if (!hasCircumflex(word)) return word
        val sb = StringBuilder(word.length)
        for (ch in word) {
            sb.append(
                when (ch) {
                    'â' -> 'a'
                    'î' -> 'i'
                    'û' -> 'u'
                    else -> ch
                },
            )
        }
        return sb.toString()
    }

    /** Packs the 6 phonetic bits that surface generation depends on into a 0..63 index. */
    fun surfaceCacheKey(attrs: Int): Int =
        (if ((attrs and PA_LAST_VOWEL) != 0) 1 else 0) or
            (if ((attrs and PA_VOWEL_BACK) != 0) 2 else 0) or
            (if ((attrs and PA_VOWEL_FRONT) != 0) 4 else 0) or
            (if ((attrs and PA_VOWEL_ROUND) != 0) 8 else 0) or
            (if ((attrs and PA_VOWEL_UNROUND) != 0) 16 else 0) or
            (if ((attrs and PA_LAST_VOICELESS) != 0) 32 else 0)

    private const val VOWEL_HARMONY_MASK = PA_VOWEL_FRONT or PA_VOWEL_BACK or PA_VOWEL_ROUND or PA_VOWEL_UNROUND

    /**
     * Computes phonetic attributes for [seq], transferring vowel harmony from [predecessorAttrs] if [seq] contains no
     * vowels (e.g. consonant-only suffixes like -m, -n, -k, -t, -z).
     */
    fun computePhoneticAttributes(seq: CharSequence, predecessorAttrs: Int = 0): Int {
        if (seq.isEmpty()) return predecessorAttrs

        var lastVowel = '\u0000'
        var hasLastVowel = false
        for (i in seq.length - 1 downTo 0) {
            if (isVowel(seq[i])) {
                lastVowel = seq[i]
                hasLastVowel = true
                break
            }
        }

        val first = seq[0]
        val last = seq[seq.length - 1]
        var attrs = 0

        if (hasLastVowel) {
            attrs = attrs or (if (isVowel(last)) PA_LAST_VOWEL else PA_LAST_CONSONANT)
            attrs = attrs or (if (isFrontVowel(lastVowel)) PA_VOWEL_FRONT else PA_VOWEL_BACK)
            attrs = attrs or (if (isRoundedVowel(lastVowel)) PA_VOWEL_ROUND else PA_VOWEL_UNROUND)
            attrs = attrs or (if (isVowel(first)) PA_FIRST_VOWEL else PA_FIRST_CONSONANT)
        } else {
            // Transfer only vowel harmony attributes from predecessor; recompute consonant/voicing bits cleanly.
            attrs = (predecessorAttrs and VOWEL_HARMONY_MASK) or PA_LAST_CONSONANT or PA_FIRST_CONSONANT or PA_HAS_NO_VOWEL
        }

        if (isVoiceless(last)) {
            attrs = attrs or PA_LAST_VOICELESS
            if (isVoicelessStop(last)) attrs = attrs or PA_LAST_VOICELESS_STOP
        } else {
            attrs = attrs or PA_LAST_VOICED
        }
        return attrs
    }

    /**
     * Tokenizes a Zemberek-style suffix template:
     * `A` low vowel harmony (a/e), `I` high vowel harmony, `+x` buffer letter after a vowel, `>x` consonant
     * assimilation, `~x` final unvoiced stop expecting a consonant, `!x` final voiced stop expecting a vowel.
     */
    fun tokenizeTemplate(template: String): List<SuffixTemplateToken> {
        val tokens = ArrayList<SuffixTemplateToken>()
        var i = 0
        fun at(index: Int): String = if (index < template.length) template[index].toString() else ""
        while (i < template.length) {
            val ch = at(i)
            i++
            when (ch) {
                "+" -> {
                    val next = at(i)
                    i++
                    when (next) {
                        "I" -> tokens.add(SuffixTemplateToken(TOKEN_I_VOWEL, ""))
                        "A" -> tokens.add(SuffixTemplateToken(TOKEN_A_VOWEL, ""))
                        else -> tokens.add(SuffixTemplateToken(TOKEN_APPEND, next))
                    }
                }
                ">" -> {
                    val next = at(i)
                    i++
                    tokens.add(SuffixTemplateToken(TOKEN_DEVOICE_FIRST, next))
                }
                "~" -> {
                    val next = at(i)
                    i++
                    tokens.add(SuffixTemplateToken(TOKEN_LAST_VOICED, next))
                }
                "!" -> {
                    val next = at(i)
                    i++
                    tokens.add(SuffixTemplateToken(TOKEN_LAST_NOT_VOICED, next))
                }
                "I" -> tokens.add(SuffixTemplateToken(TOKEN_I_VOWEL, ""))
                "A" -> tokens.add(SuffixTemplateToken(TOKEN_A_VOWEL, ""))
                else -> tokens.add(SuffixTemplateToken(TOKEN_LETTER, ch))
            }
        }
        return tokens
    }

    /**
     * Generates the concrete surface for a tokenized suffix template given the predecessor's phonetic attributes.
     * Returns null if vowel harmony cannot be resolved (e.g. a vowelless root without pronunciation).
     */
    fun generateSurface(tokens: List<SuffixTemplateToken>, phoneticAttrs: Int): String? {
        val sb = StringBuilder()
        var attrs = phoneticAttrs
        for (index in tokens.indices) {
            val token = tokens[index]
            if (sb.isNotEmpty()) attrs = computePhoneticAttributes(sb, phoneticAttrs)
            when (token.type) {
                TOKEN_LETTER, TOKEN_LAST_VOICED, TOKEN_LAST_NOT_VOICED -> sb.append(token.letter)
                TOKEN_A_VOWEL -> {
                    if (index == 0 && (phoneticAttrs and PA_LAST_VOWEL) != 0) {
                        // elided after a vowel
                    } else if ((attrs and PA_VOWEL_BACK) != 0) {
                        sb.append('a')
                    } else if ((attrs and PA_VOWEL_FRONT) != 0) {
                        sb.append('e')
                    } else {
                        return null
                    }
                }
                TOKEN_I_VOWEL -> {
                    if (index == 0 && (phoneticAttrs and PA_LAST_VOWEL) != 0) {
                        // elided after a vowel
                    } else if ((attrs and PA_VOWEL_FRONT) != 0 && (attrs and PA_VOWEL_UNROUND) != 0) {
                        sb.append('i')
                    } else if ((attrs and PA_VOWEL_BACK) != 0 && (attrs and PA_VOWEL_UNROUND) != 0) {
                        sb.append('ı')
                    } else if ((attrs and PA_VOWEL_BACK) != 0 && (attrs and PA_VOWEL_ROUND) != 0) {
                        sb.append('u')
                    } else if ((attrs and PA_VOWEL_FRONT) != 0 && (attrs and PA_VOWEL_ROUND) != 0) {
                        sb.append('ü')
                    } else {
                        return null
                    }
                }
                TOKEN_APPEND -> if ((attrs and PA_LAST_VOWEL) != 0) sb.append(token.letter)
                TOKEN_DEVOICE_FIRST -> {
                    val ch = if ((attrs and PA_LAST_VOICELESS) != 0) devoiceChar(token.letter) else token.letter
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    /** Updated phonetic attributes bitmask after consuming [surface] for a suffix transition. */
    fun computeNextPhoneticAttrs(surface: String, prevAttrs: Int, lastToken: SuffixTemplateToken?): Int {
        var attrs = computePhoneticAttributes(surface, prevAttrs)
        attrs = attrs and PA_CANNOT_TERMINATE.inv()
        if (lastToken != null) {
            if (lastToken.type == TOKEN_LAST_VOICED) {
                attrs = attrs or PA_EXPECTS_CONSONANT
            } else if (lastToken.type == TOKEN_LAST_NOT_VOICED) {
                attrs = attrs or PA_EXPECTS_VOWEL or PA_CANNOT_TERMINATE
            }
        }
        return attrs
    }
}
