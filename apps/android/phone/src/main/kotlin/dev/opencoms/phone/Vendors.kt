package dev.opencoms.phone

import dev.opencoms.protocol.AgentModel
import dev.opencoms.protocol.Character
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.Protocol
import dev.opencoms.ui.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL

/** What someone needs to connect an AI, as the few words shown next to its name. */
enum class Way(val label: String) { PLAN("Your plan"), KEY("API key"), FREE_KEY("Free API key"), COMPUTER("Run it yourself") }

/** FAMILY = several separate products under one name; the person picks which one next. */
enum class ApiStyle { OPENAI_COMPAT, ANTHROPIC, COMPUTER, SUBSCRIPTION_ONLY, SOON, FAMILY }

/**
 * An AI provider the user can connect. Names say which service a connection
 * talks to; the badge shows the vendor's official logo (characters/logos/).
 */
data class Vendor(
    val id: String,
    val name: String,
    val style: ApiStyle,
    val baseUrl: String = "",
    val keyUrl: String = "",
    val keySteps: List<String> = emptyList(),
    val keyPrefix: String? = null,
    /** substrings, best first, used to pick a model from the provider's list */
    val preferModels: List<String> = emptyList(),
    val avoidModels: List<String> = listOf("embed", "tts", "audio", "realtime", "transcribe", "image", "vision", "search", "moderation", "whisper", "dall", "live", "codex"),
    val defaultModel: String? = null,
    /** which of the provider's models can be chosen; null = none */
    val chooseModels: Regex? = null,
    /** plans that can be linked through the bridge (setup.do); null = no plan linking */
    val plans: String? = null,
    /** what someone should know before they link the plan */
    val planNote: String? = null,
    /** shown when a plan can't be linked, to say why */
    val noPlanNote: String? = null,
    /** the vendor gives out keys that cost nothing */
    val freeKey: Boolean = false,
    /** other names a computer may use for this company, e.g. Codex is OpenAI's */
    val alsoKnownAs: List<String> = emptyList(),
    /** the AI's own Android app; also listed in the manifest's queries */
    val app: String? = null,
    /** pages where the vendor shows usage of a plan, or of a key */
    val planUsageUrl: String? = null,
    val keyUsageUrl: String? = null,
    /** sites the phone may open to sign the computer in; any other address is ignored */
    val signInHosts: List<String> = emptyList(),
    /** a computer from before it was added can't link it, and says so by leaving it out */
    val addedLater: Boolean = false,
    /** one line that tells it apart from its relatives */
    val about: String? = null,
    /** its name where the family is clear or there is little room */
    val short: String = name,
    /** built from the vendor's documentation, but nobody has used it with a real account yet */
    val untested: Boolean = false,
    /** of a family: the separate products in it, each set up on its own */
    val members: List<Vendor> = emptyList(),
) {
    /** Follows from what the setup screens offer, so the two can't disagree. */
    val ways: List<Way>
        get() = buildList {
            if (plans != null) add(Way.PLAN)
            when (style) {
                ApiStyle.OPENAI_COMPAT, ApiStyle.ANTHROPIC -> add(if (freeKey) Way.FREE_KEY else Way.KEY)
                ApiStyle.COMPUTER -> add(Way.COMPUTER)
                ApiStyle.FAMILY -> members.flatMap { it.ways }.distinct().forEach(::add)
                ApiStyle.SUBSCRIPTION_ONLY, ApiStyle.SOON -> {}
            }
        }
}

