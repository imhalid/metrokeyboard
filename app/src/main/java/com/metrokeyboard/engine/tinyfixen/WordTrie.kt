package com.metrokeyboard.engine.tinyfixen

/** A dictionary word within a small edit distance of a query: its index in the list the trie was built from. */
class TrieMatch(val index: Int, val distance: Int)

/**
 * Compact trie that finds dictionary words within a small edit distance of a query (insertions, deletions,
 * substitutions and adjacent swaps). Port of tinyfix's src/engine/trie.ts (Caleb Fahlgren, MIT).
 */
class WordTrie(words: List<String>) {
    private var character = IntArray(INITIAL)
    private var firstChild = IntArray(INITIAL)
    private var nextSibling = IntArray(INITIAL)
    private var wordIndex = IntArray(INITIAL)
    private var count = 1

    init {
        firstChild[0] = -1
        nextSibling[0] = -1
        wordIndex[0] = -1
        words.forEachIndexed { index, word -> insert(word, index) }
    }

    private fun grow() {
        val n = character.size * 2
        character = character.copyOf(n)
        firstChild = firstChild.copyOf(n)
        nextSibling = nextSibling.copyOf(n)
        wordIndex = wordIndex.copyOf(n)
    }

    private fun insert(word: String, index: Int) {
        var node = 0
        for (ch in word) node = findOrCreateChild(node, ch.code)
        wordIndex[node] = index
    }

    private fun findOrCreateChild(parent: Int, code: Int): Int {
        var child = firstChild[parent]
        while (child != -1) {
            if (character[child] == code) return child
            child = nextSibling[child]
        }
        if (count == character.size) grow()
        val created = count++
        character[created] = code
        firstChild[created] = -1
        nextSibling[created] = firstChild[parent]
        wordIndex[created] = -1
        firstChild[parent] = created
        return created
    }

    /** Every word within [maxEdits] of [query]. */
    fun search(query: String, maxEdits: Int): List<TrieMatch> {
        val width = query.length + 1
        val matches = ArrayList<TrieMatch>()
        val typed = IntArray(query.length) { query[it].code }

        fun walk(node: Int, previousCode: Int, row: IntArray, rowBefore: IntArray?) {
            var child = firstChild[node]
            while (child != -1) {
                val code = character[child]
                val next = IntArray(width)
                next[0] = row[0] + 1
                var smallest = next[0]
                for (column in 1 until width) {
                    val substitution = row[column - 1] + if (typed[column - 1] == code) 0 else 1
                    var value = minOf(row[column] + 1, next[column - 1] + 1, substitution)
                    val isSwap = rowBefore != null && column > 1 && typed[column - 1] == previousCode && typed[column - 2] == code
                    if (isSwap) value = minOf(value, rowBefore!![column - 2] + 1)
                    next[column] = value
                    if (value < smallest) smallest = value
                }
                val distance = next[width - 1]
                if (wordIndex[child] != -1 && distance <= maxEdits) matches += TrieMatch(wordIndex[child], distance)
                if (smallest <= maxEdits) walk(child, code, next, row)
                child = nextSibling[child]
            }
        }

        walk(0, -1, IntArray(width) { it }, null)
        return matches
    }

    private companion object {
        const val INITIAL = 1 shl 16
    }
}
