package com.metrokeyboard.engine

/**
 * What the user actually types: word counts, learned words and word pairs for next-word prediction.
 * Plain text persistence keeps it inspectable and easy to test.
 */
class UserHistory {
    private val unigrams = HashMap<String, Int>()
    private val bigrams = HashMap<String, HashMap<String, Int>>()
    private val learned = LinkedHashSet<String>()
    /** words the user refused to have corrected (they reverted the correction) */
    private val protected = HashSet<String>()
    /** T9: the word last chosen for a key sequence ("4254" -> içli), shown first next time */
    private val t9Choices = HashMap<String, String>()
    var dirty = false
        private set

    @Synchronized fun count(word: String) = unigrams[word] ?: 0

    @Synchronized fun isLearned(word: String) = word in learned
    @Synchronized fun learnedWords(): Set<String> = LinkedHashSet(learned)
    @Synchronized fun isProtected(word: String) = word in protected
    /** words (and spans) whose corrections the user undid */
    @Synchronized fun protectedWords(): Set<String> = HashSet(protected)

    @Synchronized fun t9Choice(digits: String): String? = t9Choices[digits]

    @Synchronized fun setT9Choice(digits: String, word: String) {
        if (t9Choices.put(digits, word) != word) dirty = true
    }

    @Synchronized fun recordWord(word: String, previous: String?) {
        if (word.isEmpty()) return
        unigrams[word] = (unigrams[word] ?: 0) + 1
        if (!previous.isNullOrEmpty()) {
            val m = bigrams.getOrPut(previous) { HashMap() }
            m[word] = (m[word] ?: 0) + 1
        }
        dirty = true
    }

    /** @return true when the word became a learned word now */
    @Synchronized fun learn(word: String): Boolean {
        dirty = true
        return learned.add(word)
    }

    /** everything about [word]: learned, counted, in word pairs (either side), chosen for T9, protected */
    @Synchronized fun forget(word: String) {
        learned.remove(word)
        unigrams.remove(word)
        bigrams.remove(word)
        val it = bigrams.values.iterator()
        while (it.hasNext()) {
            val m = it.next()
            m.remove(word)
            if (m.isEmpty()) it.remove()
        }
        t9Choices.values.removeAll { it == word }
        protected.remove(word)
        dirty = true
    }

    @Synchronized fun protect(word: String) {
        protected += word
        dirty = true
    }

    @Synchronized fun predictions(previous: String, limit: Int): List<String> =
        bigrams[previous]?.entries
            ?.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            ?.take(limit)?.map { it.key }
            .orEmpty()

    @Synchronized fun serialize(): String = buildString {
        for (w in learned) append("L\t").append(w).append('\n')
        for (w in protected) append("P\t").append(w).append('\n')
        for ((d, w) in t9Choices) append("T\t").append(d).append('\t').append(w).append('\n')
        for ((w, c) in unigrams) append("U\t").append(w).append('\t').append(c).append('\n')
        for ((a, m) in bigrams) for ((b, c) in m) append("B\t").append(a).append('\t').append(b).append('\t').append(c).append('\n')
    }.also { dirty = false }

    @Synchronized fun deserialize(text: String) {
        for (line in text.lineSequence()) {
            val p = line.split('\t')
            when (p.firstOrNull()) {
                "L" -> if (p.size >= 2) learned += p[1]
                "P" -> if (p.size >= 2) protected += p[1]
                "T" -> if (p.size >= 3) t9Choices[p[1]] = p[2]
                "U" -> if (p.size >= 3) unigrams[p[1]] = p[2].toIntOrNull() ?: 1
                "B" -> if (p.size >= 4) bigrams.getOrPut(p[1]) { HashMap() }[p[2]] = p[3].toIntOrNull() ?: 1
            }
        }
        dirty = false
    }

    @Synchronized fun clear() {
        unigrams.clear(); bigrams.clear(); learned.clear(); protected.clear(); t9Choices.clear(); dirty = true
    }
}
