package com.metrokeyboard.engine

import com.metrokeyboard.engine.tinyfix.TurkishAutocorrect.Fix
import com.metrokeyboard.engine.tinyfix.TurkishAutocorrect.FixKind
import com.metrokeyboard.engine.tinyfix.TurkishAutocorrect.FixScope
import com.metrokeyboard.engine.tinyfixen.EnFix
import com.metrokeyboard.engine.tinyfixen.EnglishTinyfix
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * The keyboard's side of English tinyfix (engine/tinyfixen/, a Kotlin port of github.com/cfahlgren1/tinyfix and its
 * model by paperweight, a different author than the Turkish tinyfix-tr behind [Tinyfix]): the sentence pass for
 * English. Misspellings and real words that don't fit the words around them ("form" for "from", "their" for "there")
 * are found over the sentence just typed, on the engine worker, and come back as [Fix]es the keyboard applies and
 * undoes like the Turkish ones.
 *
 * The engine and its caches are not thread-safe: every call goes through one lock. The UI thread never waits on it
 * (ignore-list changes queue up and are applied by the next call).
 */
class TinyfixEn(private val engine: EnglishTinyfix) {
    private val lock = ReentrantLock()

    private val ignoreChanges = ConcurrentLinkedQueue<Pair<String, Boolean>>()

    private fun applyIgnoreChanges() {
        while (true) {
            val (word, add) = ignoreChanges.poll() ?: return
            when {
                word.isEmpty() -> engine.clearIgnored()
                add -> engine.ignore(word)
                else -> engine.unignore(word)
            }
        }
    }

    private fun changeIgnored(word: String, add: Boolean) {
        ignoreChanges += word to add
        // applied now if the engine is free, else by the next call
        if (lock.tryLock()) try { applyIgnoreChanges() } finally { lock.unlock() }
    }

    /** a word or span the user wants left alone (their own word, an undone fix) */
    fun ignore(word: String) { if (word.isNotBlank()) changeIgnored(word, true) }

    fun unignore(word: String) { if (word.isNotBlank()) changeIgnored(word, false) }

    fun clearIgnored() = changeIgnored("", false)

    /** [word] is known to tinyfix-en's word list, British/newer rules or ignore list; false when busy */
    fun isKnown(word: String, waitMs: Long = LONG_WAIT): Boolean = knows(word, waitMs) ?: false

    /** like [isKnown], but null when the engine stayed busy for [waitMs] (short enough for the UI thread) */
    fun knows(word: String, waitMs: Long = SHORT_WAIT): Boolean? {
        val w = word.trim()
        if (w.isEmpty()) return false
        if (!lock.tryLock(waitMs, TimeUnit.MILLISECONDS)) return null
        try {
            applyIgnoreChanges()
            return engine.isKnown(w)
        } finally {
            lock.unlock()
        }
    }

    /**
     * The fixes for the [window] (the sentence just typed).
     * [skip]: words never touched (the other languages' words, words the user kept).
     * [knownWord]: words the keyboard's dictionary knows: not corrected as misspellings.
     */
    fun sentenceFixes(window: String, skip: (String) -> Boolean, knownWord: (String) -> Boolean): List<Fix> {
        if (!lock.tryLock(LONG_WAIT, TimeUnit.MILLISECONDS)) return emptyList()
        try {
            applyIgnoreChanges()
            return engine.check(window, skip = skip, knownWord = knownWord).map(::toFix)
        } finally {
            lock.unlock()
        }
    }

    companion object {
        const val LONG_WAIT = 5_000L
        const val SHORT_WAIT = 8L

        private fun toFix(f: EnFix): Fix {
            val context = f.kind == EnFix.Kind.CONTEXT
            return Fix(
                f.from, f.to, f.original, f.replacement, FixKind.YAZIM, f.confidence,
                if (context) FixScope.BAGLAM else FixScope.KELIME, byContext = context,
            )
        }
    }
}
