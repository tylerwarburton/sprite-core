package dev.opencoms.phone

import dev.opencoms.protocol.Character
import dev.opencoms.protocol.MockAgent
import dev.opencoms.protocol.Protocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.net.HttpURLConnection
import java.net.URL

/** One turn of history passed to a backend. */
data class Turn(val fromUser: Boolean, val text: String)

/**
 * Where a character's messages go. Today: the offline mock, or OpenRouter
 * straight from the phone. The relay/bridge backend (W1/W2) slots in here.
 */
interface AgentBackend {
    /** short label shown in the UI, e.g. "demo", "OpenRouter" */
    val label: String
    val kind: String
    suspend fun reply(character: Character, history: List<Turn>, text: String): String
}

object MockBackend : AgentBackend {
    override val label = "demo"
    override val kind = "mock"
    override suspend fun reply(character: Character, history: List<Turn>, text: String): String {
        kotlinx.coroutines.delay(600) // feel like an agent, show the thinking face
        return MockAgent.reply(character, text)
    }
}

class OpenRouterBackend(private val apiKey: String, private val model: String) : AgentBackend {
    override val label = "OpenRouter"
    override val kind = "openrouter"

    @Serializable
    private data class Msg(val role: String, val content: String)

    @Serializable
    private data class Req(val model: String, val messages: List<Msg>, val max_tokens: Int = 300)

    @Serializable
    private data class Choice(val message: Msg)

    @Serializable
    private data class Resp(val choices: List<Choice> = emptyList())

    override suspend fun reply(character: Character, history: List<Turn>, text: String): String =
        withContext(Dispatchers.IO) {
            val messages = buildList {
                add(Msg("system", "Your name is ${character.name}. ${character.bio} ${character.behavior}"))
                history.takeLast(10).forEach { add(Msg(if (it.fromUser) "user" else "assistant", it.text)) }
                add(Msg("user", text))
            }
            val payload = Protocol.json.encodeToString(Req.serializer(), Req(model, messages))
            val conn = (URL("https://openrouter.ai/api/v1/chat/completions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 60_000
                doOutput = true
                setRequestProperty("Authorization", "Bearer $apiKey")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("X-Title", "OpenComs")
            }
            try {
                conn.outputStream.use { it.write(payload.toByteArray()) }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    return@withContext "<<<sad>>> OpenRouter said no (HTTP $code). <<<thinking>>> Check your key in the phone app."
                }
                Protocol.json.decodeFromString(Resp.serializer(), body).choices.firstOrNull()?.message?.content
                    ?.takeIf { it.isNotBlank() }
                    ?: "<<<surprised>>> I got an empty answer back. Try again?"
            } finally {
                conn.disconnect()
            }
        }
}
