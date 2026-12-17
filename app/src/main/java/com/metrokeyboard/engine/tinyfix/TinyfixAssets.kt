package com.metrokeyboard.engine.tinyfix

import android.content.res.AssetManager
import com.metrokeyboard.engine.tinyfix.context.ContextModel
import com.metrokeyboard.engine.tinyfix.context.ContextWeights
import com.metrokeyboard.engine.tinyfix.context.KotlinContextRunner
import com.metrokeyboard.engine.tinyfix.context.SubwordVocab
import com.metrokeyboard.engine.tinyfix.morphology.TurkishMorphology
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Loads the tinyfix-tr data files (assets/tinyfix/, fetched by tools/fetch_tinyfix_data.sh).
 * `.bin` files are stored uncompressed in the APK (build.gradle.kts noCompress) and memory-mapped, so the 5.6 MB
 * lexicon is never copied onto the Java heap. Load on a worker thread: the morphology stem index takes a while.
 */
object TinyfixAssets {
    const val DIR = "tinyfix"

    /** Memory-maps an uncompressed asset; falls back to reading it when the asset is compressed. */
    fun map(assets: AssetManager, name: String): ByteBuffer {
        val path = "$DIR/$name"
        return try {
            assets.openFd(path).use { fd ->
                FileInputStream(fd.fileDescriptor).channel.use { channel ->
                    channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
                }
            }
        } catch (e: java.io.FileNotFoundException) {
            // openFd throws for compressed assets.
            ByteBuffer.wrap(assets.open(path).use { it.readBytes() })
        }
    }

    fun text(assets: AssetManager, name: String): String =
        assets.open("$DIR/$name").use { String(it.readBytes(), Charsets.UTF_8) }

    fun lexicon(assets: AssetManager): Lexicon = Lexicon.fromBinary(map(assets, "lexicon.bin"))

    fun morphology(assets: AssetManager): TurkishMorphology = TurkishMorphology.fromBinary(map(assets, "morph.bin"))

    /**
     * The sentence-context model: context.tfx (2.9 MB, memory-mapped; the runner unpacks ~8.5 MB of int weights onto
     * the heap) + ctx_vocab.txt. [threads] > 1 splits the rows of each call over a small pool. Call on a worker.
     */
    fun contextModel(assets: AssetManager, threads: Int = 1): ContextModel = ContextModel(
        SubwordVocab.parse(text(assets, "ctx_vocab.txt")),
        KotlinContextRunner(ContextWeights.parse(map(assets, "context.tfx")), threads),
    )

    /** Memory-maps a plain file (JVM tests, or data downloaded to app storage). */
    fun mapFile(file: File): ByteBuffer =
        RandomAccessFile(file, "r").use { raf -> raf.channel.use { it.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()) } }
}
