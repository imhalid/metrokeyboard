package com.metrokeyboard.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.metrokeyboard.engine.PackDownloader
import com.metrokeyboard.engine.VoicePack
import com.metrokeyboard.ime.VoiceModels
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Voice pack downloads, started from settings only (the keyboard itself never goes online). One
 * at a time, on a plain thread that outlives the settings screen; if the process dies, the bytes
 * on disk are picked up by the next download (HTTP Range). State is read and changed on the main
 * thread.
 */
object VoiceDownloads {
    sealed interface State {
        data object Idle : State
        data class Running(val done: Long, val total: Long) : State
        data class Failed(val message: String) : State
    }

    private val main = Handler(Looper.getMainLooper())
    private val states = HashMap<String, State>()
    private var cancel: AtomicBoolean? = null
    private val listeners = LinkedHashSet<() -> Unit>()

    fun state(p: VoicePack): State = states[p.id] ?: State.Idle

    val busy: Boolean get() = states.values.any { it is State.Running }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.toList().forEach { it() }

    private fun set(p: VoicePack, s: State?) {
        if (s == null) states.remove(p.id) else states[p.id] = s
        changed()
    }

    fun start(ctx: Context, p: VoicePack) {
        if (busy) return
        val store = VoiceModels.store(ctx)
        val flag = AtomicBoolean(false)
        cancel = flag
        set(p, State.Running(store.partialBytes(p), p.totalBytes))
        Thread({
            var lastPost = 0L
            val result: State? = try {
                store.root.mkdirs()
                store.cleanup()
                PackDownloader(store).download(p, cancelled = { flag.get() }) { done, total ->
                    val now = SystemClock.uptimeMillis()
                    if (now - lastPost >= 250 || done == total) {
                        lastPost = now
                        main.post { if (states[p.id] is State.Running) set(p, State.Running(done, total)) }
                    }
                }
                null
            } catch (e: CancellationException) {
                null
            } catch (e: IOException) {
                State.Failed(e.message ?: "download failed")
            } catch (t: Throwable) {
                State.Failed("download failed")
            }
            main.post {
                if (cancel === flag) cancel = null
                set(p, result)
            }
        }, "metro-voice-download").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** stops the running download; what is on disk stays for the next attempt */
    fun cancel() {
        cancel?.set(true)
    }

    fun clearError(p: VoicePack) {
        if (states[p.id] is State.Failed) set(p, null)
    }
}
