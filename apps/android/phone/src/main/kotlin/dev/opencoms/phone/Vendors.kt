package dev.opencoms.phone

import dev.opencoms.protocol.Character
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.Protocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL

/** What someone needs to connect an AI, as the few words shown next to its name. */
enum class Way(val label: String) { PLAN("Your plan"), KEY("API key"), FREE_KEY("Free API key"), COMPUTER("On your computer") }

enum class ApiStyle { OPENAI_COMPAT, ANTHROPIC, COMPUTER, SUBSCRIPTION_ONLY, SOON }

/**
 * An AI provider the user can connect. Names say which service a connection
 * talks to; the badge shows the vendor's official logo (characters/logos/).
 */
data class Vendor(
    val id: String,
    val name: String,
    val blurb: String,
    /** character face used for this connection */
    val characterId: String,
    val style: ApiStyle,
    val baseUrl: String = "",
    val keyUrl: String = "",
    val keySteps: List<String> = emptyList(),
    val keyPrefix: String? = null,
    /** substrings, best first, used to pick a model from the provider's list */
    val preferModels: List<String> = emptyList(),
    val avoidModels: List<String> = listOf("embed", "tts", "audio", "realtime", "transcribe", "image", "vision", "search", "moderation", "whisper", "dall", "live", "codex"),
    val defaultModel: String? = null,
    /** plans that can be linked through the bridge (setup.do); null = no plan linking */
    val plans: String? = null,
    /** shown when a plan can't be linked, to say why */
    val noPlanNote: String? = null,
    /** the vendor gives out keys that cost nothing */
    val freeKey: Boolean = false,
) {
    /** Follows from what the setup screens offer, so the two can't disagree. */
    val ways: List<Way>
        get() = buildList {
            if (plans != null) add(Way.PLAN)
            when (style) {
                ApiStyle.OPENAI_COMPAT, ApiStyle.ANTHROPIC -> add(if (freeKey) Way.FREE_KEY else Way.KEY)
                ApiStyle.COMPUTER -> add(Way.COMPUTER)
                ApiStyle.SUBSCRIPTION_ONLY, ApiStyle.SOON -> {}
            }
        }
}

