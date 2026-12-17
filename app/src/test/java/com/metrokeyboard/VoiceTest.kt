package com.metrokeyboard

import com.metrokeyboard.engine.PackDownloader
import com.metrokeyboard.engine.PackFile
import com.metrokeyboard.engine.PackStore
import com.metrokeyboard.engine.Resume
import com.metrokeyboard.engine.VoicePack
import com.metrokeyboard.engine.VoicePacks
import com.metrokeyboard.engine.VoiceText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class VoiceTextTest {
    @Test fun capitalisesAtTheStartOfASentence() {
        assertEquals("Bazı festivaller", VoiceText.prepare("bazı festivaller", "", capitalise = true))
        assertEquals(" Bugün geldim", VoiceText.prepare("bugün geldim", "Merhaba.", capitalise = true))
        assertEquals("Bugün geldim", VoiceText.prepare("bugün geldim", "Merhaba. ", capitalise = true))
        assertEquals(" Neden", VoiceText.prepare("neden", "Gerçekten mi?", capitalise = true))
        assertEquals("Satır", VoiceText.prepare("satır", "ilk satır\n", capitalise = true))
    }

    @Test fun continuesASentenceInLowercase() {
        assertEquals(" ve sonra", VoiceText.prepare("ve sonra", "eve gittim", capitalise = true))
        assertEquals("ve sonra", VoiceText.prepare("ve sonra", "eve gittim ", capitalise = true))
        assertEquals(" ve sonra", VoiceText.prepare("ve sonra", "Eve gittim,", capitalise = true))
    }

    @Test fun turkishDottedCapitalI() {
        assertEquals("İstanbul", VoiceText.prepare("istanbul", "", capitalise = true))
        assertEquals("Işık", VoiceText.prepare("ışık", "", capitalise = true))
    }

    @Test fun noCapitalsWhenTheFieldDoesNotWantThem() {
        assertEquals("istanbul", VoiceText.prepare("istanbul", "", capitalise = false))
        assertEquals(" istanbul", VoiceText.prepare("istanbul", "Ankara.", capitalise = false))
    }

    @Test fun noSpaceAfterAnOpeningBracketOrQuote() {
        assertEquals("evet", VoiceText.prepare("evet", "dedi ki (", capitalise = false))
        assertEquals("evet", VoiceText.prepare("evet", "\"", capitalise = false))
    }

    @Test fun spacesAreTidiedAndEmptyTextStaysEmpty() {
        assertEquals("Bir iki", VoiceText.prepare("  bir   iki ", "", capitalise = true))
        assertEquals("", VoiceText.prepare("", "Merhaba", capitalise = true))
        assertEquals("", VoiceText.prepare("   ", "", capitalise = true))
    }

    @Test fun sentenceStart() {
        assertTrue(VoiceText.atSentenceStart(""))
        assertTrue(VoiceText.atSentenceStart("Tamam.  "))
        assertTrue(VoiceText.atSentenceStart("Bekle…"))
        assertFalse(VoiceText.atSentenceStart("tamam"))
        assertFalse(VoiceText.atSentenceStart("tamam, "))
    }
}

class VoicePacksTest {
    private val hex64 = Regex("[0-9a-f]{64}")
    private val hex40 = Regex("[0-9a-f]{40}")

    @Test fun manifestIsPinnedAndChecksummed() {
        for (p in VoicePacks.all) {
            assertTrue(p.id, hex40.matches(p.revision))
            assertEquals(p.files.size, p.files.map { it.name }.toSet().size)
            for (f in p.files) {
                assertTrue(f.name, hex64.matches(f.sha256))
                assertTrue(f.size > 0)
                val url = p.url(f)
                assertTrue(url, url.startsWith("https://huggingface.co/${p.repo}/resolve/${p.revision}/"))
                assertTrue(url, url.endsWith(f.repoPath))
            }
            for (name in listOf(VoicePacks.ENCODER, VoicePacks.DECODER, VoicePacks.JOINER, VoicePacks.TOKENS)) p.file(name)
            assertEquals(p.id, p.useLm, p.files.any { it.name == VoicePacks.LM })
        }
        assertEquals(VoicePacks.all.size, VoicePacks.all.map { it.dirName }.toSet().size)
        assertEquals(25_319_657L, VoicePacks.tinyLm.totalBytes)
        assertEquals(90_711_906L, VoicePacks.large.totalBytes)
        assertEquals(VoicePacks.tiny.dirName, "tiny-4004cc1")
    }

