package dev.opencoms.phone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.Base64
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.TimeUnit

data class VoiceOption(val id: String, val name: String, val note: String = "")

/** A company's speech service, used with the user's own key for it. [KokoroSpeech] runs on the phone and needs none. */
sealed class SpeechService(val id: String, val name: String, val keyUrl: String, val keyPrefix: String?) {
    constructor(v: Vendor) : this(v.id, v.name, v.keyUrl, v.keyPrefix)

    /** false = it only speaks, and another service does the listening. */
    open val listens: Boolean get() = true

    /** Built-in voices; ElevenLabs instead lists the user's own (see [ElevenSpeech.loadVoices]). */
    abstract val voices: List<VoiceOption>

    /** A voice per AI, so two AIs sharing one account still sound different. */
    protected abstract val defaults: Map<String, String>

    fun defaultVoice(ai: String, available: List<VoiceOption> = voices): String? {
        defaults[ai]?.let { d -> if (available.any { it.id == d }) return d }
        if (available.isEmpty()) return null
        val known = Vendors.all.indexOfFirst { it.id == ai }
        return available[(if (known >= 0) known else Math.floorMod(ai.hashCode(), available.size)) % available.size].id
    }

    abstract suspend fun speak(key: String, voice: String, text: String, onAudio: suspend (ByteArray) -> Unit)
    /** [language], such as "en", is what will be spoken, for a service that wants to be told. */
    abstract fun listen(language: String = Locale.getDefault().language): SttDialect

    companion object {
        // Lazy: the subclasses are objects of this class.
        val all: List<SpeechService> by lazy { listOf(GrokSpeech, GeminiSpeech, OpenAiSpeech, ElevenSpeech, KokoroSpeech) }
        fun byId(id: String?): SpeechService? = all.firstOrNull { it.id == id }
    }
}

// ---------------------------------------------------------------- speech to text

/** What one service's live transcription socket says and expects. Pure, so it can be tested without a network. */
interface SttDialect {
    fun request(key: String): Request
    /** Sent as soon as the socket opens. */
    val hello: List<String> get() = emptyList()
    /** Audio waits for this message; null = send right after [hello]. */
    val readyType: String? get() = null
    /** Sample rate this service wants. */
    val rate: Int get() = 16_000
    /** Text frame for this audio, or null to send the raw bytes. */
    fun audioFrame(pcm: ByteArray): String?
    val goodbye: List<String>
    fun onMessage(msg: JsonObject, heard: Transcript)
}

/** What has been heard so far. Settled pieces are kept by start time, so a corrected piece replaces its older version. */
class Transcript {
    private val settled = TreeMap<Double, String>()
    private var next = 0.0
    var interim = ""
    /** The service answered the end-of-audio message. Only looked at after the button is released. */
    var done = false
    var error: String? = null

    fun settle(text: String, start: Double = next) {
        settled.tailMap(start, true).clear()
        if (text.isNotBlank()) settled[start] = text.trim()
        next = maxOf(next, start) + 0.001
        interim = ""
    }

    fun replaceAll(text: String) {
        settled.clear()
        settle(text, 0.0)
    }

    val hasSettled: Boolean get() = settled.isNotEmpty()
    val text: String get() = (settled.values + interim.trim()).filter { it.isNotEmpty() }.joinToString(" ")
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
internal fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)

/** 16-bit mono, linear. Good enough for speech going to a recogniser. */
internal fun resample(pcm: ByteArray, from: Int, to: Int): ByteArray {
    if (from == to || pcm.size < 2) return pcm
    val n = pcm.size / 2
    fun s(i: Int): Int = (pcm[2 * i].toInt() and 0xff) or (pcm[2 * i + 1].toInt() shl 8)
    val m = (n.toLong() * to / from).toInt()
    val out = ByteArray(m * 2)
    for (i in 0 until m) {
        val pos = i.toDouble() * from / to
        val a = pos.toInt().coerceAtMost(n - 1)
        val b = (a + 1).coerceAtMost(n - 1)
        val v = (s(a) + (s(b) - s(a)) * (pos - a)).toInt()
        out[2 * i] = v.toByte()
        out[2 * i + 1] = (v shr 8).toByte()
    }
    return out
}

internal val speechHttp: OkHttpClient by lazy {
    OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
}

internal val JSON_BODY = "application/json".toMediaType()

/** POST and hand the body over as it arrives. Cancelling the coroutine drops the call. */
internal suspend fun postStreaming(
    request: Request,
    problem: (Int, String) -> String = { code, body -> "$code: ${Http.errorMessage(body)}" },
    onBody: suspend (Response) -> Unit,
) = withContext(Dispatchers.IO) {
    val call = speechHttp.newCall(request)
    val watcher = launch { try { awaitCancellation() } finally { call.cancel() } }
    call.execute().use { r ->
        if (!r.isSuccessful) throw IOException(problem(r.code, r.body?.string().orEmpty()))
        onBody(r)
    }
    watcher.cancel()
}

internal suspend fun rawAudio(r: Response, onAudio: suspend (ByteArray) -> Unit) {
    val input = r.body!!.byteStream()
    val buf = ByteArray(4_800) // 0.1 s
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        if (n > 0) onAudio(buf.copyOf(n))
    }
}
