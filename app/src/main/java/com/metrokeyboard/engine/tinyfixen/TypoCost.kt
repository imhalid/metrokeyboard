package com.metrokeyboard.engine.tinyfixen

/**
 * Weighted edit distance: a lower cost means the typo is a more believable slip of the fingers on a QWERTY
 * keyboard. Port of tinyfix's src/engine/typoCost.ts (Caleb Fahlgren, MIT).
 */
object TypoCost {
    private val ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private const val VOWELS = "aeiou"

    private const val SWAP = 1.2
    private const val DOUBLED_KEY = 1.2
    private const val ADJACENT_KEY = 1.6
    private const val VOWEL_FOR_VOWEL = 2.0
    private const val EXTRA_NEARBY_KEY = 1.8
    private const val MISSED_KEY = 2.4
    private const val EXTRA_KEY = 3.0
    private const val WRONG_KEY = 3.4
    private const val FIRST_LETTER_PENALTY = 1.5

    private val neighbors: Map<Char, Set<Char>> = buildMap {
        ROWS.forEachIndexed { rowIndex, row ->
            row.forEachIndexed { keyIndex, key ->
                val near = HashSet<Char>()
                for ((otherRow, shift) in listOf(rowIndex to -1, rowIndex to 1, rowIndex - 1 to 0, rowIndex - 1 to 1, rowIndex + 1 to -1, rowIndex + 1 to 0)) {
                    ROWS.getOrNull(otherRow)?.getOrNull(keyIndex + shift)?.let { near += it }
                }
                put(key, near)
            }
        }
    }

    private fun isNearby(a: Char?, b: Char?) = a != null && b != null && neighbors[a]?.contains(b) == true

    private fun substitution(typed: Char, intended: Char): Double = when {
        isNearby(typed, intended) -> ADJACENT_KEY
        typed in VOWELS && intended in VOWELS -> VOWEL_FOR_VOWEL
        else -> WRONG_KEY
    }

    private fun extraKey(typed: String, position: Int): Double {
        val key = typed[position]
        val before = typed.getOrNull(position - 1)
        val after = typed.getOrNull(position + 1)
        if (key == before || key == after) return DOUBLED_KEY
        if (isNearby(key, before) || isNearby(key, after)) return EXTRA_NEARBY_KEY
        return EXTRA_KEY
    }

    private fun missedKey(intended: String, position: Int): Double =
        if (intended[position] == intended.getOrNull(position - 1)) DOUBLED_KEY else MISSED_KEY

    /** a slip on a word's first letter is less likely, so it costs more */
    private fun start(position: Int) = if (position == 0) FIRST_LETTER_PENALTY else 0.0

    fun cost(typed: String, intended: String): Double {
        val rows = typed.length + 1
        val columns = intended.length + 1
        val table = Array(rows) { DoubleArray(columns) }
        for (row in 1 until rows) table[row][0] = table[row - 1][0] + extraKey(typed, row - 1) + start(row - 1)
        for (column in 1 until columns) table[0][column] = table[0][column - 1] + missedKey(intended, column - 1) + start(column - 1)
        for (row in 1 until rows) {
            for (column in 1 until columns) {
                val typedKey = typed[row - 1]
                val intendedKey = intended[column - 1]
                val firstLetter = start(minOf(row, column) - 1)
                val replace = if (typedKey == intendedKey) 0.0 else substitution(typedKey, intendedKey) + firstLetter
                var best = minOf(
                    table[row - 1][column] + extraKey(typed, row - 1) + firstLetter,
                    table[row][column - 1] + missedKey(intended, column - 1) + firstLetter,
                    table[row - 1][column - 1] + replace,
                )
                val swapped = row > 1 && column > 1 && typedKey == intended[column - 2] && typed[row - 2] == intendedKey
                if (swapped) best = minOf(best, table[row - 2][column - 2] + SWAP)
                table[row][column] = best
            }
        }
        return table[rows - 1][columns - 1]
    }
}
