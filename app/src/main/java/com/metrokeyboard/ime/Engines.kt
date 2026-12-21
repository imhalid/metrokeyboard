package com.metrokeyboard.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.metrokeyboard.engine.Tinyfix
import com.metrokeyboard.engine.TinyfixEn
import com.metrokeyboard.engine.UserHistory
import com.metrokeyboard.engine.WordDictionary
import com.metrokeyboard.engine.ModelPacks
import com.metrokeyboard.engine.tinyfix.TinyfixAssets
import com.metrokeyboard.engine.tinyfixen.EnglishTinyfix
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Languages the keyboard ships, with their WP short labels. */
object Languages {
    data class Lang(val code: String, val name: String, val short: String)
    val all = listOf(
        Lang("en", "english", "ENG"),
        Lang("tr", "türkçe", "TUR"),
    )
    fun of(code: String) = all.firstOrNull { it.code == code } ?: all.first()
}

/**
 * Dictionaries and user histories, loaded once per process and shared by the keyboard and the
 * spell checker. Loading happens off the main thread.
 */
object Engines {
    class Bundle(val dict: WordDictionary, val history: UserHistory)

    private val loaded = HashMap<String, Bundle>()
    private val waiting = HashMap<String, MutableList<(Bundle) -> Unit>>()
    /** one background thread; a task that throws is logged and dropped (it doesn't take the keyboard down) */
    val worker: ExecutorService = object : ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(),
        { r -> Thread(r, "metro-engine").apply { priority = Thread.NORM_PRIORITY - 1 } },
    ) {
        override fun execute(command: Runnable) = super.execute {
            try {
                command.run()
            } catch (e: Exception) {
                Log.e(TAG, "engine task failed", e)
            }
        }
    }
    private val main = Handler(Looper.getMainLooper())

    @Synchronized
    fun peek(lang: String): Bundle? = loaded[lang]

    /** Blocking load, for the spell checker's binder threads. */
    fun getBlocking(ctx: Context, lang: String): Bundle {
        synchronized(this) { loaded[lang]?.let { return it } }
        val b = load(ctx.applicationContext, lang)
        val kept = synchronized(this) { loaded.getOrPut(lang) { b } }
        if (kept === b) syncIgnored(lang, b)
        return kept
    }

    fun get(ctx: Context, lang: String, cb: (Bundle) -> Unit) {
        synchronized(this) {
            loaded[lang]?.let { cb(it); return }
            val q = waiting[lang]
            if (q != null) { q += cb; return }
            waiting[lang] = mutableListOf(cb)
        }
        val app = ctx.applicationContext
        worker.execute {
            val b = synchronized(this) { loaded[lang] } ?: load(app, lang)
            var added = false
            val cbs = synchronized(this) {
                loaded.getOrPut(lang) { added = true; b }
                waiting.remove(lang).orEmpty()
            }
            if (added) syncIgnored(lang, b)
            main.post { cbs.forEach { it(b) } }
            // Turkish spelling (tinyfix) follows the dictionary on the same worker
            if (lang == TINYFIX_LANG) loadTinyfix(app)
            if (lang == ENGLISH_FIX_LANG && englishWanted) loadEnglishFix(app)
        }
    }

    private fun load(ctx: Context, lang: String): Bundle {
        val dict = WordDictionary(lang)
        ctx.assets.open("dict/$lang.txt").use { dict.load(it) }
        val history = UserHistory()
        val f = historyFile(ctx, lang)
        if (f.exists()) runCatching { history.deserialize(f.readText()) }
        for (w in history.learnedWords()) dict.addUserWord(w)
        return Bundle(dict, history)
    }

    private fun historyFile(ctx: Context, lang: String) = File(ctx.filesDir, "history_$lang.txt")

    fun save(ctx: Context) {
        val app = ctx.applicationContext
        val snapshot = synchronized(this) { loaded.toMap() }
        for ((lang, b) in snapshot) {
            if (!b.history.dirty) continue
            val text = b.history.serialize()
            worker.execute { runCatching { historyFile(app, lang).writeText(text) } }
        }
    }

    /**
     * Forgets everything learned, in [lang] only or in every language. A loaded bundle is cleaned in
     * place (its learned words leave the dictionary), so the keyboard holding it goes on with the
     * clean one: nothing it learns afterwards ends up in a history that is no longer saved.
     */
    fun clearHistory(ctx: Context, lang: String? = null) {
        val langs = lang?.let { listOf(it) } ?: Languages.all.map { it.code }
        val live = synchronized(this) { langs.mapNotNull { loaded[it] } }
        for (b in live) {
            val learned = b.history.learnedWords()
            b.history.clear()
            for (w in learned) b.dict.removeUserWord(w)
        }
        val app = ctx.applicationContext
        // after any save still queued on the worker
        worker.execute {
            for (l in langs) historyFile(app, l).delete()
            if (TINYFIX_LANG in langs) tinyfix?.clearIgnored()
            if (ENGLISH_FIX_LANG in langs) englishFix?.clearIgnored()
        }
    }

    /** a word the user doesn't want: out of the history (counts, word pairs, T9 choices) and the suggestions */
    fun forgetWord(b: Bundle, word: String) {
        b.history.forget(word)
        b.dict.removeUserWord(word)
        // tinyfix may correct it again
        if (b.dict.language == TINYFIX_LANG) tinyfix?.let { tf -> worker.execute { tf.unignore(word) } }
        if (b.dict.language == ENGLISH_FIX_LANG) englishFix?.let { en -> worker.execute { en.unignore(word) } }
    }

    /** a word the user adds to their dictionary by hand (or imports); [word] is already lowercase */
    fun addWord(b: Bundle, word: String): Boolean {
        val added = b.history.learn(word)
        b.dict.addUserWord(word)
        if (b.dict.language == TINYFIX_LANG) tinyfix?.let { tf -> worker.execute { tf.ignore(word) } }
        if (b.dict.language == ENGLISH_FIX_LANG) englishFix?.let { en -> worker.execute { en.ignore(word) } }
        return added
    }

    // ------------------------------------------------------------------ Turkish spelling (tinyfix)

    const val TINYFIX_LANG = "tr"

    /** tinyfix-tr, loaded on [worker] after the Turkish dictionary; null until then (the keyboard's own correction meanwhile) */
    @Volatile var tinyfix: Tinyfix? = null
        private set
    private var tinyfixQueued = false
    private val tinyfixWaiting = ArrayList<(Tinyfix) -> Unit>()

    /** [cb] (on the main thread) gets tinyfix once it is loaded; starts loading it if needed */
    fun tinyfix(ctx: Context, cb: (Tinyfix) -> Unit) {
        // checked and queued under the lock the load publishes under, so the callback can't be missed;
        // not downloaded: the dictionary corrects alone (asked again once the model is downloaded)
        val tf = synchronized(this) {
            tinyfix ?: run {
                if (!ModelPacks.installed(ctx, ModelPacks.TURKISH)) return
                tinyfixWaiting += cb
                null
            }
        }
        if (tf != null) { cb(tf); return }
        loadTinyfix(ctx.applicationContext)
    }

    /** queues the load on [worker] (once); tinyfix is ~6 MB of memory-mapped data plus ~20 MB on the heap */
    private fun loadTinyfix(app: Context) {
        if (!ModelPacks.installed(app, ModelPacks.TURKISH)) return
        synchronized(this) {
            if (tinyfix != null || tinyfixQueued) return
            tinyfixQueued = true
        }
        worker.execute {
            val t0 = SystemClock.elapsedRealtime()
            val tf = runCatching {
                val p = ModelPacks.TURKISH
                Tinyfix.load(
                    TinyfixAssets.mapFile(ModelPacks.file(app, p, "lexicon.bin")),
                    TinyfixAssets.mapFile(ModelPacks.file(app, p, "morph.bin")),
                    ModelPacks.file(app, p, "known.tsv").readText(),
                )
            }.onFailure { Log.e(TAG, "tinyfix failed to load", it) }.getOrNull()
            Log.i(TAG, "tinyfix loaded in ${SystemClock.elapsedRealtime() - t0} ms")
            val cbs = synchronized(this) {
                tinyfix = tf
                if (tf == null) tinyfixQueued = false
                ArrayList(tinyfixWaiting).also { tinyfixWaiting.clear() }
            }
            if (tf == null) return@execute
            peek(TINYFIX_LANG)?.let { syncIgnored(TINYFIX_LANG, it) }
            main.post { cbs.forEach { it(tf) } }
        }
    }

    /**
     * The sentence-context model (~3 MB file, ~10 MB on the heap), loaded on [worker] while the
     * setting is on and released when it is turned off.
     */
    fun useContextModel(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        worker.execute {
            val tf = tinyfix ?: return@execute
            if (!on) {
                tf.contextModel = null
                return@execute
            }
            if (tf.contextModel != null) return@execute
            val t0 = SystemClock.elapsedRealtime()
            tf.contextModel = runCatching { TinyfixAssets.contextModel(app.assets) }
                .onFailure { Log.e(TAG, "tinyfix context model failed to load", it) }.getOrNull()
            Log.i(TAG, "tinyfix context model loaded in ${SystemClock.elapsedRealtime() - t0} ms")
        }
    }

    /** the user's own words and undone corrections are never corrected by tinyfix */
    private fun syncIgnored(lang: String, b: Bundle) {
        if (lang == ENGLISH_FIX_LANG) {
            val en = englishFix ?: return
            for (w in b.history.learnedWords()) en.ignore(w)
            for (w in b.history.protectedWords()) en.ignore(w)
            return
        }
        if (lang != TINYFIX_LANG) return
        val tf = tinyfix ?: return
        for (w in b.history.learnedWords()) tf.ignore(w)
        for (w in b.history.protectedWords()) tf.ignore(w)
    }

    // ------------------------------------------------------------------ English spelling and wrong words (tinyfix-en)

    const val ENGLISH_FIX_LANG = "en"

    /** English tinyfix (a port of cfahlgren1/tinyfix with paperweight's model), loaded on [worker]; null until then */
    @Volatile var englishFix: TinyfixEn? = null
        private set
    /** the setting is on: the English dictionary's load goes on to load it, and the keyboard asks for it */
    @Volatile private var englishWanted = false
    private var englishQueued = false
    private val englishWaiting = ArrayList<(TinyfixEn) -> Unit>()

    /** [cb] (on the main thread) gets English tinyfix once it is loaded; starts loading it if needed */
    fun englishFix(ctx: Context, cb: (TinyfixEn) -> Unit) {
        englishWanted = true
        val en = synchronized(this) {
            englishFix ?: run {
                if (!ModelPacks.installed(ctx, ModelPacks.ENGLISH)) return
                englishWaiting += cb
                null
            }
        }
        if (en != null) { cb(en); return }
        loadEnglishFix(ctx.applicationContext)
    }

    /** queues the load on [worker] (once): ~3.5 MB of files, ~20 MB on the heap */
    private fun loadEnglishFix(app: Context) {
        if (!ModelPacks.installed(app, ModelPacks.ENGLISH)) return
        synchronized(this) {
            if (englishFix != null || englishQueued) return
            englishQueued = true
        }
        worker.execute {
            val t0 = SystemClock.elapsedRealtime()
            val en = runCatching {
                fun file(name: String) = ModelPacks.file(app, ModelPacks.ENGLISH, name)
                fun text(name: String) = file(name).readText()
                val model = file("wrong-word.onnx").readBytes()
                TinyfixEn(
                    EnglishTinyfix.load(text("words.txt"), model, text("wrong-word-vocab.txt"), text("wrong-word-confusions.txt")),
                )
            }.onFailure { Log.e(TAG, "English tinyfix failed to load", it) }.getOrNull()
            Log.i(TAG, "English tinyfix loaded in ${SystemClock.elapsedRealtime() - t0} ms")
            val cbs = synchronized(this) {
                englishFix = en
                if (en == null) englishQueued = false
                ArrayList(englishWaiting).also { englishWaiting.clear() }
            }
            if (en == null) return@execute
            peek(ENGLISH_FIX_LANG)?.let { syncIgnored(ENGLISH_FIX_LANG, it) }
            main.post { cbs.forEach { it(en) } }
        }
    }

    /**
     * Lets go of a pack's engine before its files are deleted: the keyboard and the spell checker stop using it
     * (they ask again, and find it missing, the next time they look).
     */
    fun forget(p: ModelPacks.Pack) {
        synchronized(this) {
            when (p) {
                ModelPacks.TURKISH -> { tinyfix = null; tinyfixQueued = false; tinyfixWaiting.clear() }
                ModelPacks.ENGLISH -> { englishFix = null; englishQueued = false; englishWaiting.clear() }
            }
        }
    }

    private const val TAG = "MetroEngines"

    /**
     * The learned words of [lang] without loading its dictionary: from memory when loaded, else from
     * the saved file. Call it on [worker], after any queued save.
     */
    fun learnedWords(ctx: Context, lang: String): List<String> {
        peek(lang)?.let { return it.history.learnedWords().toList() }
        val f = historyFile(ctx.applicationContext, lang)
        if (!f.exists()) return emptyList()
        val h = UserHistory()
        runCatching { h.deserialize(f.readText()) }
        return h.learnedWords().toList()
    }
}
