package com.metrokeyboard.ime

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineLMConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.metrokeyboard.engine.PackStore
import com.metrokeyboard.engine.VoicePack
import com.metrokeyboard.engine.VoicePacks
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.log10
import kotlin.math.sqrt

/** The voice packs on this phone and sherpa-onnx recognisers for them. Never touches the network. */
object VoiceModels {
    const val SAMPLE_RATE = 16000

    fun store(ctx: Context) = PackStore(File(ctx.applicationContext.filesDir, "voice"))

    /** the pack voice typing uses: the best one installed, else the built-in one */
    fun best(ctx: Context): VoicePack = VoicePacks.select(store(ctx).installed())

    private var native: Boolean? = null

    /**
     * The APK has sherpa-onnx for this device's primary ABI. An x86 device would otherwise run the
     * arm64 libraries through its ARM translation, where ONNX Runtime crashes while loading (taking
     * the keyboard with it), so voice typing is offered only where the code runs natively.
     */
    fun nativeSupported(ctx: Context): Boolean {
        native?.let { return it }
        val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: return false
        val info = ctx.applicationInfo
        val apks = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
        val found = apks.any { apk ->
            runCatching { java.util.zip.ZipFile(apk).use { it.getEntry("lib/$abi/libsherpa-onnx-jni.so") != null } }.getOrDefault(false)
        }
        native = found
        return found
    }

    fun hasPermission(ctx: Context) =
        ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** loads [p] (blocking, a few hundred ms for the tiny model, seconds for the large one) */
    fun recognizer(ctx: Context, p: VoicePack): OnlineRecognizer {
        val dir = store(ctx).dir(p)
        fun path(name: String) = if (p.bundled) "${VoicePacks.ASSET_DIR}/$name" else File(dir, name).absolutePath
        val config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = path(VoicePacks.ENCODER),
                    decoder = path(VoicePacks.DECODER),
                    joiner = path(VoicePacks.JOINER),
                ),
                tokens = path(VoicePacks.TOKENS),
                numThreads = p.numThreads,
            ),
            lmConfig = if (p.useLm) OnlineLMConfig(model = path(VoicePacks.LM), scale = VoicePacks.LM_SCALE) else OnlineLMConfig(),
            // rule 1: a long silence before any speech; rule 2: the pause that ends an utterance
            // (sedalib's 1.2 s without a VAD); rule 3: utterances are cut at 20 s
            endpointConfig = EndpointConfig(
                rule1 = EndpointRule(false, 2.4f, 0f),
                rule2 = EndpointRule(true, 1.2f, 0f),
                rule3 = EndpointRule(false, 0f, 20f),
            ),
            enableEndpoint = true,
            decodingMethod = if (p.useLm) "modified_beam_search" else "greedy_search",
            maxActivePaths = VoicePacks.BEAM,
        )
        // bundled files are read through the asset manager, downloaded ones from the files dir
        return if (p.bundled) OnlineRecognizer(ctx.applicationContext.assets, config) else OnlineRecognizer(null, config)
    }

    /** feeds silence after the last words and decodes the rest: the final text of [stream] */
    fun finish(rec: OnlineRecognizer, stream: OnlineStream, p: VoicePack): String {
        stream.acceptWaveform(FloatArray((p.tailPaddingSeconds * SAMPLE_RATE).toInt()), SAMPLE_RATE)
        stream.inputFinished()
        while (rec.isReady(stream)) rec.decode(stream)
        return rec.getResult(stream).text.trim()
    }

    /** a whole recording at once (tests and the debug probe) */
    fun transcribe(rec: OnlineRecognizer, p: VoicePack, samples: FloatArray): String {
        val stream = rec.createStream()
        try {
            var i = 0
            while (i < samples.size) {
                val n = minOf(CHUNK_SAMPLES, samples.size - i)
                stream.acceptWaveform(samples.copyOfRange(i, i + n), SAMPLE_RATE)
                while (rec.isReady(stream)) rec.decode(stream)
                i += n
            }
            return finish(rec, stream, p)
        } finally {
            stream.release()
        }
    }

    /** 100 ms of audio */
    const val CHUNK_SAMPLES = SAMPLE_RATE / 10
}

