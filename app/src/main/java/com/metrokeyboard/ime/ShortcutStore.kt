package com.metrokeyboard.ime

import android.content.Context
import com.metrokeyboard.engine.Shortcuts
import java.io.File

/**
 * The text shortcuts, one object per process shared by the keyboard and the settings pages (so an
 * edit in settings is live in the keyboard at once); kept in app-private storage.
 */
object ShortcutStore {
    private var shortcuts: Shortcuts? = null

    @Synchronized
    fun get(ctx: Context): Shortcuts = shortcuts ?: Shortcuts().also { s ->
        val f = file(ctx)
        if (f.exists()) runCatching { s.deserialize(f.readText()) }
        shortcuts = s
    }

    fun save(ctx: Context) {
        val s = get(ctx)
        if (!s.dirty) return
        val text = s.serialize()
        val f = file(ctx)
        Engines.worker.execute { runCatching { f.writeText(text) } }
    }

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "shortcuts.txt")
}
