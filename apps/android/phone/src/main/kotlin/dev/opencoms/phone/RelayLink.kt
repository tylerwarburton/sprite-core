package dev.opencoms.phone

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.X1
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.HttpURLConnection
import java.net.URL

/** Parsed `opencoms://pair?r=&p=&c=&k=&e=` link (packages/relay/README.md). */
data class PairingLink(val relayUrl: String, val pair: String, val code: String, val bridgePub: String?, val secure: Boolean) {
    companion object {
        fun parse(text: String): PairingLink {
            val u = Uri.parse(text.trim())
            require(u.scheme == "opencoms" && u.host == "pair") { "That isn't an opencoms://pair link" }
            val r = u.getQueryParameter("r") ?: error("link is missing r")
            val p = u.getQueryParameter("p") ?: error("link is missing p")
            val c = u.getQueryParameter("c") ?: error("link is missing c")
            return PairingLink(r.trimEnd('/'), p, c, u.getQueryParameter("k"), u.getQueryParameter("e") != "0")
        }
    }
}

enum class RelayState { UNPAIRED, CONNECTING, ONLINE, OFFLINE }

/**
 * Phone side of the relay: claim a pairing, then long-poll the mailbox and ack.
 * e=0 (LAN) pairings are plaintext; hosted pairings (e=1) use E2E suite x1.
 */
