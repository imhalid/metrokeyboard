package com.metrokeyboard.engine

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The spelling models the keyboard downloads instead of carrying in the APK: tinyfix-tr's Turkish data and
 * tinyfix's English model. Each comes from Hugging Face at a fixed revision, every file is checked against its
 * known size and SHA-256 before it's used, and it lives in the app's own storage until it is deleted.
 *
 * Downloading is the only thing in the app that goes online, and only when asked to from the settings.
 */
object ModelPacks {

    class FileSpec(val name: String, val size: Long, val sha256: String)

    class Pack(
        val id: String,
        /** the language it corrects, as the keyboard names them */
        val lang: String,
        val name: String,
        val about: String,
        val by: String,
        val license: String,
        /** files are fetched from "$base/$name" */
        val base: String,
        val files: List<FileSpec>,
    ) {
        val size: Long get() = files.sumOf { it.size }
    }

    val TURKISH = Pack(
        id = "tinyfix-tr",
        lang = "tr",
        name = "tinyfix-tr",
        about = "Turkish spelling, suffixes, apostrophes and joined words",
        by = "imhalid · data CC BY-SA 4.0, morphology from Zemberek (Apache 2.0)",
        license = "CC BY-SA 4.0",
        base = "https://huggingface.co/imhalid/tinyfix-tr/resolve/d1e88233bc0c64e697a996833a21de144d4f1c18",
        files = listOf(
            FileSpec("lexicon.bin", 5_587_966, "cfeb4b8c7e195e63875ea8ab8bbfc5afd28c3c9b31072990dd811097630ce670"),
            FileSpec("morph.bin", 337_652, "72040edbf47168150c2922f022e8b8d90a87e4860e438a24ab0dfe2eacbcccfb"),
            FileSpec("known.tsv", 353_276, "87881d027a20413aff3b25674ac16bed642e17326610611d8d7ad311da4c4dc6"),
        ),
    )

    val ENGLISH = Pack(
        id = "tinyfix-en",
        lang = "en",
        name = "tinyfix",
        about = "English spelling and wrong-word fixes (their/there, loose/lose…)",
        by = "Caleb Fahlgren (engine) and paperweight (model) · MIT",
        license = "MIT",
        base = "https://huggingface.co/paperweight/tinyfix/resolve/8efdf5cd91b32584f4077aa0e8ecaf48f7651bef",
        files = listOf(
            FileSpec("words.txt", 1_282_042, "f84bfae717ff3a4a3b90c824ed06ea08e4b2ed2746f7bba63d4e52f2c8bf85c3"),
            FileSpec("wrong-word.onnx", 2_092_692, "35d76c0f2cc1fbb5450188a749f4c10b0d569d8806bb939bd66fa926561b47e9"),
            FileSpec("wrong-word-vocab.txt", 171_815, "14ddd048052cf547d570c5c75b18843527916f892d2650fd0c3009b783b976a1"),
            FileSpec("wrong-word-confusions.txt", 2_908, "9924ff7ed577595ae1b632adbbf3324779a6857d3eb102715e63abf5981d06d3"),
        ),
    )

    val all = listOf(TURKISH, ENGLISH)

    fun forLang(lang: String): Pack? = all.firstOrNull { it.lang == lang }

    fun dir(ctx: Context, p: Pack) = File(ctx.applicationContext.filesDir, "models/${p.id}")

    fun file(ctx: Context, p: Pack, name: String) = File(dir(ctx, p), name)

    /** every file is there, complete and checked (the marker is written last) */
    fun installed(ctx: Context, p: Pack): Boolean {
        val d = dir(ctx, p)
        if (!File(d, DONE).exists()) return false
        return p.files.all { File(d, it.name).length() == it.size }
    }

    // ------------------------------------------------------------------ state

    sealed class State {
        object Missing : State()
        object Installed : State()
        class Downloading(val done: Long, val total: Long) : State()
        class Failed(val why: String) : State()
    }

    private class Job(val pack: Pack) {
        @Volatile var done = 0L
        @Volatile var cancelled = false
    }

