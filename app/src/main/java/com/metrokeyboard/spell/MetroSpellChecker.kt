package com.metrokeyboard.spell

import android.content.Context
import android.os.Build
import android.service.textservice.SpellCheckerService
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import com.metrokeyboard.engine.Suggester
import com.metrokeyboard.engine.Tinyfix
import com.metrokeyboard.engine.tinyfix.Turkish
import com.metrokeyboard.engine.tinyfix.TurkishAutocorrect.FixKind
import com.metrokeyboard.ime.Engines
import com.metrokeyboard.ime.Prefs

/**
 * System spell checker backed by the keyboard's dictionaries, so apps underline misspellings
 * with the same knowledge (including words the user taught the keyboard). Turkish also asks
 * tinyfix: every inflected form the morphology knows is a word, and whole sentences get its
 * fixes (apostrophes, de/da, joined and split words) and flagged words with suggestions.
 */
class MetroSpellChecker : SpellCheckerService() {
    override fun createSession(): Session = MetroSession()

    private inner class MetroSession : Session() {
        private var suggester: Suggester? = null
        private var lang = "en"

        override fun onCreate() {
            lang = locale?.take(2)?.lowercase()?.let { if (it == "tr") "tr" else "en" } ?: "en"
            val b = Engines.getBlocking(this@MetroSpellChecker, lang)
            suggester = Suggester(b.dict, null, b.history)
            if (lang == Engines.TINYFIX_LANG && turkishRules()) Engines.tinyfix(this@MetroSpellChecker) {}
        }

        private fun turkishRules() =
            getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE).getBoolean(Prefs.TINYFIX, true)

