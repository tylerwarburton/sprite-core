package dev.opencoms.phone

import dev.opencoms.protocol.Protocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale

object ElevenSpeech : SpeechService("elevenlabs", "ElevenLabs", "https://elevenlabs.io/app/developers/api-keys", "sk_") {
    override val voices: List<VoiceOption> = emptyList()
    override val defaults = emptyMap<String, String>()

    /** The voices this account can use. Doubles as the key check. */
    suspend fun loadVoices(key: String): List<VoiceOption> = withContext(Dispatchers.IO) {
        val (code, body) = Http.call("GET", "https://api.elevenlabs.io/v2/voices?page_size=100", mapOf("xi-api-key" to key), null)
        if (code !in 200..299) throw IOException(problem(code, body))
        parseVoices(body)
    }

    internal fun parseVoices(body: String): List<VoiceOption> =
        (Protocol.json.parseToJsonElement(body).jsonObject["voices"] as? JsonArray).orEmpty().mapNotNull { el ->
            val v = el as? JsonObject ?: return@mapNotNull null
            val id = v.str("voice_id") ?: return@mapNotNull null
            option(id, v.str("name") ?: id, v.obj("labels")?.str("accent").orEmpty())
        }

    /** Names look like "Roger - Laid-Back, Casual". */
    internal fun option(id: String, name: String, note: String = "") =
        VoiceOption(id, name.substringBefore(" - "), name.substringAfter(" - ", note))

    private val PERMISSIONS = listOf("text_to_speech" to "Text to Speech", "speech_to_text" to "Speech to Text", "voices" to "Voices")

    internal fun problem(code: Int, body: String): String {
        val detail = runCatching { Protocol.json.parseToJsonElement(body).jsonObject }.getOrNull()?.obj("detail")
        return when {
            detail?.str("status") == "missing_permissions" -> {
                // Its message names the permission by id.
                val missing = PERMISSIONS.firstOrNull { (id, _) -> id in detail.str("message").orEmpty() }?.second
                "This key needs access to ${missing ?: "Voices, Text to Speech and Speech to Text"}."
            }
            code == 401 || code == 403 -> "That key was rejected. Copy it again."
            else -> detail?.str("message") ?: "ElevenLabs returned error $code."
        }
    }

    override suspend fun speak(key: String, voice: String, text: String, onAudio: suspend (ByteArray) -> Unit) {
        val url = "https://api.elevenlabs.io/v1/text-to-speech".toHttpUrl().newBuilder()
            .addPathSegment(voice).addPathSegment("stream").addQueryParameter("output_format", "pcm_24000").build()
        val body = buildJsonObject { put("text", text); put("model_id", "eleven_flash_v2_5") }
        val req = Request.Builder().url(url).header("xi-api-key", key).post(body.toString().toRequestBody(JSON_BODY)).build()
        postStreaming(req, ::problem) { rawAudio(it, onAudio) }
    }

    override fun listen(): SttDialect = object : SttDialect {
        override fun request(key: String): Request {
            val url = "https://api.elevenlabs.io/v1/speech-to-text/realtime".toHttpUrl().newBuilder()
                .addQueryParameter("model_id", "scribe_v3_live").addQueryParameter("audio_format", "pcm_16000")
                .addQueryParameter("commit_strategy", "manual")
            // Left to guess, it can take a very short message for another language.
            Locale.getDefault().language.takeIf { it.length == 2 }?.let { url.addQueryParameter("language_code", it) }
            return Request.Builder().url(url.build()).header("xi-api-key", key).build()
        }
        override val readyType = "session_started"
        override fun audioFrame(pcm: ByteArray) = """{"message_type":"input_audio_chunk","audio_base_64":"${b64(pcm)}"}"""
        override val goodbye = listOf("""{"message_type":"input_audio_chunk","audio_base_64":"","commit":true}""")
        override fun onMessage(msg: JsonObject, heard: Transcript) {
            val err = msg.str("error")
            when (msg.str("message_type")) {
                "partial_transcript" -> heard.interim = msg.str("text").orEmpty()
                "committed_transcript" -> {
                    heard.settle(msg.str("text").orEmpty())
                    heard.done = true
                }
                else -> if (err != null) heard.error = err
            }
        }
    }
}