object Vendors {
    val claude = Vendor(
        "claude", "Claude", "Anthropic's Claude", "claude", ApiStyle.ANTHROPIC,
        baseUrl = "https://api.anthropic.com/v1",
        keyUrl = "https://console.anthropic.com/settings/keys",
        keySteps = listOf("Sign in to the Claude Console (API billing is separate from a Claude.ai plan).", "Tap Create Key, name it OpenComs, copy it.", "Come back and paste it below."),
        keyPrefix = "sk-ant-",
        preferModels = listOf("sonnet", "haiku", "opus"),
        plans = "Pro or Max",
    )
    val chatgpt = Vendor(
        "chatgpt", "ChatGPT", "OpenAI models", "chatgpt", ApiStyle.OPENAI_COMPAT,
        baseUrl = "https://api.openai.com/v1",
        keyUrl = "https://platform.openai.com/api-keys",
        keySteps = listOf("Sign in to the OpenAI platform (API billing is separate from ChatGPT Plus).", "Tap Create new secret key, copy it.", "Come back and paste it below."),
        keyPrefix = "sk-",
        preferModels = listOf("gpt-5-mini", "gpt-5", "gpt-4.1-mini", "gpt-4o-mini", "gpt-4o"),
        plans = "Plus or Pro",
    )
    val gemini = Vendor(
        "gemini", "Gemini", "Google's Gemini", "gemini", ApiStyle.OPENAI_COMPAT,
        baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        keyUrl = "https://aistudio.google.com/apikey",
        keySteps = listOf("Sign in to Google AI Studio with your Google account (free tier available).", "Tap Create API key, copy it.", "Come back and paste it below."),
        preferModels = listOf("flash", "pro"),
        avoidModels = listOf("embed", "tts", "audio", "image", "live", "lite", "thinking", "exp", "aqa", "imagen", "veo", "learnlm", "gemma"),
        noPlanNote = "Google doesn't allow other apps to use a Gemini plan, so Gemini connects with a free Google AI Studio key instead.",
        freeKey = true,
    )
    val grok = Vendor(
        "grok", "Grok", "xAI's Grok", "grok", ApiStyle.OPENAI_COMPAT,
        baseUrl = "https://api.x.ai/v1",
        keyUrl = "https://console.x.ai",
        keySteps = listOf("Sign in to the xAI console.", "Open API Keys, create a key, copy it.", "Come back and paste it below."),
        keyPrefix = "xai-",
        preferModels = listOf("fast", "mini", "grok"),
        plans = "X Subscription, SuperGrok or Cursor",
    )
    val openrouter = Vendor(
        "openrouter", "OpenRouter", "Hundreds of models with one key", "openrouter", ApiStyle.OPENAI_COMPAT,
        baseUrl = "https://openrouter.ai/api/v1",
        keyUrl = "https://openrouter.ai/keys",
        keySteps = listOf("Sign in to OpenRouter.", "Tap Create Key, copy it.", "Come back and paste it below."),
        keyPrefix = "sk-or-",
        defaultModel = "openrouter/auto",
    )
    val computer = Vendor(
        "computer", "Other agents on my computer", "Anything the OpenComs bridge can run", "agent", ApiStyle.COMPUTER,
    )
    val githubCopilot = Vendor(
        "copilot", "GitHub Copilot", "Your Copilot plan", "copilot", ApiStyle.SUBSCRIPTION_ONLY,
        plans = "Free, Pro or Pro+",
    )
    val openclaw = Vendor("openclaw", "OpenClaw", "Your OpenClaw gateway", "openclaw", ApiStyle.COMPUTER)
    val hermes = Vendor("hermes", "Hermes Agent", "Runs on your computer", "hermes", ApiStyle.COMPUTER)
    val msCopilot = Vendor(
        "ms-copilot", "Microsoft Copilot", "Not available", "copilot", ApiStyle.SOON,
        noPlanNote = "Microsoft doesn't let other apps use Microsoft Copilot. GitHub Copilot works.",
    )

    /** Only AIs that can really be set up today (no "not available" rows; Hermes waits for a bridge adapter). */
    val all = listOf(claude, chatgpt, gemini, grok, githubCopilot, openrouter, openclaw, computer)

    fun byId(id: String?): Vendor? = (all + listOf(hermes, msCopilot)).firstOrNull { it.id == id }
}

@Serializable
data class Connection(val vendor: String, val apiKey: String = "", val model: String = "")

/** The provider answered, but not with a reply. The message is its own reason, not yet fit to show. */
class Refused(reason: String) : java.io.IOException(reason)

/** Calls a provider directly from the phone with the user's own key. */
class DirectBackend(private val vendor: Vendor, private val conn: Connection) : AgentBackend {
    override val label = vendor.name
    override val kind = vendor.id