    @Test fun theBundledModelIsTheOneInTheManifest() {
        val dir = File("src/main/assets/${VoicePacks.ASSET_DIR}")
        for (f in VoicePacks.tiny.files) {
            val file = File(dir, f.name)
            assertEquals(f.name, f.size, file.length())
            assertEquals(f.name, f.sha256, PackDownloader.sha256(file))
        }
    }

    @Test fun bestInstalledPackWins() {
        assertEquals(VoicePacks.tiny, VoicePacks.select(emptySet()))
        assertEquals(VoicePacks.tinyLm, VoicePacks.select(setOf("tiny-lm")))
        assertEquals(VoicePacks.large, VoicePacks.select(setOf("large")))
        assertEquals(VoicePacks.large, VoicePacks.select(setOf("tiny-lm", "large")))
        // unknown ids (a pack from an older version) are ignored
        assertEquals(VoicePacks.tiny, VoicePacks.select(setOf("formatter")))
    }

    @Test fun tailPaddingCoversAChunk() {
        assertEquals(0.9f, VoicePacks.tiny.tailPaddingSeconds)
        assertEquals(1.5f, VoicePacks.large.tailPaddingSeconds)
    }
}

class PackDownloadTest {
    @Test fun resumeOffset() {
        assertEquals(0L, Resume.offset(0, 100))
        assertEquals(40L, Resume.offset(40, 100))
        assertEquals(0L, Resume.offset(100, 100))
        assertEquals(0L, Resume.offset(150, 100))
    }

    @Test fun responseActions() {
        assertEquals(Resume.Action.APPEND, Resume.action(40, 206, 40))
        assertEquals(Resume.Action.RESTART, Resume.action(40, 206, 0))
        assertEquals(Resume.Action.OVERWRITE, Resume.action(40, 200, null))
        assertEquals(Resume.Action.OVERWRITE, Resume.action(0, 200, null))
        assertEquals(Resume.Action.RESTART, Resume.action(40, 416, null))
        assertEquals(Resume.Action.FAIL, Resume.action(0, 416, null))
        assertEquals(Resume.Action.FAIL, Resume.action(0, 404, null))
        assertEquals(Resume.Action.FAIL, Resume.action(0, 500, null))
    }

    @Test fun contentRange() {
        assertEquals(100L, Resume.rangeStart("bytes 100-199/200"))
        assertEquals(0L, Resume.rangeStart("bytes 0-9/10"))
        assertNull(Resume.rangeStart(null))
        assertNull(Resume.rangeStart("bytes */200"))
    }

    // ---------------------------------------------------------------- the downloader, with a fake server

    private val a = ByteArray(5000) { (it * 7).toByte() }
    private val b = ByteArray(1234) { (it * 13 + 1).toByte() }
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val pack = VoicePack(
        id = "large", title = "t", description = "d", repo = "x/y", revision = "0123456789abcdef0123456789abcdef01234567",
        files = listOf(PackFile("a.onnx", "a.onnx", a.size.toLong(), sha(a)), PackFile("dir/b.txt", "b.txt", b.size.toLong(), sha(b))),
        chunk = 32, useLm = false, numThreads = 1, rank = 9,
    )

    /** serves [a] and [b]; records the requests; [mode] changes how it answers ranges */
    private class Server(val files: Map<String, ByteArray>) : PackDownloader.Http {
        val requests = ArrayList<Pair<String, Long>>()
        var ignoreRanges = false
        var refuseRanges = false
        var corrupt = false
        var cutAfter = -1
        override fun get(url: String, from: Long): PackDownloader.Response {
            requests += url.substringAfterLast("/") to from
            val data = files.entries.first { url.endsWith(it.key) }.value.let { if (corrupt) it.copyOf().also { c -> c[0] = (c[0] + 1).toByte() } else it }
            if (from > 0 && refuseRanges) return PackDownloader.Response(416, null, ByteArrayInputStream(ByteArray(0)))
            val start = if (from > 0 && !ignoreRanges) from.toInt() else 0
            var body = data.copyOfRange(start, data.size)
            if (cutAfter >= 0) body = body.copyOf(minOf(cutAfter, body.size))
            return if (start > 0) PackDownloader.Response(206, start.toLong(), ByteArrayInputStream(body))
            else PackDownloader.Response(200, null, ByteArrayInputStream(body))
        }
    }

    private fun store() = PackStore(Files.createTempDirectory("voice").toFile())
    private fun server() = Server(mapOf("a.onnx" to a, "dir/b.txt" to b))