object Vendors {
    val claude = Vendor(
        "claude", "Claude", ApiStyle.ANTHROPIC,
        baseUrl = "https://api.anthropic.com/v1",
        keyUrl = "https://console.anthropic.com/settings/keys",
        keySteps = listOf("Sign in to the Claude Console (API billing is separate from a Claude.ai plan).", "Tap Create Key, name it OpenComs, copy it.", "Come back and paste it below."),
        keyPrefix = "sk-ant-",
        preferModels = listOf("sonnet", "haiku", "opus"),
        chooseModels = Regex("^claude-"),
        plans = "Pro, Max or Team",
        alsoKnownAs = listOf("claude-code"),
        app = "com.anthropic.claude",
        planUsageUrl = "https://claude.ai/settings/usage",
        keyUsageUrl = "https://console.anthropic.com/settings/usage",
    )
    val chatgpt = Vendor(
        "chatgpt", "ChatGPT", ApiStyle.OPENAI_COMPAT,
        baseUrl = "https://api.openai.com/v1",
        keyUrl = "https://platform.openai.com/api-keys",
        keySteps = listOf("Sign in to the OpenAI platform (API billing is separate from ChatGPT Plus).", "Tap Create new secret key, copy it.", "Come back and paste it below."),
        keyPrefix = "sk-",
        preferModels = listOf("-sol", "gpt-5-mini", "gpt-5", "gpt-4.1-mini", "gpt-4o-mini", "gpt-4o"),
        // without dated copies, and those that don't answer chats
        chooseModels = Regex("^gpt-(?!.*(instruct|-pro|\\d{4}-\\d\\d-\\d\\d$)).*"),
        plans = "Any plan", // Plus and Pro by signing in, the others through Codex
        alsoKnownAs = listOf("codex", "openai"),
        app = "com.openai.chatgpt",
        planUsageUrl = "https://chatgpt.com/settings/usage",
        signInHosts = listOf("auth.openai.com"), // when the computer uses Codex
        keyUsageUrl = "https://platform.openai.com/usage",
    )
    val gemini = Vendor(
        "gemini", "Gemini", ApiStyle.OPENAI_COMPAT,
        baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        keyUrl = "https://aistudio.google.com/apikey",
        keySteps = listOf("Sign in to Google AI Studio with your Google account (free tier available).", "Tap Create API key, copy it.", "Come back and paste it below."),
        preferModels = listOf("flash", "pro"),
        chooseModels = Regex("^gemini-"),
        avoidModels = listOf("embed", "tts", "audio", "image", "live", "lite", "thinking", "exp", "aqa", "imagen", "veo", "learnlm", "gemma"),
        plans = "Google AI Pro, Ultra or free",
        planNote = "With your plan, Google may use what you send, unless you turn that off in its settings.",
        addedLater = true,
        freeKey = true,
        alsoKnownAs = listOf("google"),
        app = "com.google.android.apps.bard",
        keyUsageUrl = "https://aistudio.google.com/usage",
    )
    val grok = Vendor(
        "grok", "Grok", ApiStyle.OPENAI_COMPAT,
        baseUrl = "https://api.x.ai/v1",
        keyUrl = "https://console.x.ai",
        keySteps = listOf("Sign in to the xAI console.", "Open API Keys, create a key, copy it.", "Come back and paste it below."),
        keyPrefix = "xai-",
        preferModels = listOf("fast", "mini", "grok"),
        chooseModels = Regex("^grok-(?!.*(imagine|video|voice))"),
        plans = "X Subscription, SuperGrok or Cursor",
        alsoKnownAs = listOf("xai"),
        app = "ai.x.grok",
        keyUsageUrl = "https://console.x.ai",
        signInHosts = listOf("x.ai", "grok.com", "cursor.com"), // Cursor is Grok Build now
    )
    val openrouter = Vendor(
        "openrouter", "OpenRouter", ApiStyle.OPENAI_COMPAT,
        baseUrl = "https://openrouter.ai/api/v1",
        keyUrl = "https://openrouter.ai/keys",
        keySteps = listOf("Sign in to OpenRouter.", "Tap Create Key, copy it.", "Come back and paste it below."),
        keyPrefix = "sk-or-",
        defaultModel = "openrouter/auto",
        keyUsageUrl = "https://openrouter.ai/activity",
    )
    /** The paired computer itself: not an agent, but it has a page of its own. */
    val computer = Vendor("computer", "Your computer", ApiStyle.COMPUTER)
    val githubCopilot = Vendor(
        "copilot", "GitHub Copilot", ApiStyle.SUBSCRIPTION_ONLY,
        plans = "Free, Pro or Pro+",
        app = "com.github.android", // Copilot lives in the GitHub app
        planUsageUrl = COPILOT_SETTINGS,
        signInHosts = listOf("github.com"),
        about = "For code, with your GitHub account",
        short = "GitHub",
    )
    /** docs/subscriptions.md says how each of these two may be used. */
    val opencode = Vendor("opencode", "OpenCode", ApiStyle.SUBSCRIPTION_ONLY, plans = "OpenCode Go or its free models", planNote = "The makers of its free models may learn from what you send.", addedLater = true)
    val kimi = Vendor("kimi", "Kimi Code", ApiStyle.SUBSCRIPTION_ONLY, plans = "Kimi membership", signInHosts = listOf("kimi.com", "kimi.ai"), addedLater = true)
    val openclaw = Vendor("openclaw", "OpenClaw", ApiStyle.COMPUTER)
    val hermes = Vendor("hermes", "Hermes Agent", ApiStyle.COMPUTER)
    val ollama = Vendor("ollama", "Ollama", ApiStyle.COMPUTER)
    val lmStudio = Vendor("lmstudio", "LM Studio", ApiStyle.COMPUTER)
    val microsoft365 = Vendor(
        "microsoft365", "Microsoft 365 Copilot", ApiStyle.SUBSCRIPTION_ONLY,
        plans = "Work or school account with Copilot",
        noPlanNote = "It needs a work or school account with a Copilot license. Your computer can't link one yet.",
        about = "For a work or school account",
        short = "365",
        untested = true,
    )
    val copilotStudio = Vendor(
        "copilot-studio", "Copilot Studio", ApiStyle.SUBSCRIPTION_ONLY,
        plans = "Work or school account",
        noPlanNote = "First add your agent on your computer. This shows how:\nnpx opencoms link copilot-studio",
        planNote = "Microsoft bills each message to the agent's owner.",
        about = "An agent you or your company built",
        short = "Studio",
        untested = true,
    )
    val msCopilot = Vendor(
        "ms-copilot", "Personal Copilot", ApiStyle.SOON,
        noPlanNote = "Microsoft doesn't let other apps use a personal Copilot account. GitHub Copilot works, and has a free plan.",
        about = "The one in Windows and on copilot.com",
    )
    /** Four products share this name, with separate accounts. The ones that can't be connected are there to say so. */
    val copilots = Vendor("copilots", "Copilot", ApiStyle.FAMILY, members = listOf(githubCopilot, microsoft365, copilotStudio, msCopilot))

