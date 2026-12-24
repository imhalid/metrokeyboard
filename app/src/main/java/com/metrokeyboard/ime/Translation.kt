package com.metrokeyboard.ime

import android.os.Handler
import android.os.Looper
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation as MlTranslation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.metrokeyboard.engine.TranslateText
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Turkish <-> English translation on the phone (Google ML Kit). The text is never sent anywhere. English
 * comes with the library; the Turkish model (about 30 MB) is downloaded from Google when the setting
 * is turned on and deleted when it is turned off. Everything here is called on, and answers on, the main thread.
 */
object Translation {
    enum class State { UNKNOWN, MISSING, DOWNLOADING, READY, FAILED }

    var state = State.UNKNOWN
        private set(v) {
            if (field == v) return
            field = v
            listeners.forEach { it() }
        }

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }

    private val main = Handler(Looper.getMainLooper())
    private val turkish by lazy { TranslateRemoteModel.Builder(TranslateText.TURKISH).build() }
    private val translators = HashMap<String, Translator>()
    /** bumped by every download and delete: the end of an older one says nothing any more */
    private var job = 0

    /** looks whether the model is here; [state] follows */
    fun refresh() {
        if (state == State.DOWNLOADING) return
        val seq = job
        RemoteModelManager.getInstance().isModelDownloaded(turkish).addOnCompleteListener {
            if (seq != job || state == State.DOWNLOADING) return@addOnCompleteListener
            if (it.isSuccessful && it.result == true) state = State.READY
            else if (state != State.FAILED) state = State.MISSING
        }
    }

    fun download() {
        if (state == State.DOWNLOADING || state == State.READY) return
        state = State.DOWNLOADING
        val seq = ++job
        // ML Kit keeps waiting for a connection for ever: after a while that is reported as a failure
        val giveUp = Runnable { if (seq == job && state == State.DOWNLOADING) { job++; state = State.FAILED } }
        main.postDelayed(giveUp, DOWNLOAD_TIMEOUT_MS)
        RemoteModelManager.getInstance().download(turkish, DownloadConditions.Builder().build()).addOnCompleteListener {
            main.removeCallbacks(giveUp)
            if (seq == job) state = if (it.isSuccessful) State.READY else State.FAILED
        }
    }

    fun delete() {
        job++
        translators.values.forEach { it.close() }
        translators.clear()
        state = State.MISSING
        RemoteModelManager.getInstance().deleteDownloadedModel(turkish)
    }

    /** translates line by line, so line breaks and the blanks around lines stay; null when it failed */
    fun translate(text: String, from: String, done: (String?) -> Unit) {
        val translator = translators.getOrPut(from) {
            MlTranslation.getClient(
                TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(TranslateText.other(from)).build(),
            )
        }
        val lines = text.split('\n').map { TranslateText.split(it) }
        val tasks = lines.map { (_, body, _) -> if (body.isEmpty()) Tasks.forResult("") else translator.translate(body) }
        Tasks.whenAllComplete(tasks).addOnCompleteListener {
            if (tasks.any { !it.isSuccessful }) return@addOnCompleteListener done(null)
            done(lines.indices.joinToString("\n") { i -> lines[i].first + tasks[i].result + lines[i].third })
        }
    }

    private const val DOWNLOAD_TIMEOUT_MS = 5 * 60_000L
}
