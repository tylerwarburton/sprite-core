package dev.opencoms.phone

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

object GrokSpeech : SpeechService(Vendors.grok) {
    override val voices = listOf(
        VoiceOption("eve", "Eve", "Upbeat"), VoiceOption("ara", "Ara", "Warm"), VoiceOption("leo", "Leo", "Strong"),
        VoiceOption("rex", "Rex", "Clear"), VoiceOption("sal", "Sal", "Smooth"), VoiceOption("lumen", "Lumen", "Articulate"),
        VoiceOption("luna", "Luna", "Gentle"), VoiceOption("ursa", "Ursa", "Friendly"), VoiceOption("orion", "Orion", "Rich"),
        VoiceOption("iris", "Iris", "Charming"), VoiceOption("lux", "Lux", "Calm"), VoiceOption("rigel", "Rigel", "Precise"),
    )
    override val defaults = mapOf("grok" to "eve", "claude" to "lumen", "chatgpt" to "sal", "gemini" to "ara")

    override suspend fun speak(key: String, voice: String, text: String, onAudio: suspend (ByteArray) -> Unit) {
        val body = buildJsonObject {
            put("text", text)
            put("voice_id", voice)
            put("language", "auto")
            putJsonObject("output_format") { put("codec", "pcm"); put("sample_rate", 24_000) }
        }
        val req = Request.Builder().url("https://api.grok.com/v1/tts").header("Authorization", "Bearer $key").post(body.toString().toRequestBody(JSON_BODY)).build()
        postStreaming(req) { rawAudio(it, onAudio) }
    }

    override fun listen(language: String) = object : SttDialect {
        override fun request(key: String) = Request.Builder()
            .url("https://api.grok.com/v1/stt?sample_rate=16000&encoding=pcm&interim_results=true")
            .header("Authorization", "Bearer $key").build()
        override val readyType = "transcript.created"
        override fun audioFrame(pcm: ByteArray): String? = null
        override val goodbye = listOf("""{"type":"audio.done"}""")
        override fun onMessage(msg: JsonObject, heard: Transcript) {
            when (msg.str("type")) {
                "transcript.partial" -> {
                    val text = msg.str("text").orEmpty()
                    if ((msg["is_final"] as? JsonPrimitive)?.booleanOrNull == true) {
                        val start = (msg["start"] as? JsonPrimitive)?.doubleOrNull
                        if (start != null) heard.settle(text, start) else heard.settle(text)
                    } else {
                        heard.interim = text
                    }
                }
                "transcript.done" -> {
                    msg.str("text")?.takeIf { it.isNotBlank() }?.let { heard.replaceAll(it) }
                    heard.done = true
                }
                "error" -> heard.error = msg.str("message") ?: "Grok speech error"
            }
        }
    }
}