        private fun sentenceRules() =
            getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE).getBoolean(Prefs.TINYFIX_SENTENCE, true)

        /** tinyfix when the session is Turkish, it is loaded and turned on */
        private fun tinyfix(): Tinyfix? = if (lang == Engines.TINYFIX_LANG && turkishRules()) Engines.tinyfix else null

        override fun onGetSuggestions(textInfo: TextInfo?, suggestionsLimit: Int): SuggestionsInfo {
            val word = textInfo?.text?.trim().orEmpty()
            return wordInfo(word, suggestionsLimit, tinyfix())
        }

        private fun wordInfo(word: String, suggestionsLimit: Int, tf: Tinyfix?, extra: List<String> = emptyList()): SuggestionsInfo {
            val s = suggester
            if (s == null || word.isEmpty() || !word.any { it.isLetter() } || word.any { it.isDigit() }) {
                return SuggestionsInfo(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, emptyArray())
            }
            val clean = word.trim('.', ',', '!', '?', ';', ':', '"', '(', ')')
            val known = synchronized(s.dict) {
                s.dict.contains(clean) || s.history?.isLearned(s.dict.lower(clean)) == true ||
                    // ALL CAPS acronyms are left alone
                    (clean.length > 1 && clean.all { !it.isLetter() || it.isUpperCase() })
            } || tf?.isValid(clean, Tinyfix.LONG_WAIT) == true
            if (known) return SuggestionsInfo(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, emptyArray())
            val limit = suggestionsLimit.coerceAtLeast(1)
            val res = synchronized(s.dict) { s.suggest(clean, limit = suggestionsLimit.coerceIn(1, 8) + 1) }
            val flagged = if (tf != null && extra.isEmpty()) {
                tf.wordResult(clean, 0, sentenceRules(), flags = true, waitMs = Tinyfix.LONG_WAIT)?.suggestions.orEmpty()
            } else extra
            val list = (res.candidates.take(1) + flagged.map { Turkish.matchCase(clean, it) } + res.candidates.drop(1))
                .filter { it != clean }.distinct().take(limit)
            var attrs = SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO
            if (res.autoCorrection != null) attrs = attrs or SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS
            return SuggestionsInfo(attrs, list.toTypedArray())
        }

        /**
         * Turkish sentences go to tinyfix's inspect(): its fixes become recommended suggestions over
         * their whole span (which may be two words: "hiç bir" -> "hiçbir"), its flags carry ranked
         * suggestions, and every other word is looked up like a single word. Other languages: the
         * framework's word-by-word split.
         */
        override fun onGetSentenceSuggestionsMultiple(textInfos: Array<out TextInfo>?, suggestionsLimit: Int): Array<SentenceSuggestionsInfo> {
            val tf = tinyfix()
            if (tf == null || textInfos == null) return super.onGetSentenceSuggestionsMultiple(textInfos, suggestionsLimit)
            val rules = sentenceRules()
            return Array(textInfos.size) { i -> sentenceInfo(textInfos[i], suggestionsLimit, tf, rules) }
        }

        private fun sentenceInfo(ti: TextInfo, limit: Int, tf: Tinyfix, rules: Boolean): SentenceSuggestionsInfo {
            val text = ti.text.orEmpty()
            val infos = ArrayList<SuggestionsInfo>()
            val offsets = ArrayList<Int>()
            val lengths = ArrayList<Int>()
            fun add(info: SuggestionsInfo, from: Int, to: Int) {
                info.setCookieAndSequence(ti.cookie, ti.sequence)
                infos += info; offsets += from; lengths += to - from
            }
            // sentence by sentence, so the lock is never held long
            val covered = ArrayList<IntRange>()
            for ((start, end) in sentences(text)) {
                val r = tf.inspect(text.substring(start, end), rules) ?: continue
                for (fix in r.fixes) {
                    val attrs = SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS or attrFor(fix.kind)
                    add(SuggestionsInfo(attrs, arrayOf(fix.replacement)), start + fix.from, start + fix.to)
                    covered += (start + fix.from) until (start + fix.to)
                }
                for (flag in r.flags) {
                    val info = wordInfo(flag.original, limit, tf, extra = flag.suggestions.ifEmpty { listOf(flag.original) })
                    add(info, start + flag.from, start + flag.to)
                    covered += (start + flag.from) until (start + flag.to)
                }
            }
            for (m in WORD.findAll(text)) {
                val r = m.range
                if (covered.any { it.first <= r.last && r.first <= it.last }) continue
                // parts of addresses, handles and code are not words
                var a = r.first
                while (a > 0 && !text[a - 1].isWhitespace()) a--
                var b = r.last + 1
                while (b < text.length && !text[b].isWhitespace()) b++
                if (Tinyfix.isCodeLike(text.substring(a, b))) continue
                add(wordInfo(m.value, limit, tf), r.first, r.last + 1)
            }
            return SentenceSuggestionsInfo(infos.toTypedArray(), offsets.toIntArray(), lengths.toIntArray())
        }

        /** de/da, apostrophes, joined and split words and casing are grammar to the editor (API 31+) */
        private fun attrFor(kind: FixKind): Int = when {
            kind == FixKind.YAZIM || kind == FixKind.TURKCE_KARAKTER -> SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO
            Build.VERSION.SDK_INT >= 31 -> SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_GRAMMAR_ERROR
            else -> SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO
        }
    }

    companion object {
        private val WORD = Regex("[\\p{L}\\p{M}]+(?:['’][\\p{L}\\p{M}]+)*")
        private const val SENTENCE_END = ".!?…\n"

        /** [start, end) of each sentence of [text] (the end includes its punctuation and the blanks after it) */
        fun sentences(text: String): List<Pair<Int, Int>> {
            val out = ArrayList<Pair<Int, Int>>()
            var start = 0
            var i = 0
            while (i < text.length) {
                if (text[i] in SENTENCE_END) {
                    var j = i + 1
                    while (j < text.length && (text[j] in SENTENCE_END || text[j].isWhitespace())) j++
                    if (j >= text.length || text[i] == '\n' || text[i + 1].isWhitespace()) {
                        out += start to j
                        start = j
                    }
                    i = j
                } else i++
            }
            if (start < text.length) out += start to text.length
            return out
        }
    }
}
