package dev.opencoms.phone

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import dev.opencoms.ui.Log
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.PairAcceptBody
import dev.opencoms.protocol.Problem
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Types
import dev.opencoms.protocol.X1
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.net.URL

/** Parsed `opencoms://pair?r=&p=&c=&k=&e=&s=` link (packages/relay/README.md). [secret] is for the computer only: never send it. */
data class PairingLink(val relayUrl: String, val pair: String, val code: String, val bridgePub: String?, val secure: Boolean, val secret: String? = null) {
    companion object {
        fun parse(text: String): PairingLink {
            val u = Uri.parse(text.trim())
            require(u.scheme == "opencoms" && u.host == "pair") { "That isn't an opencoms://pair link" }
            val r = u.getQueryParameter("r") ?: error("link is missing r")
            val p = u.getQueryParameter("p") ?: error("link is missing p")
            val c = u.getQueryParameter("c") ?: error("link is missing c")
            return PairingLink(r.trimEnd('/'), p, c, u.getQueryParameter("k"), u.getQueryParameter("e") != "0", u.getQueryParameter("s"))
        }
    }
}

/** Google Play is told that everything is encrypted on its way, so its build takes no other pairing. Null when [link] is fine. */
internal fun refusal(link: PairingLink, play: Boolean = BuildConfig.PLAY): String? =
    if (!play || link.secure && link.relayUrl.startsWith("https://")) null
    else "This app needs an encrypted connection. On the computer, run ${Problems.command()} without --local or --no-e2e. Then scan the new code."

/** The relay answered, but can't work. Not the person's internet, and not their computer. [until]: when it works again, if known. */
data class RelayTrouble(val full: Boolean, val until: Long? = null) {
    companion object {
        /** Null when [code] and [body] are about something else. */
        fun of(code: Int, body: String, now: Long = System.currentTimeMillis()): RelayTrouble? {
            val said = runCatching { Protocol.json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            fun word(k: String) = runCatching { said?.get(k)?.jsonPrimitive?.content }.getOrNull()
            return when {
                word("reason") == "full" -> RelayTrouble(true, word("until")?.toLongOrNull()?.takeIf { it > now })
                // Cloudflare's own page, before the relay is even asked: the day's requests are used up. They count from midnight UTC.
                code == 429 && "1027" in body -> RelayTrouble(true, (now / DAY_MS + 1) * DAY_MS)
                code >= 500 -> RelayTrouble(false)
                else -> null
            }
        }

        private const val DAY_MS = 24 * 60 * 60_000L
    }
}

enum class RelayState { UNPAIRED, CONNECTING, ONLINE, OFFLINE }

/**
 * Phone side of the relay: claim a pairing, then long-poll the mailbox and ack.
 * e=0 (LAN) pairings are plaintext; hosted pairings (e=1) use E2E suite x1.
 */
class RelayLink(private val context: Context, private val scope: CoroutineScope, private val onEnvelope: (Envelope) -> Unit) {
    private val prefs = context.getSharedPreferences("opencoms_relay", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(if (prefs.contains(K_TOKEN)) RelayState.CONNECTING else RelayState.UNPAIRED)
    val state: StateFlow<RelayState> = _state.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Set while the relay itself is the reason that nothing works. */
    private val _trouble = MutableStateFlow<Problem?>(null)
    val trouble: StateFlow<Problem?> = _trouble.asStateFlow()

    private fun blame(t: RelayTrouble): Problem {
        val p = if (!t.full) Problems.RELAY_DOWN else Problems.relayFull(t.until?.let { android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it)) })
        _trouble.value = p
        _error.value = p.line
        return p
    }

    /** At a relay on the person's own computer, a failure without a reason is the computer's. */
    private fun troubleAt(url: String, code: Int, body: String) = RelayTrouble.of(code, body)?.takeIf { it.full || url.startsWith("https://") }

    val relayUrl: String? get() = prefs.getString(K_URL, null)
    val pair: String? get() = prefs.getString(K_PAIR, null)
    private val token: String? get() = Secrets.unwrap(prefs.getString(K_TOKEN, null))

    private var poller: Job? = null