    private val jobs = HashMap<String, Job>()
    private val failures = HashMap<String, String>()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(Pack) -> Unit>()

    /** [l] hears (on the main thread) of every change to a pack: progress, installed, deleted, failed */
    fun listen(l: (Pack) -> Unit) { listeners += l }
    fun unlisten(l: (Pack) -> Unit) { listeners -= l }

    private fun changed(p: Pack) = main.post { listeners.forEach { it(p) } }

    fun state(ctx: Context, p: Pack): State = synchronized(this) {
        jobs[p.id]?.let { return State.Downloading(it.done, p.size) }
        failures[p.id]?.let { return State.Failed(it) }
        if (installed(ctx, p)) State.Installed else State.Missing
    }

    /** starts downloading [p] on its own thread (once); progress and the end come through [listen] */
    fun download(ctx: Context, p: Pack) {
        val app = ctx.applicationContext
        val job = synchronized(this) {
            if (jobs.containsKey(p.id) || installed(app, p)) return
            failures.remove(p.id)
            Job(p).also { jobs[p.id] = it }
        }
        changed(p)
        Thread({
            val result = runCatching { fetch(app, job) }
            synchronized(this) {
                jobs.remove(p.id)
                val e = result.exceptionOrNull()
                if (e != null && !job.cancelled) failures[p.id] = reason(e)
            }
            if (job.cancelled || result.isFailure) clearPartial(app, p)
            changed(p)
        }, "model-${p.id}").apply { isDaemon = true }.start()
    }

    fun cancel(p: Pack) {
        synchronized(this) { jobs[p.id]?.cancelled = true }
    }

    /** removes [p]'s files; the keyboard lets go of it first (see Engines.forget) */
    fun delete(ctx: Context, p: Pack) {
        synchronized(this) {
            jobs[p.id]?.cancelled = true
            failures.remove(p.id)
        }
        dir(ctx, p).deleteRecursively()
        changed(p)
    }

    private fun fetch(app: Context, job: Job) {
        val p = job.pack
        val d = dir(app, p)
        d.mkdirs()
        File(d, DONE).delete()
        val buf = ByteArray(64 * 1024)
        var before = 0L
        for (f in p.files) {
            val target = File(d, f.name)
            if (target.length() == f.size && sha256(target) == f.sha256) {
                before += f.size
                job.done = before
                changed(p)
                continue
            }
            val part = File(d, f.name + ".part")
            val digest = MessageDigest.getInstance("SHA-256")
            val conn = (URL("${p.base}/${f.name}").openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "TileTypeKeyboard")
            }
            try {
                if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
                var got = 0L
                var lastTell = 0L
                conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        while (true) {
                            if (job.cancelled) throw InterruptedException()
                            val n = input.read(buf)
                            if (n < 0) break
                            got += n
                            if (got > f.size) throw IOException("${f.name} is bigger than expected")
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            job.done = before + got
                            if (got - lastTell >= 128 * 1024) { lastTell = got; changed(p) }
                        }
                    }
                }
                if (got != f.size) throw IOException("${f.name} came incomplete")
                val sum = digest.digest().joinToString("") { "%02x".format(it) }
                if (sum != f.sha256) throw IOException("${f.name} failed its check")
                if (!part.renameTo(target)) throw IOException("couldn't save ${f.name}")
            } finally {
                conn.disconnect()
            }
            before += f.size
        }
        File(d, DONE).writeText(p.base)
    }

    private fun clearPartial(app: Context, p: Pack) {
        dir(app, p).listFiles()?.forEach { if (it.name.endsWith(".part")) it.delete() }
    }

    private fun reason(e: Throwable): String = when (e) {
        is java.net.UnknownHostException, is java.net.ConnectException -> "no connection"
        is java.net.SocketTimeoutException -> "the connection timed out"
        is InterruptedException -> "cancelled"
        else -> e.message ?: "download failed"
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private const val DONE = ".complete"

    /** "6.3 MB" */
    fun megabytes(bytes: Long): String = "%.1f MB".format(java.util.Locale.US, bytes / 1_048_576.0)
}
