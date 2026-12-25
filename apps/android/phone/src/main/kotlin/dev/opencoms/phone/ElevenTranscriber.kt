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

/** Writes down a whole recording with ElevenLabs: who said what, and when. */
internal object ElevenTranscriber {
    /** The answer only comes once all of it is written down. */
    private val http: OkHttpClient by lazy { speechHttp.newBuilder().writeTimeout(2, TimeUnit.MINUTES).readTimeout(20, TimeUnit.MINUTES).build() }

    suspend fun transcribe(key: String, sound: File, url: String = "https://api.elevenlabs.io/v1/speech-to-text"): List<TranscriptLine> = withContext(Dispatchers.IO) {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model_id", "scribe_v3")
            .addFormDataPart("diarize", "true")
            .addFormDataPart("tag_audio_events", "false")
            .addFormDataPart("timestamps_granularity", "word")
            .addFormDataPart("file", "recording.aac", sound.asRequestBody("audio/aac".toMediaType()))
            .build()
        http.newCall(Request.Builder().url(url).header("xi-api-key", key).post(body).build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw java.io.IOException(ElevenSpeech.problem(r.code, text))
            lines(text)
        }
    }

    /** A new line for another speaker, after a pause, and after a sentence once the line is long. */
    internal fun lines(body: String): List<TranscriptLine> {
        data class Open(val at: Long, val who: String?, val text: StringBuilder, var end: Long)
        val done = mutableListOf<Open>()
        var open: Open? = null
        for (el in (Protocol.json.parseToJsonElement(body).jsonObject["words"] as? JsonArray).orEmpty()) {
            val w = el as? JsonObject ?: continue
            val text = w.str("text") ?: continue
            if (w.str("type") != "word") {
                if (w.str("type") == "spacing") open?.text?.append(text)
                continue
            }
            val start = ((w.str("start")?.toDoubleOrNull() ?: 0.0) * 1000).toLong()
            val who = w.str("speaker_id")
            val now = open
            val fresh = now == null || who != now.who || start - now.end > PAUSE_MS ||
                now.text.length > LONG && now.text.trimEnd().lastOrNull() in SENTENCE_ENDS
            val line = if (fresh) Open(start, who, StringBuilder(), start).also { open = it; done += it } else now!!
            line.text.append(text)
            line.end = ((w.str("end")?.toDoubleOrNull() ?: 0.0) * 1000).toLong().coerceAtLeast(start)
        }
        val speakers = done.mapNotNull { it.who }.distinct()
        return done.map { l -> TranscriptLine(l.at, l.text.toString().trim(), if (speakers.size > 1) speakers.indexOf(l.who).takeIf { it >= 0 }?.plus(1) else null) }
    }

    private const val PAUSE_MS = 2_000L
    private const val LONG = 160
    private val SENTENCE_ENDS = setOf('.', '!', '?', '…', '。', '！', '？')
}