    /** E2E (suite x1) for hosted relays; e=0 LAN pairings stay plaintext. */
    val secure: Boolean get() = prefs.getBoolean(K_SECURE, false)
    private val myPriv: String? get() = Secrets.unwrap(prefs.getString(K_PRIV, null))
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
            refusal(link)?.let { error(it) }
            val keys = if (link.secure) X1.generateKeyPair() else null
            if (link.secure && link.bridgePub.isNullOrBlank()) error("This code isn't complete. Type qr on the computer and scan the new one.")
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
            if (code !in 200..299 || tok == null) {
                val t = troubleAt(link.relayUrl, code, text)
                error(if (t?.full == true) blame(t).line else refusedPairing(code))
            }
            if (keys != null && link.secret != null) prove(link, keys, tok)
            rememberLeaving(joined = link.pair)
            prefs.edit().clear().putString(K_URL, link.relayUrl).putString(K_PAIR, link.pair).putString(K_TOKEN, Secrets.wrap(tok))
                .putBoolean(K_SECURE, link.secure).putString(K_PRIV, Secrets.wrap(keys?.priv)).putString(K_PEER, link.bridgePub).commit()
            cachedKey = null
            unconfirmed.clear()
            _error.value = null
            _trouble.value = null
            _state.value = RelayState.CONNECTING
            poller?.cancel()
            poller = scope.launch(Dispatchers.IO) { pollLoop() }
            sendPushAddress()
            sayGoodbye()
        }
    }

    /** Where Google delivers a wake-up for this phone. Null until Google gives one, or when this build has no push. */
    @Volatile var pushAddress: String? = null
        set(value) {
            field = value
            sendPushAddress()
        }

    private val pushLock = Mutex()

    /** Tell the relay the push address, once for each pairing and address. */
    private fun sendPushAddress() {
        if (pushAddress == null) return
        scope.launch(Dispatchers.IO) {
            // One at a time: a new address and a new connection can both ask at the same moment.
            pushLock.withLock {
                val address = pushAddress ?: return@launch
                val url = relayUrl ?: return@launch
                val p = pair ?: return@launch
                val known = "$p $address"
                if (prefs.getString(K_PUSH, null) == known) return@launch
                val body = buildJsonObject { put("token", address) }.toString()
                val code = runCatching { http("POST", "$url/v0/pairs/$p/push-token", body, token).first }.getOrDefault(0)
                // Otherwise the next connection tries again.
                if (code in 200..299 && pair == p) prefs.edit().putString(K_PUSH, known).apply()
            }
        }
    }

    /** ids of the latest messages that arrived */
    private val arrived = MutableStateFlow<List<String>>(emptyList())

    /** A push said that message [id] waits at the relay: connect, and return once it is here. False if it didn't come in time. */
    suspend fun fetch(id: String?, withinMs: Long = FETCH_MS): Boolean {
        nudge()
        return withTimeoutOrNull(withinMs) { arrived.first { id != null && id in it } } != null
    }

    /** Show the computer that this phone's key belongs to whoever read its QR. Older bridges don't ask for it (no `s`). */
    private suspend fun prove(link: PairingLink, keys: X1.KeyPair, token: String) {
        val proof = X1.pairProof(link.secret!!, link.pair, link.bridgePub!!, keys.pub)
        val env = Envelope.make(Types.PAIR_ACCEPT, PairAcceptBody(keys.pub, proof), from = Senders.PHONE, pair = link.pair).encode()
        repeat(3) { attempt ->
            val code = runCatching { http("POST", "${link.relayUrl}/v0/pairs/${link.pair}/envelopes", env, token).first }.getOrDefault(0)
            if (code in 200..299) return
            delay(500L * (attempt + 1))
        }
        error("The connection dropped while pairing. Type qr on the computer and scan the new code.")
    }

    /** The relay's own words are for programmers. */
    private fun refusedPairing(code: Int) = when (code) {
        403, 404 -> "This code was already used or ran out. Type qr on the computer and scan the new one."
        in 500..599 -> "Pairing isn't working right now. Try again in a few minutes."
        else -> "Pairing didn't work. Type qr on the computer and scan the new code."
    }

    /** Plain-words reason the phone couldn't reach the computer. */
    private fun unreachable(url: String, e: Exception): String {
        val host = runCatching { URL(url).let { "${it.host}:${it.port}" } }.getOrDefault(url)
        val lan = Regex("^http://(10\\.|192\\.168\\.|172\\.)").containsMatchIn(url)
        return when {
            !lan -> "Can't connect. Check your phone's internet, then try again."
            e is java.net.SocketTimeoutException || e is java.net.NoRouteToHostException ->
                "Can't reach your computer at $host. Put both on the same Wi-Fi, and on Windows allow Node.js through the firewall (Private networks)."
            e is java.net.ConnectException ->
                "Your computer at $host refused the connection. Is the command still running? If it shows a different address, scan the new code."
            else -> "Can't reach your computer at $host. Put both on the same Wi-Fi, then try again."
        }
    }

    fun unpair() {
        poller?.cancel()
        ws?.cancel()
        unconfirmed.clear()
        rememberLeaving()
        prefs.edit().clear().apply()
        _trouble.value = null
        _state.value = RelayState.UNPAIRED
        sayGoodbye()
    }

    /** A pairing this phone left. Its relay still knows the phone until it hears so. [token] is wrapped. */
    @Serializable
    private data class Left(val url: String, val pair: String, val token: String, val push: String? = null)

    private val leftPrefs = context.getSharedPreferences("opencoms_relay_left", Context.MODE_PRIVATE)

    @get:Synchronized @set:Synchronized
    private var left: List<Left>
        get() = leftPrefs.getString(K_LEFT, null)?.let { runCatching { Protocol.json.decodeFromString(ListSerializer(Left.serializer()), it) }.getOrNull() }.orEmpty()
        set(value) = leftPrefs.edit().putString(K_LEFT, Protocol.json.encodeToString(ListSerializer(Left.serializer()), value)).apply()

    /** [joined] = the pairing that comes instead. In the same one, the push address is still in use. */
    private fun rememberLeaving(joined: String? = null) {
        val p = pair ?: return
        val old = Left(relayUrl ?: return, p, prefs.getString(K_TOKEN, null) ?: return, pushAddress.takeIf { joined != p })
        synchronized(this) { left = (left + old).takeLast(5) }
    }

    private val goodbyeLock = Mutex()

    /** Asks each relay this phone left to forget it. What fails is tried again later. */
    private fun sayGoodbye() {
        if (left.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            goodbyeLock.withLock {
                for (old in left) {
                    val tok = Secrets.unwrap(old.token)
                    val body = buildJsonObject { old.push?.let { put("pushToken", it) } }.toString()
                    val gone = tok == null || runCatching {
                        val (code, text) = http("POST", currentAddress("${old.url}/v0/pairs/${old.pair}/leave"), body, tok)
                        // An older relay doesn't know "leave" yet, which isn't the same as not knowing the pairing.
                        code in 200..299 || code == 401 || code == 404 && "unknown pairing" in text
                    }.getOrDefault(false)
                    if (gone) synchronized(this@RelayLink) { left = left - old }
                }
            }
        }
    }

    @Serializable
    private data class AddressResp(val mcpUrl: String)

    /** The address with which agents that run elsewhere can write to this person. [renew] replaces it, and the old one stops working. */
    suspend fun agentAddress(renew: Boolean = false): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val url = relayUrl ?: error("Connect your computer first.")
            val (code, text) = try {
                http(if (renew) "POST" else "GET", "$url/v0/pairs/$pair/mcp-url", if (renew) "{}" else null, token)
            } catch (e: java.io.IOException) {
                error("Can't connect. Check your phone's internet, then try again.")
            }
            if (code == 404) error("Your phone can't show it yet. On your computer, run npx opencoms mcp-url (Windows: npx.cmd).") // an older relay
            if (code !in 200..299) error("That didn't work. Try again in a few minutes.")
            currentAddress(Protocol.json.decodeFromString(AddressResp.serializer(), text).mcpUrl)
        }
    }

    /** Agents that sign in without a key. Null from a relay that can't do that yet. */
    suspend fun signIns(): Result<SignInList?> = signIns(null)
    /** [number]: what the person's browser shows; null: don't let it in. A wrong one fails with [WrongNumber]. */
    suspend fun answerSignIn(id: String, number: String?): Result<SignInList?> = signIns(buildJsonObject { put("id", id); put("allow", number != null); number?.let { put("number", it) } }.toString())
    suspend fun removeSignIn(id: String): Result<SignInList?> = signIns(buildJsonObject { put("id", id); put("remove", true) }.toString())

    private suspend fun signIns(body: String?): Result<SignInList?> = withContext(Dispatchers.IO) {
        runCatching {
            val (code, text) = http(if (body == null) "GET" else "POST", "${relayUrl!!}/v0/pairs/${pair!!}/sign-ins", body, token)
            if (code == 404 && body == null) return@runCatching null
            if (code == 403) throw WrongNumber()
            if (code !in 200..299) error("the relay said $code")
            Protocol.json.decodeFromString(SignInList.serializer(), text).let { it.copy(url = currentAddress(it.url)) }
        }
    }

    /** An agent asks to be let in: see [signIns]. */
    @Volatile var onSignIn: () -> Unit = {}

    @Serializable
    private data class PairResp(val pair: String? = null, val bridgeOnline: Boolean? = null)

    /** Is the computer connected to the relay? Null when nobody could say. */
    suspend fun computerThere(): Boolean? = withContext(Dispatchers.IO) {
        runCatching {
            val (code, text) = http("GET", "$relayUrl/v0/pairs/${pair!!}", null, token)
            if (code in 200..299) Protocol.json.decodeFromString(PairResp.serializer(), text).bridgeOnline else null
        }.getOrNull()
    }

    /** A failure here doesn't change [state]: this one request may have hit a gap while the connection itself is fine. */
    suspend fun send(env: Envelope): Boolean = withContext(Dispatchers.IO) {
        val url = relayUrl ?: return@withContext false
        val p = pair ?: return@withContext false
        try {
            // A connector agent picks its messages up at the relay, which has to read them for that (packages/relay/README.md).
            val wire = if (secure && !Hub.isConnector(env.agent)) X1.seal(key() ?: error("no E2E key; pair again"), env) else env
            val text = wire.encode()
            ws?.let {
                // Noted first: the relay's answer can come back before send() returns.
                unconfirmed[env.id] = Sent(it, text, SystemClock.elapsedRealtime())
                if (it.send(text)) {
                    confirm(env.id, it)
                    return@withContext true
                }
                unconfirmed.remove(env.id)
            }
            val (code, answer) = http("POST", "$url/v0/pairs/$p/envelopes", text, token)
            if (code !in 200..299) {
                Log.w(TAG, "relay refused ${env.type}: $code $answer")
                troubleAt(url, code, answer)?.let(::blame)
            }
            code in 200..299
        } catch (e: Exception) {
            Log.w(TAG, "relay send failed", e)
            false
        }
    }

    private class Sent(val socket: WebSocket, val text: String, val at: Long)

    /** Sent, but the relay hasn't said it has them. A dead socket swallows messages without an error. */
    private val unconfirmed = ConcurrentHashMap<String, Sent>()

    /** The relay says at once that it has a message. If it says nothing at all, the socket is dead, and the next one brings the message. */
    private fun confirm(id: String, socket: WebSocket) {
        val before = heard.get()
        scope.launch {
            delay(CONFIRM_MS)
            // Still on its way out: slow, not dead.
            if (unconfirmed[id]?.socket !== socket || heard.get() != before || socket.queueSize() > 0) return@launch
            Timing.event("socket dead")
            socket.cancel()
        }
    }

    /** Send again what an earlier socket may have lost. The computer drops a repeated id. */
    private fun resend(socket: WebSocket) {
        val now = SystemClock.elapsedRealtime()
        for ((id, sent) in unconfirmed.entries.sortedBy { it.value.at }) {
            if (now - sent.at > RESEND_MS) unconfirmed.remove(id)
            else if (sent.socket !== socket && socket.send(sent.text)) unconfirmed[id] = Sent(socket, sent.text, sent.at)
        }
    }

    /** The relay's former address and its own one now. Tests put theirs here. */
    internal var addresses = FORMER_RELAY to PROJECT_RELAY

    /** It is the same relay, so nobody pairs again. Only once it answers there and knows this pairing; until then, each new connection asks again. */
    private fun move() {
        val (former, now) = addresses
        val p = pair ?: return
        if (relayUrl != former) return
        val known = runCatching {
            val (code, text) = http("GET", "$now/v0/pairs/$p", null, token, readTimeoutMs = 6_000)
            code in 200..299 && Protocol.json.decodeFromString(PairResp.serializer(), text).pair == p
        }.getOrDefault(false)
        if (!known || pair != p) return
        prefs.edit().putString(K_URL, now).apply()
        Log.i(TAG, "moved to the relay's own address")
    }

    @Volatile private var wsFails = 0

    /**
     * WebSocket first (it hibernates for free on the hosted relay); HTTP long-poll
     * as the fallback when the socket can't be opened, retrying the socket now and then.
     */
    private suspend fun pollLoop() {
        var backoff = 1000L
        wsFails = 0
        var polls = 0
        while (scope.isActive) {
            move()
            val url = relayUrl ?: return
            val p = pair ?: return
            if (wsFails < 2) {
                val r = runSocket(url)
                when (r) {
                    SocketEnd.FORGOTTEN -> {
                        _error.value = UNPAIRED_THERE
                        _state.value = RelayState.OFFLINE
                        pause(15_000)
                    }
                    SocketEnd.FULL -> {
                        _state.value = RelayState.OFFLINE
                        wake.tryReceive() // from before this answer
                        // Everyone's phone asking again and again would keep it full.
                        pause((FULL_MS * (0.75 + Math.random() / 2)).toLong())
                    }
                    SocketEnd.DROPPED -> {
                        // It was working: reconnect right away (backoff only grows while it keeps failing to open).
                        wsFails = 0
                        backoff = 1000L
                        _state.value = RelayState.OFFLINE
                        Timing.event("socket dropped")
                        pause(300)
                    }
                    SocketEnd.NEVER_OPENED -> {
                        wsFails++
                        pause(backoff)
                        backoff = (backoff * 2).coerceAtMost(15_000)
                    }
                    else -> {}
                }
                continue
            }
            if (++polls >= 20) {
                polls = 0
                wsFails = 0
            }
            try {
                // The first answer says we're connected, so don't let the relay hold it back for new mail.
                val wait = if (_state.value == RelayState.ONLINE) 25 else 0
                val (code, text) = http("GET", "$url/v0/pairs/$p/envelopes?wait=$wait", null, token, readTimeoutMs = 40_000)
                if (code == 401 || code == 403 || code == 404) {
                    _error.value = UNPAIRED_THERE
                    _state.value = RelayState.OFFLINE
                    delay(15_000)
                    continue
                }
                val t = troubleAt(url, code, text)
                if (t != null) {
                    blame(t)
                    _state.value = RelayState.OFFLINE
                    pause(if (t.full) FULL_MS else backoff)
                    backoff = (backoff * 2).coerceAtMost(30_000)
                    continue
                }
                if (code !in 200..299) error("HTTP $code")
                _trouble.value = null
                _state.value = RelayState.ONLINE
                backoff = 1000L
                val ids = Protocol.json.decodeFromString(PollResp.serializer(), text).envelopes.mapNotNull { handleRaw(it) }
                if (ids.isNotEmpty()) http("POST", "$url/v0/pairs/$p/ack", ackJson(ids), token)
            } catch (e: Exception) {
                if (!scope.isActive) return
                Log.i(TAG, "poll failed: ${e.message}")
                _state.value = RelayState.OFFLINE
                _trouble.value = null
                _error.value = if (url.startsWith("https://")) "Can't connect. Check your phone's internet." else "Can't reach your computer. Is OpenComs running there?"
                pause(backoff)
                backoff = (backoff * 2).coerceAtMost(30_000)
            }
        }
    }

    private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    /** Wait, but wake early when the app comes to the front or the network changes. */
    private suspend fun pause(ms: Long) {
        kotlinx.coroutines.withTimeoutOrNull(ms) { wake.receive() }
    }

    /** App foregrounded or network back: reconnect now if we're waiting, and check that an open connection still works. */
    fun nudge() {
        wsFails = 0
        wake.trySend(Unit)
        checkSocket()
        sayGoodbye()
        if (token != null && poller?.isActive != true) start()
    }

    private var checking: Job? = null

    /** While the app sleeps, its connection can die without a word. Ask the relay for an answer; without one, start over. */
    private fun checkSocket() {
        val socket = ws ?: return
        if (_state.value != RelayState.ONLINE || checking?.isActive == true) return
        val before = heard.get()
        if (!socket.send("""{"ctl":"ping"}""")) return
        checking = scope.launch {
            delay(PONG_MS)
            if (ws === socket && heard.get() == before) {
                Timing.event("socket dead")
                socket.cancel()
            }
        }
    }

    init {
        runCatching {
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    Log.i(TAG, "network: there")
                    nudge()
                }

                override fun onLost(network: android.net.Network) = Log.i(TAG, "network: lost")
            })
        }.onFailure { Log.w(TAG, "no network callback", it) }
    }

    private enum class SocketEnd { NEVER_OPENED, DROPPED, FORGOTTEN, FULL }

    private val ok by lazy {
        OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS)
            .connectTimeout(10, TimeUnit.SECONDS).build()
    }
    @Volatile private var ws: WebSocket? = null
    /** frames received, to tell a live socket from a dead one */
    private val heard = AtomicLong()

    /** Runs one WebSocket session until it ends; frames are envelopes, acked with {"ctl":"ack"}. */
    private suspend fun runSocket(url: String): SocketEnd {
        val tok = token ?: return SocketEnd.FORGOTTEN
        val done = CompletableDeferred<SocketEnd>()
        var opened = false
        val wsUrl = url.replaceFirst(Regex("^http"), "ws") + "/v0/ws?token=" + URLEncoder.encode(tok, "UTF-8")
        val socket = ok.newWebSocket(Request.Builder().url(wsUrl).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened = true
                Timing.event("socket open")
                _error.value = null
                _trouble.value = null
                resend(webSocket)
                _state.value = RelayState.ONLINE
                sendPushAddress()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                heard.incrementAndGet()
                val el = runCatching { Protocol.json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return
                if (el.containsKey("ctl")) {
                    val ctl = el["ctl"]?.jsonPrimitive?.content
                    if (ctl == "connect") onSignIn()
                    if (ctl == "nack") Log.w(TAG, "relay rejected: $text")
                    if (ctl == "nack" || ctl == "accepted") el["id"]?.jsonPrimitive?.content?.let { unconfirmed.remove(it) }
                    return
                }
                handleRaw(el)?.let { webSocket.send(ackJson(listOf(it), ctl = true)) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                done.complete(if (code == 4001 || code == 4401) SocketEnd.FORGOTTEN else if (opened) SocketEnd.DROPPED else SocketEnd.NEVER_OPENED)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.i(TAG, "socket failed: ${t.message} ${response?.code}")
                val c = response?.code
                val t = if (c == null) null else troubleAt(url, c, runCatching { response.body?.string() }.getOrNull().orEmpty())
                if (t != null) blame(t)
                done.complete(if (c == 401 || c == 403) SocketEnd.FORGOTTEN else if (t?.full == true) SocketEnd.FULL else if (opened) SocketEnd.DROPPED else SocketEnd.NEVER_OPENED)
            }
        })
        ws = socket
        return try {
            done.await()
        } finally {
            if (ws === socket) ws = null // after a new pairing the next one is already open
            socket.cancel()
        }
    }

    /** Opens (E2E) and dispatches one raw envelope; returns its id to ack, or null if unreadable. */
    private fun handleRaw(el: kotlinx.serialization.json.JsonElement): String? {
        val raw = runCatching { Protocol.json.decodeFromJsonElement(Envelope.serializer(), el) }.getOrNull() ?: return null
        if (secure && !X1.accepts(raw)) {
            Log.w(TAG, "refusing ${raw.type} from ${raw.from}: not from the paired computer")
            return raw.id
        }
        val env = try {
            X1.open(raw, key(), myPriv)
        } catch (e: Exception) {
            Log.w(TAG, "dropping ${raw.type} ${raw.id}: ${e.message}")
            return raw.id
        }
        if (X1.proves(raw)) {
            if (!prefs.getBoolean(K_PROVEN, false)) prefs.edit().putBoolean(K_PROVEN, true).apply()
            if (_trouble.value == Problems.COMPUTER_OLD) _trouble.value = null
        } else if (X1.lacksProof(raw, prefs.getBoolean(K_PROVEN, false))) {
            Log.w(TAG, "refusing ${raw.type}: nothing proves which agent it is from")
            _trouble.value = Problems.COMPUTER_OLD
            return raw.id
        }
        try {
            onEnvelope(env)
        } catch (e: Exception) {
            Log.w(TAG, "handler failed for ${env.type}", e)
        }
        arrived.update { (it + raw.id).takeLast(50) }
        return raw.id
    }

    private fun ackJson(ids: List<String>, ctl: Boolean = false) = buildJsonObject {
        if (ctl) put("ctl", "ack")
        putJsonArray("ids") { ids.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
    }.toString()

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
        private const val UNPAIRED_THERE = "This phone isn't paired any more. Unlink the computer, then scan a new code."
        /** how long the relay has to answer before a connection counts as dead */
        internal const val PONG_MS = 5_000L
        internal const val CONFIRM_MS = 4_000L
        /** Google gives an app about 20 seconds for a push */
        private const val FETCH_MS = 15_000L
        /** how long to leave a full relay alone; opening the app asks at once */
        private const val FULL_MS = 5 * 60_000L
        private const val RESEND_MS = 5 * 60_000L
        private const val K_URL = "url"
        private const val K_PAIR = "pair"
        private const val K_TOKEN = "token"
        private const val K_SECURE = "secure"
        private const val K_PRIV = "priv"
        private const val K_PEER = "peer"
        private const val K_PUSH = "push"
        /** the computer proves which agent each message is from */
        private const val K_PROVEN = "proven"
        private const val K_LEFT = "left"
    }
}
