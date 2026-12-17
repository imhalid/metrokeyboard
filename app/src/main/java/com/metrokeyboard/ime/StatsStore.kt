package com.metrokeyboard.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.metrokeyboard.engine.TypingStats
import java.io.File

/**
 * The typing statistics of the app process (the keyboard counts, the statistics page reads the
 * same object), kept in `files/typing_stats.txt`: counts and dates only, never text. A change is
 * written [SAVE_DELAY_MS] later (and when the keyboard hides), on [Engines.worker], through a
 * temporary file so a crash never leaves half a file.
 */
object StatsStore {
    private var stats: TypingStats? = null
    private var app: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private val saveLater = Runnable { app?.let { save(it) } }

    @Synchronized
    fun get(ctx: Context): TypingStats = stats ?: TypingStats().also { s ->
        val f = file(ctx)
        if (f.exists()) runCatching { s.deserialize(f.readText()) }
        app = ctx.applicationContext
        s.onDirty = {
            main.removeCallbacks(saveLater)
            main.postDelayed(saveLater, SAVE_DELAY_MS)
        }
        stats = s
    }

    fun save(ctx: Context) {
        val s = stats ?: return
        if (!s.dirty) return
        main.removeCallbacks(saveLater)
        val text = s.serialize()
        val f = file(ctx)
        Engines.worker.execute {
            runCatching {
                val tmp = File(f.path + ".tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
            }
        }
    }

    /** everything counted and every milestone is forgotten */
    fun reset(ctx: Context) {
        get(ctx).reset()
        save(ctx)
    }

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "typing_stats.txt")

    private const val SAVE_DELAY_MS = 10_000L
}