/**
 * One voice typing session at a time: the microphone is read on a worker thread in 100 ms pieces
 * and fed to the recogniser, which is created there on first use and kept until [release] (the
 * keyboard calls it when it hides) or a minute without use. Partial text, final text at each pause
 * and the input level come back on the main thread. Nothing is recorded or kept: audio goes
 * straight from the microphone into the recogniser.
 */
class VoiceInput(context: Context, private val listener: Listener) {
    interface Listener {
        fun onVoiceState(state: State)
        /** the words of the utterance so far (spoken form) */
        fun onVoicePartial(text: String)
        /** the utterance ended (a pause, or listening stopped); [text] may be empty */
        fun onVoiceFinal(text: String)
        /** 0..1 */
        fun onVoiceLevel(level: Float)
        fun onVoiceError(message: String)
    }

    enum class State { LOADING, LISTENING, FINISHING, IDLE }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "metro-voice") }
    @Volatile private var session = 0
    @Volatile private var stopRequested = false
    // worker thread only
    private var recognizer: OnlineRecognizer? = null
    private var loaded: VoicePack? = null

    /** a session is running (main thread) */
    var active = false
        private set

    private val idleRelease = Runnable { if (!active) release() }

    fun start() {
        if (active) return
        active = true
        stopRequested = false
        main.removeCallbacks(idleRelease)
        val id = ++session
        worker.execute { run(id) }
    }

    /** stop listening; what was said so far is still delivered as final text */
    fun stop() {
        stopRequested = true
    }

    /** stop listening and drop the session: no more callbacks from it */
    fun cancel() {
        if (!active) return
        stopRequested = true
        // the running session sees it is no longer current and ends without delivering anything
        session++
        active = false
    }

    /** frees the recogniser (after any running session) */
    fun release() {
        if (worker.isShutdown) return
        worker.execute {
            recognizer?.release()
            recognizer = null
            loaded = null
        }
    }

    fun shutdown() {
        cancel()
        main.removeCallbacks(idleRelease)
        release()
        worker.shutdown()
    }

    private fun post(id: Int, block: () -> Unit) {
        main.post { if (id == session) block() }
    }

    private fun end(id: Int) = post(id) {
        active = false
        listener.onVoiceState(State.IDLE)
        main.removeCallbacks(idleRelease)
        main.postDelayed(idleRelease, IDLE_RELEASE_MS)
    }

    private fun fail(id: Int, message: String) {
        post(id) { listener.onVoiceError(message) }
        end(id)
    }

    private fun run(id: Int) {
        if (!VoiceModels.nativeSupported(app)) return fail(id, "voice typing needs a phone with a 64-bit ARM processor")
        val pack = VoiceModels.best(app)
        val rec = try {
            obtain(id, pack)
        } catch (t: Throwable) {
            // UnsatisfiedLinkError (no arm64 libraries) or a broken model file
            android.util.Log.w(TAG, "voice model failed to load", t)
            fail(id, "the voice model couldn't be loaded")
            return
        }
        if (stopRequested || id != session) return end(id)
        listen(id, rec, pack)
    }

    private fun obtain(id: Int, pack: VoicePack): OnlineRecognizer {
        recognizer?.let { if (loaded == pack) return it }
        recognizer?.release()
        recognizer = null
        post(id) { listener.onVoiceState(State.LOADING) }
        val r = VoiceModels.recognizer(app, pack)
        recognizer = r
        loaded = pack
        return r
    }

    @SuppressLint("MissingPermission")  // checked by the callers; a SecurityException is handled
    private fun listen(id: Int, rec: OnlineRecognizer, pack: VoicePack) {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) {
            return fail(id, "can't listen during a call")
        }
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener { change ->
                // a call or another recorder takes over
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stopRequested = true
            }
            .build()
        am.requestAudioFocus(focus)
        var record: AudioRecord? = null
        var stream: OnlineStream? = null
        val test = testInput?.invoke()
        try {
            if (test == null) record = openMic(id) ?: return
            val mic = record
            post(id) { listener.onVoiceState(State.LISTENING) }

            val s = rec.createStream()
            stream = s
            val pcm = ShortArray(VoiceModels.CHUNK_SAMPLES)
            val samples = FloatArray(VoiceModels.CHUNK_SAMPLES)
            var text = ""
            var heard = 0L
            var lastChange = 0L
            while (!stopRequested && id == session) {
                val n = mic?.read(pcm, 0, pcm.size) ?: test!!.read(pcm)
                if (n < 0) {
                    if (test != null) break  // the end of the recording
                    return fail(id, "the microphone stopped working")
                }
                if (n == 0) continue
                var sum = 0.0
                for (i in 0 until n) {
                    val v = pcm[i] / 32768f
                    samples[i] = v
                    sum += v * v
                }
                val level = levelOf(sqrt(sum / n))
                post(id) { listener.onVoiceLevel(level) }
                s.acceptWaveform(if (n == samples.size) samples else samples.copyOf(n), VoiceModels.SAMPLE_RATE)
                while (rec.isReady(s)) rec.decode(s)
                heard += n
                val now = rec.getResult(s).text.trim()
                if (now != text) {
                    text = now
                    lastChange = heard
                    post(id) { listener.onVoicePartial(now) }
                }
                if (rec.isEndpoint(s)) {
                    // the speaker paused: this utterance is done
                    if (text.isNotEmpty()) post(id) { listener.onVoiceFinal(now) }
                    rec.reset(s)
                    text = ""
                }
                // nothing new for a while: stop listening by itself
                if (heard - lastChange > AUTO_STOP_SECONDS * VoiceModels.SAMPLE_RATE) stopRequested = true
            }
            mic?.stop()
            if (id != session) return
            post(id) { listener.onVoiceState(State.FINISHING) }
            val last = VoiceModels.finish(rec, s, pack)
            post(id) { listener.onVoiceFinal(last) }
            end(id)
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "voice typing failed", t)
            fail(id, "voice typing stopped because of an error")
        } finally {
            runCatching { record?.release() }
            runCatching { test?.close() }
            stream?.release()
            am.abandonAudioFocusRequest(focus)
        }
    }

    /** the microphone, recording; null after reporting why it can't be used */
    @SuppressLint("MissingPermission")
    private fun openMic(id: Int): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(VoiceModels.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, VoiceModels.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, BUFFER_BYTES),
            )
        } catch (e: SecurityException) {
            fail(id, "voice typing needs the microphone permission")
            return null
        } catch (e: IllegalArgumentException) {
            fail(id, "the microphone isn't available")
            return null
        }
        val started = r.state == AudioRecord.STATE_INITIALIZED &&
            runCatching { r.startRecording() }.isSuccess &&
            r.recordingState == AudioRecord.RECORDSTATE_RECORDING
        if (!started) {
            r.release()
            fail(id, "the microphone is busy")
            return null
        }
        return r
    }

    /** audio from somewhere else than the microphone: debug builds feed a recording through it */
    interface AudioIn : java.io.Closeable {
        /** blocks like AudioRecord.read; -1 at the end */
        fun read(buf: ShortArray): Int
    }

    companion object {
        /** set by debug code only: listen to this instead of the microphone */
        @Volatile var testInput: (() -> AudioIn)? = null
        private const val TAG = "MetroVoice"
        /** two seconds of audio, so a slow decode step doesn't lose any */
        private const val BUFFER_BYTES = VoiceModels.SAMPLE_RATE * 2 * 2
        const val AUTO_STOP_SECONDS = 8
        const val IDLE_RELEASE_MS = 60_000L

        /** RMS amplitude to a 0..1 meter: -60 dBFS (silence) .. -15 dBFS (loud speech) */
        fun levelOf(rms: Double): Float {
            if (rms <= 0.0) return 0f
            val db = 20 * log10(rms)
            return ((db + 60) / 45).toFloat().coerceIn(0f, 1f)
        }
    }
}