    /** Only AIs that can really be set up today (no "not available" rows). */
    val all = listOf(claude, chatgpt, gemini, grok, githubCopilot, opencode, kimi, microsoft365, copilotStudio, openrouter, openclaw, hermes, ollama, lmStudio)

    fun familyOf(id: String): Vendor? = copilots.takeIf { f -> f.members.any { it.id == id } }

    /** What to choose from: like [all], with a family as one entry. */
    val choices = all.map { familyOf(it.id) ?: it }.distinct()

    fun byId(id: String?): Vendor? = (all + listOf(computer, copilots) + copilots.members).firstOrNull { it.id == id }

    /** The company behind an agent kind a computer reports. */
    fun ofKind(kind: String): Vendor? = all.firstOrNull { it.id == kind || kind in it.alsoKnownAs }
}

@Serializable
data class Connection(
    val vendor: String,
    val apiKey: String = "",
    val model: String = "",
    /** how long the model thinks; null = the vendor's own standard, as for keys saved before there was a choice */
    val effort: String? = null,
)

/** The provider answered, but not with a reply. The message is its own reason, not yet fit to show. */
class Refused(reason: String) : java.io.IOException(reason)

/** Calls a provider directly from the phone with the user's own key. */
class DirectBackend(private val vendor: Vendor, private val conn: Connection) : AgentBackend {
    override val label = vendor.name
    override val kind = vendor.id

