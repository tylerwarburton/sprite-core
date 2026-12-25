package dev.opencoms.phone

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest
import java.util.Locale

/**
 * Kokoro, an open voice (Apache-2.0) that runs on the phone itself: no account, no key, and it works
 * offline. It only speaks. Getting it is a download of about 330 MB that the person starts.
 */
class Kokoro(
    private val dir: File,
    private val scope: CoroutineScope,
    private val soundList: () -> ByteArray,
    private val http: OkHttpClient,
    private val from: String = SOURCE,
    private val voiceNames: List<String> = VOICES,
    private val setups: List<Setup> = setups(fastCores()),
    private val onReady: (Boolean) -> Unit = {},
    private val log: (String) -> Unit = {},
) {
    /** It needs a 64-bit phone, which nearly every phone is. "amd64" is the computer that runs the tests. */
    val fits: Boolean = System.getProperty("os.arch").orEmpty().let { it == "aarch64" || it == "amd64" }

    sealed interface State {
        data object Missing : State
        data class Downloading(val part: Float) : State
        data object Ready : State
        data class Failed(val why: String) : State
    }

    private val _state = MutableStateFlow(if (complete()) State.Ready else State.Missing)
    val state: StateFlow<State> = _state.asStateFlow()

    /** What the last reply took. [ratio] = time to make it / time to play it, so over 1 means pauses. */
    data class Pace(val firstMs: Long, val ratio: Float)

    private val _pace = MutableStateFlow<Pace?>(null)
    val pace: StateFlow<Pace?> = _pace.asStateFlow()

    /** One way to run the model. Which one is fastest differs a lot between phones, so each phone tries them. */
    data class Setup(val model: String, val threads: Int, val shortWaits: Boolean = false) {
        val name get() = "${if (model == SMALL) "small" else "full"} $threads${if (shortWaits) "w" else ""}"
    }

    data class Tuning(val step: Int, val of: Int, val results: List<Pair<Setup, Float>> = emptyList()) {
        val running get() = step <= of
        val best get() = results.minByOrNull { it.second }
    }

    private val _tuning = MutableStateFlow(savedTuning())
    /** The try-out of every [Setup]; null = not done on this phone yet. */
    val tuning: StateFlow<Tuning?> = _tuning.asStateFlow()

    private var download: Job? = null
    private var tuner: Job? = null

    private fun complete() = (File(dir, MODEL).isFile || File(dir, SMALL).isFile) && voiceNames.all { File(dir, "$it.bin").length() == VOICE_BYTES }

    // ------------------------------------------------ getting it

    @Synchronized
    fun get() {
        if (_state.value is State.Downloading || _state.value == State.Ready) return
        _state.value = State.Downloading(0f)
        download = scope.launch(Dispatchers.IO) {
            try {
                dir.mkdirs()
                for (v in voiceNames) fetch("voices/$v.bin", File(dir, "$v.bin")) { }
                fetch("onnx/$MODEL", File(dir, MODEL)) { _state.value = State.Downloading(it) }
                if (!complete()) throw IOException("The download wasn't complete.")
                _state.value = State.Ready
                onReady(true)
                tune()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Kokoro download failed: $e")
                _state.value = State.Failed(if (e is Problem) e.message!! else "The download stopped. Tap to go on.")
            }
        }
    }

    /** Keeps what has arrived, so the next try goes on from there. */
    @Synchronized
    fun pause() {
        download?.cancel()
        if (_state.value is State.Downloading) _state.value = State.Missing
    }

    fun remove() {
        pause()
        scope.launch(Dispatchers.IO) {
            tuner?.cancelAndJoin()
            engine.withLock {
                close()
                dir.deleteRecursively()
                _state.value = State.Missing
                _pace.value = null
                _tuning.value = null
            }
            onReady(false)
        }
    }

    private class Problem(why: String) : IOException(why)

    private suspend fun fetch(path: String, to: File, progress: (Float) -> Unit) {
        if (to.isFile) return
        val part = File(dir, to.name + ".part")
        val have = part.length()
        val req = Request.Builder().url("$from/$path").apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        val call = http.newCall(req)
        // Cancelling must also end a read that waits for the network.
        val watcher = scope.launch(currentCoroutineContext()[Job]!!) { try { awaitCancellation() } finally { call.cancel() } }
        val sum: String?
        try {
            call.execute().use { r ->
                if (r.code == 416) { part.delete(); throw IOException("range refused") }
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                sum = checksum(r)
                val goesOn = r.code == 206
                val done0 = if (goesOn) have else 0L
                val total = done0 + r.body!!.contentLength()
                if (dir.usableSpace < total - done0 + SPARE_BYTES) throw Problem("Not enough free space. It needs 330 MB.")
                FileOutputStream(part, goesOn).use { out ->
                    val input = r.body!!.byteStream()
                    val buf = ByteArray(64 * 1024)
                    var done = done0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        currentCoroutineContext().ensureActive()
                        out.write(buf, 0, n)
                        done += n
                        progress(done.toFloat() / total)
                    }
                    if (done != total) throw IOException("got $done of $total bytes")
                }
            }
        } finally {
            watcher.cancel()
        }
        if (sum != null && sha256(part) != sum) {
            part.delete()
            throw IOException("$path isn't the published file")
        }
        if (!part.renameTo(to)) throw IOException("couldn't save $path")
    }

    /** The host tells the file's SHA-256 before it forwards to the server that has the bytes. */
    private fun checksum(r: Response): String? =
        generateSequence(r) { it.priorResponse }.mapNotNull { it.header("X-Linked-Etag") }.firstOrNull()
            ?.trim('"')?.takeIf { Regex("[0-9a-f]{64}").matches(it) }

    private fun sha256(f: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = i.read(buf); if (n < 0) break; hash.update(buf, 0, n) }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    // ------------------------------------------------ finding the fastest way to run it

    private fun savedTuning(): Tuning? = runCatching {
        val results = File(dir, SPEEDS).readLines().map { line ->
            val (model, threads, waits, ratio) = line.split(' ')
            Setup(model, threads.toInt(), waits.toBoolean()) to ratio.toFloat()
        }
        Tuning(1, 0, results)
    }.getOrNull()?.takeIf { it.results.isNotEmpty() }

    /** Says the same sentence with every setup and keeps the fastest. Takes under a minute or two, once. */
    fun tune(again: Boolean = false) {
        synchronized(this) {
            if (_state.value != State.Ready || _tuning.value.let { it != null && (it.running || !again) }) return
            _tuning.value = Tuning(1, setups.size)
        }
        tuner = scope.launch(Dispatchers.Default) {
            val results = mutableListOf<Pair<Setup, Float>>()
            try {
                for ((i, s) in setups.withIndex()) {
                    _tuning.value = Tuning(i + 1, setups.size, results.toList())
                    val soFar = results.minOfOrNull { it.second }
                    if (s.model == SMALL) {
                        // Another 92 MB, so only where the full model can't keep up.
                        if (soFar != null && soFar < COMFORTABLE) continue
                        fetch("onnx/$SMALL", File(dir, SMALL)) { }
                    }
                    if (!File(dir, s.model).isFile) continue
                    try {
                        val ratio = engine.withLock { measure(s) }
                        log("Kokoro ${s.name}: ratio ${"%.2f".format(Locale.US, ratio)}")
                        results += s to ratio
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log("Kokoro ${s.name} failed: $e")
                    }
                }
            } catch (e: IOException) {
                log("Kokoro: no small model to try: $e")
            } finally {
                engine.withLock {
                    close()
                    val best = results.minByOrNull { it.second }?.first
                    if (best == null) {
                        _tuning.value = null
                    } else {
                        File(dir, SPEEDS).writeText(results.joinToString("\n") { (s, r) -> "${s.model} ${s.threads} ${s.shortWaits} $r" })
                        if (best.model != SMALL) File(dir, SMALL).delete()
                        _tuning.value = Tuning(1, 0, results)
                    }
                }
            }
        }
    }

    /** The better of two tries, after one that doesn't count. */
    private suspend fun measure(setup: Setup): Float {
        close()
        open(setup)
        val style = style(voiceNames.first())
        val ids = KokoroText.ids(text!!.pieces(TRIAL).first())
        return (0..2).map {
            val t = System.nanoTime()
            val pcm = make(ids, style)
            (System.nanoTime() - t) / 1e9f / maxOf(pcm.size / 2f / RATE, 0.1f)
        }.drop(1).min()
    }

    // ------------------------------------------------ speaking

    /** One sentence at a time, and nobody closes the model while it speaks. */
    private val engine = Mutex()
    private var model: OrtSession? = null
    private var text: KokoroText? = null
    private var rest: Job? = null

    /** Loading takes a moment, so it starts while the person is still talking. */
    fun warm() {
        if (_state.value != State.Ready) return
        scope.launch(Dispatchers.Default) {
            try { engine.withLock { open(); restSoon() } } catch (e: Exception) { log("Kokoro didn't load: $e") }
        }
    }

    /** 24 kHz mono PCM16, a piece of text at a time. */
    suspend fun speak(voice: String, words: String, onAudio: suspend (ByteArray) -> Unit) {
        if (_state.value != State.Ready) throw IOException("Kokoro isn't on this phone yet.")
        if (!KokoroText.canRead(words)) throw IOException("Kokoro only reads English here.")
        val started = System.nanoTime()
        var first = 0L
        var busy = 0L
        var samples = 0L
        engine.withLock {
            try {
                withContext(Dispatchers.Default) { open() }
                val style = style(voice)
                for (sounds in text!!.pieces(words)) {
                    currentCoroutineContext().ensureActive()
                    val t = System.nanoTime()
                    val pcm = make(KokoroText.ids(sounds), style)
                    busy += System.nanoTime() - t
                    samples += pcm.size / 2
                    if (first == 0L) first = System.nanoTime() - started
                    onAudio(pcm)
                }
            } finally {
                restSoon()
            }
        }
        if (samples == 0L) return
        val pace = Pace(first / 1_000_000, busy / 1e9f / (samples / RATE.toFloat()))
        _pace.value = pace
        log("Kokoro: first sound after ${pace.firstMs} ms, ${samples / RATE} s of speech, ratio ${"%.2f".format(pace.ratio)}")
    }

    private fun chosen(): Setup = _tuning.value?.takeIf { !it.running }?.best?.first?.takeIf { File(dir, it.model).isFile }
        ?: Setup(if (File(dir, MODEL).isFile) MODEL else SMALL, 4)

    private fun open(setup: Setup = chosen()): OrtSession {
        rest?.cancel()
        if (text == null) text = KokoroText(SoundList(soundList()))
        return model ?: OrtSession.SessionOptions().use { o ->
            o.setIntraOpNumThreads(minOf(setup.threads, Runtime.getRuntime().availableProcessors()))
            // Numbers too small to hear can be many times slower to calculate with.
            o.addConfigEntry("session.set_denormal_as_zero", "1")
            if (setup.shortWaits) {
                // What ONNX Runtime suggests for phones, where not all cores are equally fast.
                o.addConfigEntry("session.intra_op.spin_duration_us", "1000")
                o.addConfigEntry("session.intra_op.spin_backoff_max", "8")
            }
            // Every sentence has another length, so a plan made for the last one only holds on to memory.
            o.setMemoryPatternOptimization(false)
            OrtEnvironment.getEnvironment().createSession(File(dir, setup.model).path, o)
        }.also { model = it }
    }

    private fun close() {
        model?.close()
        model = null
        text = null
    }

    /** It takes over half a gigabyte of memory, so it isn't kept for long. */
    private fun restSoon() {
        rest?.cancel()
        rest = scope.launch {
            delay(REST_MS)
            engine.withLock { close() }
        }
    }

    /** 510 rows of 256 numbers: how the voice sounds, by length of the text. */
    private fun style(voice: String): FloatBuffer {
        val f = File(dir, "${voice.takeIf { it in voiceNames } ?: voiceNames.first()}.bin")
        return ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    }

    private suspend fun make(ids: LongArray, style: FloatBuffer): ByteArray = withContext(Dispatchers.Default) {
        val env = OrtEnvironment.getEnvironment()
        val input = LongArray(ids.size + 2).also { ids.copyInto(it, 1) }
        val row = FloatArray(STYLE).also { style.duplicate().apply { position(minOf(ids.size, STYLE_ROWS - 1) * STYLE) }.get(it) }
        val options = OrtSession.RunOptions()
        // Stopping a reply stops the work in the middle of a sentence too.
        val watcher = launch(Dispatchers.IO) { try { awaitCancellation() } finally { options.setTerminate(true) } }
        try {
            OnnxTensor.createTensor(env, LongBuffer.wrap(input), longArrayOf(1, input.size.toLong())).use { i ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(row), longArrayOf(1, STYLE.toLong())).use { s ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(1f)), longArrayOf(1)).use { v ->
                        open().run(mapOf("input_ids" to i, "style" to s, "speed" to v), options).use { out ->
                            pcm((out.get(0) as OnnxTensor).floatBuffer)
                        }
                    }
                }
            }
        } catch (e: ai.onnxruntime.OrtException) {
            ensureActive()
            throw IOException("Kokoro couldn't say that: ${e.message}", e)
        } finally {
            withContext(NonCancellable) { watcher.cancelAndJoin() }
            options.close()
        }
    }

    companion object {
        /** Fixed to one version of the files, so nothing changes under the app. */
        const val SOURCE = "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/1939ad2a8e416c0acfeecc08a694d14ef25f2231"
        internal const val MODEL = "model.onnx"
        /** The same voice with rounded numbers: 92 MB. */
        internal const val SMALL = "model_quantized.onnx"
        private const val SPEEDS = "speeds.txt"
        /** Quick enough to stay ahead of the listener, with some room for a warm phone. */
        const val COMFORTABLE = 0.75f
        private const val TRIAL = "Your meeting moved to three, and Alex has the new drawings."

        internal fun setups(fastCores: Int): List<Setup> = listOf(
            Setup(MODEL, 4), Setup(MODEL, 4, shortWaits = true), Setup(MODEL, fastCores.coerceIn(2, 6), shortWaits = true), Setup(MODEL, 2),
            Setup(SMALL, 4, shortWaits = true), Setup(SMALL, 2),
        ).distinct()

        /** Phones mix fast and slow cores. All but the slowest kind count. */
        internal fun fastCores(root: File = File("/sys/devices/system/cpu")): Int {
            val speeds = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { i ->
                runCatching { File(root, "cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
            }
            return speeds.count { it > speeds.min() }.takeIf { it > 0 } ?: 4
        }

        private const val RATE = 24_000
        private const val STYLE = 256
        private const val STYLE_ROWS = 510
        private const val VOICE_BYTES = STYLE * STYLE_ROWS * 4L
        private const val SPARE_BYTES = 50_000_000L
        private const val REST_MS = 180_000L

        /** The American voices with the best marks from Kokoro's makers. */
        val VOICES = listOf("af_heart", "af_bella", "af_sarah", "af_kore", "af_aoede", "am_michael", "am_fenrir", "am_puck")

        /** To 16 bits, without the silence that Kokoro puts around every piece. */
        internal fun pcm(sound: FloatBuffer): ByteArray {
            val all = FloatArray(sound.remaining()).also { sound.get(it) }
            val quiet = 0.01f
            val a = all.indexOfFirst { it > quiet || it < -quiet }
            if (a < 0) return ByteArray(0)
            val b = all.indexOfLast { it > quiet || it < -quiet }
            val from = maxOf(0, a - RATE / 20)
            val to = minOf(all.size, b + RATE / 5)
            val out = ByteBuffer.allocate((to - from) * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in from until to) out.putShort((all[i].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort())
            return out.array()
        }
    }
}

object KokoroSpeech : SpeechService("kokoro", "Kokoro", "", null) {
    /** Set by [VoiceCenter], which knows where files go. */
    @Volatile internal var phone: Kokoro? = null

    override val listens = false
    override val voices = listOf(
        VoiceOption("af_heart", "Heart", "Warm"), VoiceOption("af_bella", "Bella", "Lively"), VoiceOption("af_sarah", "Sarah"),
        VoiceOption("af_kore", "Kore"), VoiceOption("af_aoede", "Aoede"), VoiceOption("am_michael", "Michael"),
        VoiceOption("am_fenrir", "Fenrir"), VoiceOption("am_puck", "Puck"),
    )
    override val defaults = mapOf(
        "claude" to "af_heart", "chatgpt" to "af_bella", "openclaw" to "am_michael", "grok" to "am_fenrir", "gemini" to "af_sarah",
        "hermes" to "am_puck", "copilot" to "af_aoede", "openrouter" to "af_kore",
    )

    override suspend fun speak(key: String, voice: String, text: String, onAudio: suspend (ByteArray) -> Unit) =
        (phone ?: throw IOException("Kokoro isn't on this phone yet.")).speak(voice, text, onAudio)

    override fun listen(language: String): SttDialect = error("Kokoro only speaks")
}
