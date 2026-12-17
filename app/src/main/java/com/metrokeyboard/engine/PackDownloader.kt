package com.metrokeyboard.engine

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/**
 * Where the voice packs live (the app's private files, `voice/`): a pack is installed when its
 * directory exists with every file at its expected size. Downloads are staged in `voice/.partial/`
 * and the finished directory is moved into place with one rename, so a pack is never half there.
 */
class PackStore(val root: File) {
    fun dir(p: VoicePack) = File(root, p.dirName)
    fun staging(p: VoicePack) = File(File(root, PARTIAL), p.dirName)

    fun isInstalled(p: VoicePack): Boolean {
        if (p.bundled) return true
        val d = dir(p)
        return p.files.all { File(d, it.name).length() == it.size }
    }

    fun installed(): Set<String> = VoicePacks.downloadable.filter { isInstalled(it) }.map { it.id }.toSet()

    /** bytes of [p] already on disk from an unfinished download */
    fun partialBytes(p: VoicePack): Long {
        val s = staging(p)
        if (!s.isDirectory) return 0
        return p.files.sumOf { f ->
            val done = File(s, f.name)
            if (done.length() == f.size) f.size else File(s, f.name + PART).length().coerceAtMost(f.size)
        }
    }

    fun delete(p: VoicePack) {
        dir(p).deleteRecursively()
        staging(p).deleteRecursively()
    }

    /** removes what no known pack uses (older revisions, unknown files) */
    fun cleanup() {
        val known = VoicePacks.downloadable.map { it.dirName }.toSet()
        root.listFiles()?.forEach { if (it.name != PARTIAL && it.name !in known) it.deleteRecursively() }
        File(root, PARTIAL).listFiles()?.forEach { if (it.name !in known) it.deleteRecursively() }
    }

    companion object {
        const val PARTIAL = ".partial"
        const val PART = ".part"
    }
}

/** How an interrupted file download continues (HTTP Range), as pure decisions. */
object Resume {
    /** the byte offset to ask for: the bytes on disk when they are a proper prefix of the file */
    fun offset(onDisk: Long, expected: Long): Long = if (onDisk in 1 until expected) onDisk else 0L

    enum class Action { APPEND, OVERWRITE, RESTART, FAIL }

    /**
     * What to do with a response to a request from [from]: 206 at the asked offset appends,
     * 200 (the server ignored the range) overwrites from the start, 416 (the partial file does not
     * fit the file on the server) restarts without a range, anything else fails.
     */
    fun action(from: Long, code: Int, rangeStart: Long?): Action = when {
        code == 206 && rangeStart == from -> Action.APPEND
        code == 206 -> Action.RESTART
        code == 200 -> Action.OVERWRITE
        code == 416 && from > 0 -> Action.RESTART
        else -> Action.FAIL
    }

    /** the start of a Content-Range header ("bytes 100-199/200" → 100) */
    fun rangeStart(header: String?): Long? =
        header?.trim()?.removePrefix("bytes")?.trim()?.substringBefore('-')?.toLongOrNull()
}

/**
 * Downloads a pack's files into the staging directory, resuming partial files, checks each file's
 * SHA-256 and moves the finished pack into place. Blocking: run it on a worker thread.
 */
class PackDownloader(private val store: PackStore, private val http: Http = UrlHttp) {
    fun interface Http {
        /** GET [url], from byte [from] (a Range request when > 0) */
        fun get(url: String, from: Long): Response
    }

    class Response(val code: Int, val rangeStart: Long?, val body: InputStream, private val onClose: () -> Unit = {}) : Closeable {
        override fun close() {
            runCatching { body.close() }
            onClose()
        }
    }

    /**
     * @param cancelled polled while downloading; when it returns true a [CancellationException] is
     *   thrown and what was downloaded stays for the next attempt
     * @param progress bytes done (whole pack) and the pack's size; called often, on this thread
     * @throws IOException with a short message for the user
     */
    fun download(p: VoicePack, cancelled: () -> Boolean = { false }, progress: (Long, Long) -> Unit = { _, _ -> }) {
        if (p.bundled || store.isInstalled(p)) return
        val staging = store.staging(p)
        if (!staging.isDirectory && !staging.mkdirs()) throw IOException("can't write to storage")
        val total = p.totalBytes
        val need = total - store.partialBytes(p)
        if (staging.usableSpace in 1 until need + SPARE_BYTES) throw IOException("not enough free storage")
        var done = 0L
        for (f in p.files) {
            val target = File(staging, f.name)
            if (target.length() == f.size) { done += f.size; continue }
            val part = File(staging, f.name + PackStore.PART)
            val base = done
            fetch(p.url(f), f, part, cancelled) { n -> progress(base + n, total) }
            if (cancelled()) throw CancellationException()
            if (!sha256(part).equals(f.sha256, ignoreCase = true)) {
                part.delete()
                throw IOException("${f.name} was damaged in transfer, try again")
            }
            target.delete()
            if (!part.renameTo(target)) throw IOException("can't write to storage")
            done += f.size
            progress(done, total)
        }
        val dir = store.dir(p)
        dir.deleteRecursively()
        if (!staging.renameTo(dir)) throw IOException("can't write to storage")
    }

    private fun fetch(url: String, f: PackFile, part: File, cancelled: () -> Boolean, progress: (Long) -> Unit) {
        if (part.length() == f.size) return
        if (part.length() > f.size) part.delete()
        var from = Resume.offset(part.length(), f.size)
        if (from == 0L) part.delete()
        var attempt = 0
        while (true) {
            val response = try {
                http.get(url, from)
            } catch (e: IOException) {
                throw IOException("can't reach Hugging Face, check the connection", e)
            }
            response.use { r ->
                val append = when (Resume.action(from, r.code, r.rangeStart)) {
                    Resume.Action.APPEND -> true
                    Resume.Action.OVERWRITE -> false
                    Resume.Action.RESTART -> null
                    Resume.Action.FAIL -> throw IOException("download failed (HTTP ${r.code})")
                }
                if (append == null) {
                    part.delete()
                    from = 0
                } else {
                    copy(r.body, part, append, f.size, cancelled, progress)
                    if (part.length() != f.size) throw IOException("the download was interrupted, try again")
                    return
                }
            }
            if (++attempt > 1) throw IOException("download failed")
        }
    }

    private fun copy(input: InputStream, part: File, append: Boolean, size: Long, cancelled: () -> Boolean, progress: (Long) -> Unit) {
        FileOutputStream(part, append).use { out ->
            var written = if (append) part.length() else 0L
            val buf = ByteArray(64 * 1024)
            while (true) {
                if (cancelled()) throw CancellationException()
                val n = input.read(buf)
                if (n < 0) break
                if (written + n > size) throw IOException("the file on the server is not the expected one")
                out.write(buf, 0, n)
                written += n
                progress(written)
            }
        }
    }

    companion object {
        /** keep this much storage free beyond the download */
        const val SPARE_BYTES = 20L * 1024 * 1024

        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

/** plain HttpURLConnection; Hugging Face redirects the files to its CDN (https to https, followed) */
object UrlHttp : PackDownloader.Http {
    override fun get(url: String, from: Long): PackDownloader.Response {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "MetroKeyboard")
        c.setRequestProperty("Accept-Encoding", "identity")
        if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
        val code = c.responseCode
        val body = if (code in 200..299) c.inputStream else (c.errorStream ?: java.io.ByteArrayInputStream(ByteArray(0)))
        return PackDownloader.Response(code, Resume.rangeStart(c.getHeaderField("Content-Range")), body) { c.disconnect() }
    }
}