    override suspend fun reply(character: Character, history: List<Turn>, text: String, fromWatch: Boolean, wishes: String, screens: Boolean): String = withContext(Dispatchers.IO) {
        val system = PhoneNote.withWishes(PhoneNote.of(conn.model, screens), wishes)
        val url = vendor.baseUrl + if (vendor.style == ApiStyle.ANTHROPIC) "/messages" else "/chat/completions"
        // On a connection of its own: one kept from before may have died with the last network, and would only be waited for.
        val headers = (if (vendor.style == ApiStyle.ANTHROPIC) anthropicHeaders(conn.apiKey) else bearer(conn.apiKey)) + ("Connection" to "close")
        val turns = history.takeLast(10).map { (if (it.fromUser) "user" else "assistant") to it.text } + ("user" to PhoneNote.mark(text, fromWatch))
        suspend fun ask(effort: String?) = patiently(vendor.name) { Http.call("POST", url, headers, request(vendor, conn.model, effort, system, turns).toString()) }
        var (code, body) = ask(conn.effort)
        // Not every model can be told how long to think, and the lists don't say which.
        if (conn.effort != null && refusesEffort(code, body)) ask(null).let { code = it.first; body = it.second }
        if (code !in 200..299) {
            throw Refused("${vendor.name} returned $code: ${Http.errorMessage(body).take(300)}")
        }
        lateError(body)?.let { (late, why) -> throw Refused("${vendor.name} ${if (late == null) "failed" else "returned $late"}: ${why.take(300)}") }
        answer(vendor, body)?.takeIf { it.isNotBlank() } ?: throw Refused("${vendor.name} returned an empty reply")
    }

