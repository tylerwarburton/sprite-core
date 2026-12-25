package dev.opencoms.phone

import dev.opencoms.protocol.Protocol
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

object GeminiSpeech : SpeechService(Vendors.gemini) {
    override val voices = listOf(
        VoiceOption("Kore", "Kore", "Firm"), VoiceOption("Puck", "Puck", "Upbeat"), VoiceOption("Sulafat", "Sulafat", "Warm"),
        VoiceOption("Charon", "Charon", "Informative"), VoiceOption("Zephyr", "Zephyr", "Bright"), VoiceOption("Aoede", "Aoede", "Breezy"),
        VoiceOption("Achird", "Achird", "Friendly"), VoiceOption("Algieba", "Algieba", "Smooth"), VoiceOption("Iapetus", "Iapetus", "Clear"),
        VoiceOption("Vindemiatrix", "Vindemiatrix", "Gentle"), VoiceOption("Gacrux", "Gacrux", "Mature"), VoiceOption("Sadachbia", "Sadachbia", "Lively"),
    )
    override val defaults = mapOf("gemini" to "Kore", "claude" to "Sulafat", "chatgpt" to "Charon", "grok" to "Puck")

    override suspend fun speak(key: String, voice: String, text: String, onAudio: suspend (ByteArray) -> Unit) {
        val body = buildJsonObject {
            put("model", "gemini-3.8-flash-lite-tts")
            putJsonArray("input") {
                add(buildJsonObject {
                    put("type", "user_input")
                    putJsonArray("content") { add(buildJsonObject { put("type", "text"); put("text", text) }) }
                })
            }
            putJsonObject("response_format") { put("type", "audio") }
            putJsonObject("generation_config") { putJsonArray("speech_config") { add(buildJsonObject { put("voice", voice) }) } }
            put("stream", true)
        }
        val req = Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/interactions")
            .header("x-goog-api-key", key).post(body.toString().toRequestBody(JSON_BODY)).build()
        postStreaming(req) { r ->
            val src = r.body!!.source()
            while (true) {
                val line = src.readUtf8Line() ?: break
                audioIn(line)?.let { onAudio(it) }
            }
        }
    }

    /** Audio in one server-sent-event line, if there is any. */
    internal fun audioIn(line: String): ByteArray? {
        if (!line.startsWith("data:")) return null
        val ev = runCatching { Protocol.json.parseToJsonElement(line.removePrefix("data:").trim()).jsonObject }.getOrNull() ?: return null
        ev.obj("error")?.let { throw IOException(it.str("message") ?: "Gemini speech error") }
        val delta = ev.obj("delta") ?: return null
        if (delta.str("type") != "audio") return null
        return delta.str("data")?.let(::unb64)
    }

    override fun listen(language: String) = object : SttDialect {
        override fun request(key: String) = Request.Builder().url(
            "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent".toHttpUrl()
                .newBuilder().addQueryParameter("key", key).build(),
        ).build()
        override val hello = listOf(
            """{"setup":{"model":"models/gemini-3.5-transcribe-live","generationConfig":{"responseModalities":["TEXT"]},"inputAudioTranscription":{"languageCodes":[]}}}""",
        )
        override val readyType = "setupComplete"
        override fun audioFrame(pcm: ByteArray) = """{"realtimeInput":{"audio":{"data":"${b64(pcm)}","mimeType":"audio/pcm;rate=16000"}}}"""
        override val goodbye = listOf("""{"realtimeInput":{"audioStreamEnd":true}}""")
        override fun onMessage(msg: JsonObject, heard: Transcript) {
            msg.obj("error")?.let { heard.error = it.str("message") ?: "Gemini speech error" }
            val c = msg.obj("serverContent") ?: return
            c.obj("interimInputTranscription")?.str("text")?.let { heard.interim = it }
            c.obj("inputTranscription")?.str("text")?.let { heard.settle(it) }
        }
    }
}