    override suspend fun reply(character: Character, history: List<Turn>, text: String): String = withContext(Dispatchers.IO) {
        val system = "You are ${vendor.name}, answering through the user's smartwatch. Lead with the answer. " +
            "Reply in 1-3 short spoken sentences (under 45 words) unless asked for more. No markdown, lists, URLs or emoji. " +
            "Start sentences with a mood tag when it fits: <<<happy>>>, <<<thinking>>>, <<<focused>>>, <<<sad>>>, <<<surprised>>>. Never explain the tags."
        val turns = history.takeLast(10).map { (if (it.fromUser) "user" else "assistant") to it.text } + ("user" to text)
        val (code, body) = when (vendor.style) {
            ApiStyle.ANTHROPIC -> Http.call(
                "POST", "${vendor.baseUrl}/messages", anthropicHeaders(conn.apiKey),
                buildJsonObject {
                    put("model", conn.model)
                    put("max_tokens", 400)
                    put("system", system)
                    put("messages", buildJsonArray { turns.forEach { (r, t) -> add(buildJsonObject { put("role", r); put("content", t) }) } })
                }.toString(),
            )
            else -> Http.call(
                "POST", "${vendor.baseUrl}/chat/completions", bearer(conn.apiKey),
                buildJsonObject {
                    put("model", conn.model)
                    put("max_tokens", 400)
                    put("messages", buildJsonArray {
                        add(buildJsonObject { put("role", "system"); put("content", system) })
                        turns.forEach { (r, t) -> add(buildJsonObject { put("role", r); put("content", t) }) }
                    })
                }.toString(),
            )
        }
        if (code !in 200..299) {
            throw Refused("${vendor.name} returned $code: ${Http.errorMessage(body).take(300)}")
        }
        val json = Protocol.json.parseToJsonElement(body).jsonObject
        val out = when (vendor.style) {
            ApiStyle.ANTHROPIC -> json["content"]?.jsonArray?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            else -> json["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
        }
        out?.takeIf { it.isNotBlank() } ?: throw Refused("${vendor.name} returned an empty reply")
    }

    companion object {
        fun bearer(key: String) = mapOf("Authorization" to "Bearer $key")
        fun anthropicHeaders(key: String) = mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01")

        /**
         * Check the key by listing models, and pick a sensible default model.
         * Returns the model id, or an error message.
         */
        suspend fun verify(vendor: Vendor, key: String): Result<String> = withContext(Dispatchers.IO) {
            runCatching {
                val headers = if (vendor.style == ApiStyle.ANTHROPIC) anthropicHeaders(key) else bearer(key)
                // OpenRouter lists its models to anyone, so only its key page can tell a wrong key.
                val page = if (vendor.id == "openrouter") "key" else "models"
                val (code, body) = Http.call("GET", "${vendor.baseUrl}/$page", headers, null)
                if (code == 401 || code == 403) error("That key was rejected. Copy it again and paste the whole thing.")
                if (code !in 200..299) error(Problems.of(vendor.id, vendor.name, "${vendor.name} returned $code: ${Http.errorMessage(body).take(300)}", Problems.Way.KEY_ON_PHONE, linking = true).title + " Try again in a few minutes.")
                vendor.defaultModel ?: pickModel(vendor, body) ?: error("Connected, but no chat model was found on this account.")
            }
        }

        fun pickModel(vendor: Vendor, body: String): String? {
            val data = Protocol.json.parseToJsonElement(body).jsonObject["data"]?.jsonArray ?: return null
            val models = data.mapNotNull { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/") ?: return@mapNotNull null
                val created = o["created"]?.jsonPrimitive?.longOrNull ?: 0L
                id to created
            }.filter { (id, _) -> vendor.avoidModels.none { id.contains(it, ignoreCase = true) } }
            for (pref in vendor.preferModels) {
                val hits = models.filter { it.first.contains(pref, ignoreCase = true) }
                if (hits.isNotEmpty()) {
                    // newest first: by created time, then by id (version numbers sort high)
                    return hits.sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenByDescending { it.first }).first().first
                }
            }
            return models.firstOrNull()?.first
        }
    }
}

object Http {
    fun call(method: String, url: String, headers: Map<String, String>, body: String?, readTimeoutMs: Int = 60_000): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json")
            setRequestProperty("X-Title", "OpenComs")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to text
        } finally {
            conn.disconnect()
        }
    }

    fun errorMessage(body: String): String = try {
        val el = Protocol.json.parseToJsonElement(body)
        val o = (el as? JsonArray)?.firstOrNull()?.jsonObject ?: el.jsonObject
        val err = o["error"]
        when (err) {
            is JsonObject -> err["message"]?.jsonPrimitive?.contentOrNull
            is JsonPrimitive -> err.contentOrNull
            else -> null
        } ?: body.take(120)
    } catch (e: Exception) {
        body.take(120)
    }
}

object ConnectionsCodec {
    private val ser = ListSerializer(Connection.serializer())
    fun encode(list: List<Connection>): String = Protocol.json.encodeToString(ser, list)
    fun decode(s: String?): List<Connection> = s?.let { runCatching { Protocol.json.decodeFromString(ser, it) }.getOrNull() } ?: emptyList()
}
