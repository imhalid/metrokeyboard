package com.metrokeyboard.engine

/** A phone number of one of the user's contacts: what typing "@" and a name offers. */
data class Contact(val name: String, val phone: String, val starred: Boolean = false) {
    /** what goes into the text when it is picked: the name and the number together */
    val inserted: String get() = "$name ($phone)"
    /** how it shows in the suggestion bar */
    val label: String get() = "$name · $phone"
}

/**
 * The contacts the keyboard offers after "@" (see [InputLogic]): read from the phone's contacts
 * by the keyboard while its setting is on and the permission is given, held in memory only.
 * [contacts] is replaced as a whole (from a background thread), [find] reads whatever is there.
 */
class ContactBook {
    @Volatile var contacts: List<Contact> = emptyList()
        private set

    fun replace(list: List<Contact>) {
        // one entry per name and number (the same number is often stored twice, in two formats)
        val seen = HashSet<String>()
        contacts = list.filter { it.name.isNotBlank() && it.phone.isNotBlank() && seen.add(fold(it.name) + "|" + digits(it.phone)) }
    }

    fun isEmpty() = contacts.isEmpty()

    /**
     * Contacts for what was typed after "@": the whole name starting with it first, then a word of
     * the name starting with it, then the name containing it; starred contacts first within each.
     * Case and Turkish letters are folded ("sukru" finds "Şükrü"). An empty query lists the starred
     * contacts, then the others, alphabetically.
     */
    fun find(query: String, limit: Int = 8): List<Contact> {
        val all = contacts
        if (all.isEmpty()) return emptyList()
        val q = fold(query.trim())
        val scored = ArrayList<Pair<Int, Contact>>()
        for (c in all) {
            val n = fold(c.name)
            val rank = when {
                q.isEmpty() -> 0
                n.startsWith(q) -> 0
                n.split(' ', '-', '.').any { it.startsWith(q) } -> 1
                n.contains(q) -> 2
                else -> continue
            }
            scored += rank to c
        }
        return scored
            .sortedWith(compareBy<Pair<Int, Contact>>({ it.first }, { !it.second.starred }, { fold(it.second.name) }))
            .take(limit)
            .map { it.second }
    }

    companion object {
        /** lowercase without Turkish letters and accents: what a name is matched by */
        fun fold(s: String): String {
            val sb = StringBuilder(s.length)
            for (ch in s) {
                when (ch) {
                    'İ', 'I', 'ı', 'i' -> sb.append('i')
                    'Ş', 'ş' -> sb.append('s')
                    'Ğ', 'ğ' -> sb.append('g')
                    'Ü', 'ü' -> sb.append('u')
                    'Ö', 'ö' -> sb.append('o')
                    'Ç', 'ç' -> sb.append('c')
                    '̇' -> {}   // the dot of a lowercased İ
                    else -> sb.append(ch.lowercaseChar())
                }
            }
            return java.text.Normalizer.normalize(sb, java.text.Normalizer.Form.NFD).replace(MARKS, "")
        }

        private val MARKS = Regex("\\p{Mn}+")

        private fun digits(phone: String) = phone.filter { it.isDigit() }.takeLast(10)
    }
}
