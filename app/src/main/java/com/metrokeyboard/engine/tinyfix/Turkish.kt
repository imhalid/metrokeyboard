package com.metrokeyboard.engine.tinyfix

/**
 * Port of tinyfix-tr src/turkish.ts: Turkish-aware casing and letter helpers.
 * Never use Kotlin's lowercase()/uppercase() on user text directly: Locale.ROOT turns "İ" into "i̇" (two chars,
 * offsets shift) and "I" into "i". These functions keep one UTF-16 unit per letter for Turkish text.
 */
object Turkish {
    const val LETTERS = "A-Za-zÇĞİÖŞÜçğıöşüÂÎÛâîû"
    private const val LETTER_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyzÇĞİÖŞÜçğıöşüÂÎÛâîû"

    const val ALPHABET = "abcçdefgğhıijklmnoöprsştuüvyz"

    fun lowerTr(text: String): String {
        // JS: text.replaceAll("I", "ı").replaceAll("İ", "i").toLowerCase().replaceAll("’", "'")
        return text.replace('I', 'ı').replace('İ', 'i').lowercase().replace('’', '\'')
    }

    fun upperTr(text: String): String = text.replace('i', 'İ').replace('ı', 'I').uppercase()

    /** `/^[LETTERS]$/.test(char)`: exactly one Turkish/ASCII letter. */
    fun isLetter(char: String): Boolean = char.length == 1 && isLetter(char[0])

    fun isLetter(c: Char): Boolean = LETTER_CHARS.indexOf(c) >= 0

    fun isUpperInitial(word: String): Boolean {
        val first = if (word.isEmpty()) "" else word.substring(0, 1)
        return first != lowerTr(first)
    }

    fun isAllUpper(word: String): Boolean = word.length > 1 && word == upperTr(word) && word != lowerTr(word)

    /** Gives the replacement the typed word's casing: "Cok" becomes "Çok", "COK" becomes "ÇOK". */
    fun matchCase(typed: String, replacement: String): String {
        if (isAllUpper(typed)) return upperTr(replacement)
        if (isUpperInitial(typed)) {
            val head = if (replacement.isEmpty()) "" else replacement.substring(0, 1)
            return upperTr(head) + (if (replacement.isEmpty()) "" else replacement.substring(1))
        }
        return replacement
    }

    private val TOGGLE: Map<String, String> = mapOf(
        "c" to "ç", "g" to "ğ", "i" to "ı", "o" to "ö", "s" to "ş", "u" to "ü",
        "ı" to "i", "ç" to "c", "ğ" to "g", "ö" to "o", "ş" to "s", "ü" to "u",
    )
    private val ASCII_SIDE = setOf('c', 'g', 'i', 'o', 's', 'u')

    /**
     * Words that differ from a lowercase word only in Turkish marks: "cok" gives "çok", "çök", "cök"...
     * Only ASCII letters are toggled, except a leading "ı" (how a typed capital "I" lowercases).
     */
    fun markVariants(word: String, limit: Int = 512): List<String> {
        val positions = ArrayList<Int>()
        for (index in word.indices) {
            val char = word[index]
            if (char in ASCII_SIDE || (char == 'ı' && index == 0)) positions.add(index)
        }
        val variants = ArrayList<String>()
        // Math.min(2 ** n, limit); 2 ** n overflows Int past 30 positions, the limit caps it anyway.
        val count = if (positions.size >= 31) limit else minOf(1 shl positions.size, limit)
        // JS spreads the word by code points ([...word]) but indexes it with UTF-16 positions; reproduce that.
        val codePoints: List<String> = run {
            val list = ArrayList<String>()
            var i = 0
            while (i < word.length) {
                val cp = word.codePointAt(i)
                val n = Character.charCount(cp)
                list.add(word.substring(i, i + n))
                i += n
            }
            list
        }
        for (mask in 1 until count) {
            val chars = arrayOfNulls<String>(maxOf(codePoints.size, (positions.lastOrNull() ?: -1) + 1))
            for (i in codePoints.indices) chars[i] = codePoints[i]
            positions.forEachIndexed { bit, position ->
                if (bit < 31 && (mask and (1 shl bit)) != 0) chars[position] = TOGGLE[chars[position]]
            }
            val sb = StringBuilder()
            for (c in chars) if (c != null) sb.append(c)
            variants.add(sb.toString())
        }
        return variants
    }

    fun hasTurkishMarks(text: String): Boolean {
        for (c in text) if ("çğıöşüÇĞİÖŞÜ".indexOf(c) >= 0) return true
        return false
    }

    private fun unmarked(c: Char): Char = when (c) {
        'ç' -> 'c'; 'ğ' -> 'g'; 'ı' -> 'i'; 'ö' -> 'o'; 'ş' -> 's'; 'ü' -> 'u'
        'Ç' -> 'C'; 'Ğ' -> 'G'; 'İ' -> 'I'; 'Ö' -> 'O'; 'Ş' -> 'S'; 'Ü' -> 'U'
        else -> c
    }

    /** Replaces Turkish letters with their plain forms inside the given [start, end) ranges; the length stays the same. */
    fun stripMarksIn(text: String, ranges: List<IntArray>): String {
        if (ranges.isEmpty()) return text
        val chars = text.toCharArray()
        for (range in ranges) {
            val start = range[0]
            val end = range[1]
            for (i in maxOf(0, start) until minOf(end, chars.size)) chars[i] = unmarked(chars[i])
        }
        return String(chars)
    }

    /** Turkish Q keyboard rows, used to judge how likely a slip of the fingers is. */
    private val KEYBOARD_ROWS = arrayOf("qwertyuıopğü", "asdfghjklşi", "zxcvbnmöç")
    private val NEAR: Map<String, Set<String>> = run {
        val near = LinkedHashMap<String, Set<String>>()
        KEYBOARD_ROWS.forEachIndexed { rowIndex, row ->
            row.forEachIndexed { keyIndex, key ->
                val set = LinkedHashSet<String>()
                val around = arrayOf(
                    intArrayOf(rowIndex, keyIndex - 1),
                    intArrayOf(rowIndex, keyIndex + 1),
                    intArrayOf(rowIndex - 1, keyIndex),
                    intArrayOf(rowIndex - 1, keyIndex + 1),
                    intArrayOf(rowIndex + 1, keyIndex),
                    intArrayOf(rowIndex + 1, keyIndex - 1),
                )
                for ((r, c) in around) {
                    val rowText = KEYBOARD_ROWS.getOrNull(r) ?: continue
                    if (c in rowText.indices) set.add(rowText[c].toString())
                }
                near[key.toString()] = set
            }
        }
        near
    }

    fun areNearKeys(first: String, second: String): Boolean = NEAR[first]?.contains(second) ?: false
}
