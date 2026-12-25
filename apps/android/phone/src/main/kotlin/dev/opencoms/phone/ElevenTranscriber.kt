package dev.opencoms.phone

import dev.opencoms.protocol.Protocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

/** [guesses] are names by speaker, counted like [TranscriptLine.speaker]. [raw] is the whole answer: every word with its own time. */
internal data class WrittenDown(val lines: List<TranscriptLine>, val guesses: Map<Int, String> = emptyMap(), val raw: String? = null, val by: WrittenBy? = null)

/** Writes down a whole recording with ElevenLabs: who said what, and when. */
internal object ElevenTranscriber {
    /** The answer only comes once all of it is written down. */
    private val http: OkHttpClient by lazy { speechHttp.newBuilder().writeTimeout(2, TimeUnit.MINUTES).readTimeout(20, TimeUnit.MINUTES).build() }

    suspend fun transcribe(key: String, sound: File, pauses: List<Long> = emptyList(), people: Int? = null, url: String = "https://api.elevenlabs.io/v1/speech-to-text"): WrittenDown = withContext(Dispatchers.IO) {
        val settings = if (people == null) SETTINGS else SETTINGS + ("num_speakers" to "$people")
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model_id", MODEL)
            .apply { settings.forEach { (k, v) -> addFormDataPart(k, v) } }
            .addFormDataPart("file", "recording.aac", sound.asRequestBody("audio/aac".toMediaType()))
            .build()
        http.newCall(Request.Builder().url(url).header("xi-api-key", key).post(body).build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw java.io.IOException(ElevenSpeech.problem(r.code, text))
            read(text, pauses).copy(by = WrittenBy("ElevenLabs", MODEL, System.currentTimeMillis(), settings))
        }
    }

    /** A new line for another speaker, after a silence, where the recording was paused ([pauses], in the sound), and after a sentence once the line is long. */
    internal fun read(body: String, pauses: List<Long> = emptyList()): WrittenDown {
        data class Open(val at: Long, val who: String?, val text: StringBuilder, var end: Long)
        val done = mutableListOf<Open>()
        var open: Open? = null
        val answer = Protocol.json.parseToJsonElement(body).jsonObject
        for (el in (answer["words"] as? JsonArray).orEmpty()) {
            val w = el as? JsonObject ?: continue
            val text = w.str("text") ?: continue
            if (w.str("type") != "word") {
                if (w.str("type") == "spacing") open?.text?.append(text)
                continue
            }
            val began = ((w.str("start")?.toDoubleOrNull() ?: 0.0) * 1000).toLong()
            val end = ((w.str("end")?.toDoubleOrNull() ?: 0.0) * 1000).toLong().coerceAtLeast(began)
            val who = w.str("speaker_id")
            val now = open
            // Times are a little off, so a word belongs to the side of the pause that most of it is on.
            val part = pauses.lastOrNull { it <= (began + end) / 2 } ?: 0
            val start = maxOf(began, part)
            val fresh = now == null || who != now.who || now.at < part || start - now.end > PAUSE_MS ||
                now.text.length > LONG && now.text.trimEnd().lastOrNull() in SENTENCE_ENDS
            val line = if (fresh) Open(start, who, StringBuilder(), start).also { open = it; done += it } else now!!
            line.text.append(text)
            line.end = maxOf(start, end)
        }
        val speakers = done.mapNotNull { it.who }.distinct()
        val lines = done.map { l -> TranscriptLine(l.at, l.text.toString().trim(), if (speakers.size > 1) speakers.indexOf(l.who).takeIf { it >= 0 }?.plus(1) else null, l.end) }
        val heard = answer["speaker_names"] as? JsonObject
        val guesses = speakers.mapIndexedNotNull { i, who -> heard?.str(who)?.trim()?.takeIf { it.isNotEmpty() }?.let { i + 1 to it } }.toMap()
        return WrittenDown(lines, guesses, body)
    }

    private const val MODEL = "scribe_v3"
    private val SETTINGS = mapOf(
        "diarize" to "true",
        // From what people say to each other ("Thanks, Dana"), not from their voices.
        "infer_speaker_names" to "true",
        // Laughter and the like, kept with the words.
        "tag_audio_events" to "true",
        "timestamps_granularity" to "word",
    )
    private const val PAUSE_MS = 2_000L
    private const val LONG = 160
    private val SENTENCE_ENDS = setOf('.', '!', '?', '…', '。', '！', '？')
}