    companion object {
        fun bearer(key: String) = mapOf("Authorization" to "Bearer $key")
        fun anthropicHeaders(key: String) = mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01")

        /** Thinking counts toward this, so there must be room for it; the prompt keeps the answer itself short. */
        private const val MAX_TOKENS = 4096

        /** These three are what every vendor has; a model that can't is asked again without. */
        private val EFFORTS = listOf("low", "medium", "high")

        fun model(id: String, name: String = id, recommended: Boolean = false) =
            AgentModel(id, if (id == "openrouter/auto") "Picked by OpenRouter" else name, efforts = EFFORTS, recommended = true.takeIf { recommended })

        internal fun request(vendor: Vendor, model: String, effort: String?, system: String, turns: List<Pair<String, String>>): JsonObject = buildJsonObject {
            fun said(role: String, text: String) = buildJsonObject { put("role", role); put("content", text) }
            put("model", model)
            // OpenAI's newer models refuse the older name.
            put(if (vendor.id == "chatgpt") "max_completion_tokens" else "max_tokens", MAX_TOKENS)
            if (vendor.style == ApiStyle.ANTHROPIC) {
                put("system", system)
                if (effort != null) put("output_config", buildJsonObject { put("effort", effort) })
                put("messages", buildJsonArray { turns.forEach { (r, t) -> add(said(r, t)) } })
            } else {
                if (effort != null) {
                    if (vendor.id == "openrouter") put("reasoning", buildJsonObject { put("effort", effort) }) else put("reasoning_effort", effort)
                }
                put("messages", buildJsonArray { add(said("system", system)); turns.forEach { (r, t) -> add(said(r, t)) } })
            }
        }

        internal fun refusesEffort(code: Int, body: String): Boolean =
            (code == 400 || code == 422) && Regex("effort|reasoning|thinking", RegexOption.IGNORE_CASE).containsMatchIn(Http.errorMessage(body))

        /** OpenRouter answers 200 even if something goes wrong while the model writes, maybe with half an answer. The real code, if there is one, and the reason. */
        internal fun lateError(body: String): Pair<Int?, String>? {
            val json = Protocol.json.parseToJsonElement(body).jsonObject
            val at = listOf(json, (json["choices"] as? JsonArray)?.firstOrNull() as? JsonObject).firstOrNull { it?.get("error") is JsonObject } ?: return null
            val code = ((at["error"] as JsonObject)["code"] as? JsonPrimitive)?.intOrNull
            return code to Http.errorMessage(at.toString())
        }

        private val PAUSES = listOf(1_000L, 2_000L, 4_000L)
        /** After this long it isn't a hiccup, and the model may have been at work. */
        private const val HICCUP_MS = 20_000L

        /** The first try can fail while the phone wakes up or changes its network. Not for one that was reached and is only slow. */
        internal suspend fun <T> patiently(name: String, pauses: List<Long> = PAUSES, call: () -> T): T {
            val until = System.nanoTime() + HICCUP_MS * 1_000_000
            var brokeOff = false
            for (pause in pauses) {
                try {
                    return call()
                } catch (e: java.io.IOException) {
                    val sent = !PhoneNet.neverArrived(e)
                    // The model may have answered already, and that costs, so only once more.
                    if (e is java.net.SocketTimeoutException || System.nanoTime() > until || (sent && brokeOff)) throw e
                    brokeOff = brokeOff || sent
                    Log.w(Hub.TAG, "$name: ${PhoneNet.said(e)}, trying again in $pause ms")
                }
                delay(pause)
            }
            return call()
        }

        /** Claude may put its thinking before the words. */
        internal fun answer(vendor: Vendor, body: String): String? {
            val json = Protocol.json.parseToJsonElement(body).jsonObject
            return when (vendor.style) {
                ApiStyle.ANTHROPIC -> json["content"]?.jsonArray?.map { it.jsonObject }
                    ?.filter { it["type"]?.jsonPrimitive?.contentOrNull == "text" }?.joinToString("") { it["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
                else -> json["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
            }
        }

        /** What this key can use, newest first. Empty when there is nothing to choose. */
        suspend fun models(vendor: Vendor, key: String): Result<List<AgentModel>> = withContext(Dispatchers.IO) {
            runCatching {
                if (vendor.chooseModels == null) return@runCatching emptyList()
                val (code, body) = Http.call("GET", "${vendor.baseUrl}/models", if (vendor.style == ApiStyle.ANTHROPIC) anthropicHeaders(key) else bearer(key), null)
                if (code !in 200..299) error("${vendor.name} returned $code")
                choices(vendor, body)
            }
        }

        internal fun choices(vendor: Vendor, body: String): List<AgentModel> {
            val best = pickModel(vendor, body)
            val names = Protocol.json.parseToJsonElement(body).jsonObject["data"]?.jsonArray.orEmpty().map { it.jsonObject }
                .associate { it["id"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/") to it["display_name"]?.jsonPrimitive?.contentOrNull }
            return chatModels(vendor, body).filter { vendor.chooseModels?.containsMatchIn(it.first) == true }
                .sortedWith(NEWEST).map { (id, _) -> model(id, names[id]?.takeIf { it.isNotBlank() } ?: id, id == best) }
        }

        /** by created time, then by id (version numbers sort high) */
        private val NEWEST = compareByDescending<Pair<String, Long>> { it.second }.thenByDescending { it.first }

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

        private fun chatModels(vendor: Vendor, body: String): List<Pair<String, Long>> {
            val data = Protocol.json.parseToJsonElement(body).jsonObject["data"]?.jsonArray ?: return emptyList()
            return data.mapNotNull { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/") ?: return@mapNotNull null
                val created = o["created"]?.jsonPrimitive?.longOrNull ?: 0L
                id to created
            }.filter { (id, _) -> vendor.avoidModels.none { id.contains(it, ignoreCase = true) } }
        }

        fun pickModel(vendor: Vendor, body: String): String? {
            val models = chatModels(vendor, body)
            for (pref in vendor.preferModels) {
                val hits = models.filter { it.first.contains(pref, ignoreCase = true) }
                if (hits.isNotEmpty()) return hits.sortedWith(NEWEST).first().first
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