    private fun assertInstalled(s: PackStore) {
        assertTrue(s.isInstalled(pack))
        assertTrue(File(s.dir(pack), "a.onnx").readBytes().contentEquals(a))
        assertTrue(File(s.dir(pack), "b.txt").readBytes().contentEquals(b))
        assertFalse(s.staging(pack).exists())
    }

    @Test fun downloadsVerifiesAndMovesIntoPlace() {
        val s = store()
        val srv = server()
        var last = 0L
        PackDownloader(s, srv).download(pack) { done, total -> assertTrue(done in last..total); last = done }
        assertEquals(pack.totalBytes, last)
        assertInstalled(s)
        assertEquals(listOf("a.onnx" to 0L, "b.txt" to 0L), srv.requests)
        // installed: nothing to do
        PackDownloader(s, srv).download(pack)
        assertEquals(2, srv.requests.size)
    }

    @Test fun anInterruptedDownloadResumesWithARange() {
        val s = store()
        val srv = server()
        srv.cutAfter = 2000
        try {
            PackDownloader(s, srv).download(pack)
            fail("a cut connection is an error")
        } catch (e: IOException) {
        }
        assertFalse(s.isInstalled(pack))
        assertEquals(2000L, s.partialBytes(pack))
        srv.cutAfter = -1
        PackDownloader(s, srv).download(pack)
        assertInstalled(s)
        assertEquals("a.onnx" to 2000L, srv.requests[1])
    }

    @Test fun aServerIgnoringRangesStartsTheFileOver() {
        val s = store()
        val srv = server()
        srv.cutAfter = 1000
        runCatching { PackDownloader(s, srv).download(pack) }
        srv.cutAfter = -1
        srv.ignoreRanges = true
        PackDownloader(s, srv).download(pack)
        assertInstalled(s)
    }

    @Test fun aRefusedRangeStartsTheFileOver() {
        val s = store()
        val srv = server()
        srv.cutAfter = 1000
        runCatching { PackDownloader(s, srv).download(pack) }
        srv.cutAfter = -1
        srv.refuseRanges = true
        PackDownloader(s, srv).download(pack)
        assertInstalled(s)
        assertEquals(listOf("a.onnx" to 0L, "a.onnx" to 1000L, "a.onnx" to 0L, "b.txt" to 0L), srv.requests)
    }

    @Test fun aDamagedFileIsThrownAway() {
        val s = store()
        val srv = server()
        srv.corrupt = true
        try {
            PackDownloader(s, srv).download(pack)
            fail("checksum")
        } catch (e: IOException) {
            assertTrue(e.message!!, e.message!!.contains("damaged"))
        }
        assertFalse(s.isInstalled(pack))
        assertEquals(0L, s.partialBytes(pack))
        srv.corrupt = false
        PackDownloader(s, srv).download(pack)
        assertInstalled(s)
    }

    @Test fun cancellingKeepsWhatWasDownloaded() {
        val s = store()
        val srv = server()
        var calls = 0
        try {
            // a.onnx arrives in one read; the cancel is seen before b.txt
            PackDownloader(s, srv).download(pack, cancelled = { calls++ > 2 })
            fail("cancelled")
        } catch (e: CancellationException) {
        }
        assertFalse(s.isInstalled(pack))
        assertTrue(s.partialBytes(pack) > 0)
        PackDownloader(s, srv).download(pack)
        assertInstalled(s)
    }

    @Test fun aWrongSizedServerFileFails() {
        val s = store()
        val srv = Server(mapOf("a.onnx" to a + a, "dir/b.txt" to b))
        try {
            PackDownloader(s, srv).download(pack)
            fail("too long")
        } catch (e: IOException) {
        }
        assertFalse(s.isInstalled(pack))
    }

    @Test fun deleteAndCleanup() {
        val s = store()
        PackDownloader(s, server()).download(pack)
        File(s.root, "large-0000000").mkdirs()
        File(s.root, "${PackStore.PARTIAL}/old-1234567").mkdirs()
        s.cleanup()
        assertFalse(File(s.root, "large-0000000").exists())
        assertFalse(File(s.root, "${PackStore.PARTIAL}/old-1234567").exists())
        // the test pack is "large" at another revision: cleanup only keeps the known revisions
        assertFalse(s.isInstalled(pack))
        val real = VoicePacks.large
        s.dir(real).mkdirs()
        s.cleanup()
        assertTrue(s.dir(real).exists())
        s.delete(real)
        assertFalse(s.dir(real).exists())
        assertEquals(emptySet<String>(), s.installed())
    }
}