class RelayLink(context: Context, private val scope: CoroutineScope, private val onEnvelope: (Envelope) -> Unit) {
    private val prefs = context.getSharedPreferences("opencoms_relay", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(if (prefs.contains(K_TOKEN)) RelayState.CONNECTING else RelayState.UNPAIRED)
    val state: StateFlow<RelayState> = _state.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    val relayUrl: String? get() = prefs.getString(K_URL, null)
    val pair: String? get() = prefs.getString(K_PAIR, null)
    private val token: String? get() = prefs.getString(K_TOKEN, null)

    private var poller: Job? = null

    /** E2E (suite x1) for hosted relays; e=0 LAN pairings stay plaintext. */
    val secure: Boolean get() = prefs.getBoolean(K_SECURE, false)
    private val myPriv: String? get() = prefs.getString(K_PRIV, null)
    @Volatile private var cachedKey: ByteArray? = null
    private fun key(): ByteArray? {
        if (!secure) return null
        cachedKey?.let { return it }
        val priv = myPriv ?: return null
        val peer = prefs.getString(K_PEER, null) ?: return null
        return X1.deriveKey(priv, peer, pair ?: return null).also { cachedKey = it }
    }

    @Serializable
    private data class ClaimResp(val deviceToken: String? = null, val error: String? = null)

    @Serializable
    private data class PollResp(val envelopes: List<kotlinx.serialization.json.JsonElement> = emptyList())

    fun start() {
        if (token == null || poller?.isActive == true) return
        poller = scope.launch(Dispatchers.IO) { pollLoop() }
    }

    suspend fun claim(link: PairingLink): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val keys = if (link.secure) X1.generateKeyPair() else null
            if (link.secure && link.bridgePub.isNullOrBlank()) error("This pairing code is missing the computer's key (k=). Show a new QR.")
            val body = buildJsonObject {
                put("code", link.code)
                put("deviceName", "${Build.MANUFACTURER} ${Build.MODEL}")
                if (keys != null) put("devicePub", keys.pub)
            }.toString()
            val (code, text) = try {
                http("POST", "${link.relayUrl}/v0/pairs/${link.pair}/claim", body, auth = null)
            } catch (e: java.io.IOException) {
                Log.w(TAG, "claim failed", e)
                error(unreachable(link.relayUrl, e))
            }
            val resp = runCatching { Protocol.json.decodeFromString(ClaimResp.serializer(), text) }.getOrNull()
            val tok = resp?.deviceToken
            if (code !in 200..299 || tok == null) error(resp?.error ?: "pairing failed (HTTP $code)")
            prefs.edit().clear().putString(K_URL, link.relayUrl).putString(K_PAIR, link.pair).putString(K_TOKEN, tok)
                .putBoolean(K_SECURE, link.secure).putString(K_PRIV, keys?.priv).putString(K_PEER, link.bridgePub).commit()
            cachedKey = null
            _error.value = null
            _state.value = RelayState.CONNECTING
            poller?.cancel()
            poller = scope.launch(Dispatchers.IO) { pollLoop() }
        }
    }

    /** Plain-words reason the phone couldn't reach the computer. */
    private fun unreachable(url: String, e: Exception): String {
        val host = runCatching { URL(url).let { "${it.host}:${it.port}" } }.getOrDefault(url)
        val lan = Regex("^http://(10\\.|192\\.168\\.|172\\.)").containsMatchIn(url)
        return when {
            !lan -> "Can't reach $host (${e.javaClass.simpleName}). Is the command still running?"
            e is java.net.SocketTimeoutException || e is java.net.NoRouteToHostException ->
                "Can't reach your computer at $host. Put both on the same Wi-Fi, and on Windows allow Node.js through the firewall (Private networks)."
            e is java.net.ConnectException ->
                "Your computer at $host refused the connection. Is the command still running? If it shows a different address, scan the new code."
            else -> "Can't reach your computer at $host: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    fun unpair() {
        poller?.cancel()
        prefs.edit().clear().apply()
        _state.value = RelayState.UNPAIRED
    }

    suspend fun send(env: Envelope): Boolean = withContext(Dispatchers.IO) {
        val url = relayUrl ?: return@withContext false
        val p = pair ?: return@withContext false
        try {
            val wire = if (secure) X1.seal(key() ?: error("no E2E key; pair again"), env) else env
            val (code, text) = http("POST", "$url/v0/pairs/$p/envelopes", wire.encode(), token)
            if (code !in 200..299) Log.w(TAG, "relay refused ${env.type}: $code $text")
            code in 200..299
        } catch (e: Exception) {
            Log.w(TAG, "relay send failed", e)
            _state.value = RelayState.OFFLINE
            false
        }
    }

    private suspend fun pollLoop() {
        var backoff = 1000L
        while (scope.isActive) {
            val url = relayUrl ?: return
            val p = pair ?: return
            try {
                val (code, text) = http("GET", "$url/v0/pairs/$p/envelopes?wait=25", null, token, readTimeoutMs = 40_000)
                if (code == 401 || code == 403 || code == 404) {
                    _error.value = "The relay forgot this phone (HTTP $code). Pair again."
                    _state.value = RelayState.OFFLINE
                    delay(15_000)
                    continue
                }
                if (code !in 200..299) error("HTTP $code")
                _state.value = RelayState.ONLINE
                backoff = 1000L
                val raw = Protocol.json.decodeFromString(PollResp.serializer(), text).envelopes
                val ids = mutableListOf<String>()
                for (el in raw) {
                    val raw1 = runCatching { Protocol.json.decodeFromJsonElement(Envelope.serializer(), el) }.getOrNull() ?: continue
                    ids += raw1.id
                    val env = try {
                        X1.open(raw1, key(), myPriv)
                    } catch (e: Exception) {
                        Log.w(TAG, "dropping ${raw1.type} ${raw1.id}: ${e.message}")
                        continue
                    }
                    if (secure && !raw1.isEncrypted && !env.type.startsWith("pair.") && env.from != "mcp" && env.from != "relay") {
                        Log.w(TAG, "refusing plaintext ${env.type} on an encrypted pairing")
                        continue
                    }
                    try {
                        onEnvelope(env)
                    } catch (e: Exception) {
                        Log.w(TAG, "handler failed for ${env.type}", e)
                    }
                }
                if (ids.isNotEmpty()) {
                    val ack = buildJsonObject { putJsonArray("ids") { ids.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } } }
                    http("POST", "$url/v0/pairs/$p/ack", ack.toString(), token)
                }
            } catch (e: Exception) {
                if (!scope.isActive) return
                Log.i(TAG, "poll failed: ${e.message}")
                _state.value = RelayState.OFFLINE
                _error.value = "Can't reach ${relayUrl}. Is the bridge running and on the same Wi-Fi?"
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(30_000)
            }
        }
    }

    private fun http(method: String, url: String, body: String?, auth: String?, readTimeoutMs: Int = 20_000): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json")
            if (auth != null) setRequestProperty("Authorization", "Bearer $auth")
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

    companion object {
        private const val TAG = "OpenComsRelay"
        private const val K_URL = "url"
        private const val K_PAIR = "pair"
        private const val K_TOKEN = "token"
        private const val K_SECURE = "secure"
        private const val K_PRIV = "priv"
        private const val K_PEER = "peer"
    }
}
