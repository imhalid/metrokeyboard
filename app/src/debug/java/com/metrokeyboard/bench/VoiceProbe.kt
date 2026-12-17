package com.metrokeyboard.bench

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.metrokeyboard.engine.VoicePacks
import com.metrokeyboard.ime.VoiceInput
import com.metrokeyboard.ime.VoiceModels
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Debug-only: loads a voice pack through the keyboard's own code and decodes a 16 kHz mono 16-bit
 * WAV file, logging the text and timings under the tag MetroVoiceProbe.
 *
 *     adb push speech.wav /data/local/tmp/
 *     adb shell am broadcast -n com.metrokeyboard/.bench.VoiceProbe --es wav /data/local/tmp/speech.wav [--es pack large]
 *
 * With `--es feed <wav>` the keyboard's next voice typing sessions listen to that recording (in real
 * time, then [FEED_SILENCE_MS] of silence) instead of the microphone; `--es feed ""` undoes it.
 */
class VoiceProbe : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra("feed")?.let { feed ->
            VoiceInput.testInput = if (feed.isEmpty()) null else ({ Feed(readWav(File(feed))) })
            Log.i(TAG, "feed=$feed")
            return
        }
        val wav = intent.getStringExtra("wav") ?: return
        val pack = intent.getStringExtra("pack")?.let { VoicePacks.byId(it) } ?: VoiceModels.best(context)
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                val samples = readWav(File(wav))
                val t0 = System.nanoTime()
                val rec = VoiceModels.recognizer(app, pack)
                val t1 = System.nanoTime()
                val text = VoiceModels.transcribe(rec, pack, samples)
                val t2 = System.nanoTime()
                rec.release()
                Log.i(TAG, "pack=${pack.id} load=${(t1 - t0) / 1_000_000} ms decode=${(t2 - t1) / 1_000_000} ms audio=${samples.size * 1000L / VoiceModels.SAMPLE_RATE} ms")
                Log.i(TAG, "text=$text")
            } catch (t: Throwable) {
                Log.e(TAG, "failed", t)
            } finally {
                pending.finish()
            }
        }.start()
    }

    /** the recording as the microphone would deliver it: 100 ms at a time, in real time */
    private class Feed(private val samples: FloatArray) : VoiceInput.AudioIn {
        private val total = samples.size + FEED_SILENCE_MS * VoiceModels.SAMPLE_RATE / 1000
        private var pos = 0
        override fun read(buf: ShortArray): Int {
            if (pos >= total) return -1
            val n = minOf(buf.size, total - pos)
            for (i in 0 until n) buf[i] = if (pos + i < samples.size) (samples[pos + i] * 32767f).toInt().toShort() else 0
            pos += n
            Thread.sleep(n * 1000L / VoiceModels.SAMPLE_RATE)
            return n
        }
        override fun close() {}
    }

    private fun readWav(f: File): FloatArray {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        // find the "data" chunk
        var pos = 12
        while (pos + 8 <= b.limit()) {
            val id = String(ByteArray(4) { b.get(pos + it) }, Charsets.US_ASCII)
            val len = b.getInt(pos + 4)
            if (id == "data") {
                val n = minOf(len, b.limit() - pos - 8) / 2
                return FloatArray(n) { b.getShort(pos + 8 + it * 2) / 32768f }
            }
            pos += 8 + len
        }
        error("no data chunk")
    }

    companion object {
        private const val TAG = "MetroVoiceProbe"
        const val FEED_SILENCE_MS = 2500
    }
}
