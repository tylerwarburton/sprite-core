package dev.opencoms.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.ApprovalsDoBody
import dev.opencoms.protocol.EmptyBody
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.NewConnection
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Types
import dev.opencoms.protocol.X1
import dev.opencoms.ui.DebugLog
import dev.opencoms.ui.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/** The state the screens show must be the state of the connection, against a real local server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RelayLinkTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = MockWebServer()
    private val sockets = CopyOnWriteArrayList<WebSocket>()
    private val received = CopyOnWriteArrayList<Pair<WebSocket, String>>()
    private val polls = CopyOnWriteArrayList<String>()
    private val addresses = CopyOnWriteArrayList<String>()
    private val goodbyes = CopyOnWriteArrayList<String>()
    private var leaveCode = 200
    private val addressAsks = CopyOnWriteArrayList<String>()
    private var addressCode = 200
    private var acceptSockets = true
    private var refusal = ""
    private var answerPings = true
    private val signInAsks = CopyOnWriteArrayList<String>()
    private var there = true
    private var thereCode = 200

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v0/ws") -> if (path != "/v0/ws" || request.getHeader("Authorization") != "Bearer d_p_1.x") MockResponse().setResponseCode(401)
                    else if (acceptSockets) MockResponse().withWebSocketUpgrade(relay) else MockResponse().setResponseCode(503).setBody(refusal)
                    path.endsWith("/mcp-url") -> {
                        addressAsks += "${request.method} $path ${request.getHeader("Authorization")}"
                        MockResponse().setResponseCode(addressCode).setBody("{\"mcpUrl\":\"https://relay.example/mcp/p_1/${addressAsks.size}\"}")
                    }
                    path.endsWith("/sign-ins") -> {
                        signInAsks += "${request.method} ${request.body.readUtf8()}"
                        MockResponse().setResponseCode(addressCode).setBody("""{"url":"https://relay.example/mcp/p_1","requests":[{"id":"r1","name":"Claude","host":"claude.ai","expiresAt":1}],"connections":[]}""")
                    }
                    path == "/v0/pairs/p_1" -> MockResponse().setResponseCode(thereCode).setBody("""{"pair":"p_1","bridgeOnline":$there}""")
                    request.method == "GET" -> {
                        polls += path
                        if (path.endsWith("wait=0")) MockResponse().setBody("""{"envelopes":[]}""") else MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                    }
                    path.endsWith("/push-token") -> {
                        addresses += request.body.readUtf8()
                        MockResponse().setBody("{}")
                    }
                    path.endsWith("/leave") -> {
                        goodbyes += "$path ${request.getHeader("Authorization")} ${request.body.readUtf8()}"
                        MockResponse().setResponseCode(leaveCode).setBody("{}")
                    }
                    else -> {
                        Thread.sleep(1_500) // a request caught in a network change: hangs, then fails
                        MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                    }
                }
            }
        }
        server.start()
    }

    private val relay = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) { sockets += webSocket }
        override fun onMessage(webSocket: WebSocket, text: String) {
            received += webSocket to text
            val id = Regex("\"id\":\"([^\"]+)").find(text)?.groupValues?.get(1)
            if (answerPings && id != null) webSocket.send("""{"ctl":"accepted","id":"$id"}""")
            if (answerPings && text.contains("\"ping\"")) webSocket.send("""{"ctl":"pong","otherOnline":true}""")
        }
    }

    @After fun stop() {
        scope.cancel()
        runCatching { server.shutdown() }
    }

    private fun link(): RelayLink {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("opencoms_relay", Context.MODE_PRIVATE).edit().clear()
            .putString("url", server.url("/").toString().trimEnd('/')).putString("pair", "p_1").putString("token", "d_p_1.x").commit()
        return RelayLink(context, scope) {}.also { it.start() }
    }

    /** An encrypted pairing, whose messages end up in [got]. The computer's key is [computer]. */
    private fun encryptedLink(computer: X1.KeyPair, phone: X1.KeyPair, got: MutableList<Envelope>): RelayLink {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("opencoms_relay", Context.MODE_PRIVATE).edit().clear()
            .putString("url", server.url("/").toString().trimEnd('/')).putString("pair", "p_1").putString("token", "d_p_1.x")
            .putBoolean("secure", true).putString("priv", phone.priv).putString("peer", computer.pub).commit()
        return RelayLink(context, scope) { got += it }.also { it.start() }
    }

    private suspend fun RelayLink.awaitOnline() = withTimeout(10_000) { state.first { it == RelayState.ONLINE } }
    private suspend fun until(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(20) }

    /** The computer can't be reached while a connection with a key is added: the log tells of it, without the key. */
    @Test fun aNewConnectionsKeyStaysOutOfTheLog() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        acceptSockets = false
        val link = link()
        link.awaitOnline() // by polling: a socket that is still opening would take the message
        DebugLog.turn(context, true)
        try {
            val body = ApprovalsDoBody("a_1", "add", agent = "codex", server = NewConnection("notes", "https://example.com/s/SECRET-1", "SECRET-2", "X-Key"))
            assertFalse(link.send(Envelope.make(Types.APPROVALS_DO, Protocol.json.encodeToJsonElement(ApprovalsDoBody.serializer(), body).jsonObject, from = Senders.PHONE, pair = "p_1")))
            Log.w("Test", "couldn't send $body")
            val text = DebugLog.read()
            assertTrue(text, "relay send failed" in text && "couldn't send" in text)
            assertFalse(text, "SECRET" in text)
        } finally {
            DebugLog.turn(context, false)
            DebugLog.clear()
        }
    }

    @Test fun theAddressForAgentsCanBeShownAndReplaced() = runBlocking {
        val link = link()
        assertEquals("https://relay.example/mcp/p_1/1", link.agentAddress().getOrThrow())
        assertEquals("https://relay.example/mcp/p_1/2", link.agentAddress(renew = true).getOrThrow())
        assertEquals(listOf("GET", "POST").map { "$it /v0/pairs/p_1/mcp-url Bearer d_p_1.x" }, addressAsks.toList())
        addressCode = 404 // a relay from before this
        assertTrue(link.agentAddress().isFailure)
    }

    @Test fun theRelayTellsWhenAnAgentAsksToBeLetIn() = runBlocking {
        val link = link()
        var asked = 0
        link.onSignIn = { asked++ }
        link.awaitOnline()
        until { sockets.size == 1 }
        sockets.last().send("""{"ctl":"connect"}""")
        until { asked == 1 }
        assertEquals("claude.ai", link.signIns().getOrThrow()!!.requests.single().host)
        link.answerSignIn("r1", "4827").getOrThrow()
        link.answerSignIn("r2", null).getOrThrow()
        link.removeSignIn("c1").getOrThrow()
        assertEquals(listOf("GET ", """POST {"id":"r1","allow":true,"number":"4827"}""", """POST {"id":"r2","allow":false}""", """POST {"id":"c1","remove":true}"""), signInAsks.toList())
        addressCode = 403
        assertTrue(link.answerSignIn("r1", "1111").exceptionOrNull() is WrongNumber)
        addressCode = 404 // a relay from before this
        assertNull(link.signIns().getOrThrow())
        assertTrue(link.answerSignIn("r1", "4827").isFailure)
    }

    @Test fun knowsIfTheComputerIsThere() = runBlocking {
        val link = link()
        assertEquals(true, link.computerThere())
        there = false
        assertEquals(false, link.computerThere())
        thereCode = 503
        assertEquals(null, link.computerThere())
    }

    @Test fun agentsGetTheNewNameOfTheSameRelay() {
        assertEquals("https://relay.opencoms.app/mcp/p_1/s", currentAddress("https://opencoms-relay.tylerw9954.workers.dev/mcp/p_1/s"))
        assertEquals("https://mine.example/mcp/p_1/s", currentAddress("https://mine.example/mcp/p_1/s"))
    }

    /** One server under two names, like the relay itself. */
    private fun movingLink(): RelayLink {
        val port = server.port
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("opencoms_relay", Context.MODE_PRIVATE).edit().clear()
            .putString("url", "http://127.0.0.1:$port").putString("pair", "p_1").putString("token", "d_p_1.x").commit()
        return RelayLink(context, scope) {}.also {
            it.addresses = "http://127.0.0.1:$port" to "http://localhost:$port"
            it.start()
        }
    }

    @Test fun aPairingMovesToTheRelaysOwnAddressAndStaysPaired() = runBlocking {
        val link = movingLink()
        link.awaitOnline()
        assertEquals("http://localhost:${server.port}", link.relayUrl)
        assertEquals("p_1", link.pair)
    }

    @Test fun aPairingStaysWhereItWorksUntilTheNewAddressKnowsIt() = runBlocking {
        thereCode = 404
        val link = movingLink()
        link.awaitOnline()
        assertEquals("http://127.0.0.1:${server.port}", link.relayUrl)
        thereCode = 200
        until { sockets.size == 1 }
        sockets[0].close(1001, "going away")
        until { link.relayUrl == "http://localhost:${server.port}" }
        until { sockets.size == 2 }
    }

    @Test fun aLateFailedSendDoesNotHideAWorkingConnection() = runBlocking {
        val link = link()
        link.awaitOnline()
        until { sockets.size == 1 }
        sockets[0].close(1001, "going away")
        withTimeout(5_000) { link.state.first { it == RelayState.OFFLINE } }
        // Sent in the gap between two sockets; it fails once the new one is already up.
        assertFalse(link.send(Envelope.make(Types.AGENTS_LIST, EmptyBody(), from = Senders.PHONE, pair = "p_1")))
        until { sockets.size == 2 }
        assertEquals(RelayState.ONLINE, link.state.value)
    }

    @Test fun openingTheAppReplacesADeadConnection() = runBlocking {
        answerPings = false
        val link = link()
        link.awaitOnline()
        until { sockets.size == 1 }
        link.nudge()
        // Swallowed by the dead connection, so the next one brings it.
        val env = Envelope.make(Types.AGENTS_LIST, EmptyBody(), from = Senders.PHONE, pair = "p_1")
        assertTrue(link.send(env))
        until { sockets.size >= 2 }
        until { received.count { (_, text) -> env.id in text } == 2 }
        assertEquals(sockets[1], received.last { (_, text) -> env.id in text }.first)
    }

    @Test fun aMessageOnADeadConnectionGoesOutAgainByItself() = runBlocking {
        answerPings = false
        val link = link()
        link.awaitOnline()
        until { sockets.size == 1 }
        val env = Envelope.make(Types.AGENTS_LIST, EmptyBody(), from = Senders.PHONE, pair = "p_1")
        assertTrue(link.send(env))
        until { received.any { (_, text) -> env.id in text } }
        answerPings = true
        until { sockets.size == 2 }
        until { received.count { (_, text) -> env.id in text } == 2 }
        delay(RelayLink.CONFIRM_MS + 500)
        assertEquals(2, sockets.size)
    }

    @Test fun aConfirmedMessageIsNotSentAgain() = runBlocking {
        val link = link()
        link.awaitOnline()
        val env = Envelope.make(Types.AGENTS_LIST, EmptyBody(), from = Senders.PHONE, pair = "p_1")
        assertTrue(link.send(env))
        until { received.any { (_, text) -> env.id in text } }
        delay(200)
        sockets[0].close(1001, "going away")
        until { sockets.size == 2 }
        delay(500)
        assertEquals(1, received.count { (_, text) -> env.id in text })
    }

    @Test fun openingTheAppKeepsAWorkingConnection() = runBlocking {
        val link = link()
        link.awaitOnline()
        until { sockets.size == 1 }
        link.nudge()
        delay(RelayLink.PONG_MS + 1_500)
        assertEquals(1, sockets.size)
        assertEquals(RelayState.ONLINE, link.state.value)
    }

    @Test fun withoutSocketsItShowsOnlineAtTheFirstAnswer() = runBlocking {
        acceptSockets = false
        val link = link()
        link.awaitOnline()
        assertEquals("/v0/pairs/p_1/envelopes?wait=0", polls.first())
    }

    @Test fun aFullRelayIsNamedAndLeftAlone() = runBlocking {
        acceptSockets = false
        refusal = """{"error":"the relay is full","reason":"full"}"""
        val link = link()
        withTimeout(10_000) { link.trouble.first { it != null } }
        assertEquals("OpenComs is full right now.", link.trouble.value!!.title)
        assertEquals(RelayState.OFFLINE, withTimeout(5_000) { link.state.first { it == RelayState.OFFLINE } })
        delay(1_500)
        assertEquals(1, server.requestCount) // no quick retries, and no polling instead
        acceptSockets = true
        link.nudge()
        link.awaitOnline()
        assertNull(link.trouble.value)
        assertNull(link.error.value)
    }

    @Test fun onlyTheRelaysOwnTroubleIsBlamedOnIt() {
        val noon = 1_798_286_400_000L // Dec 26 2026, 12:00 UTC
        val midnight = noon + 12 * 3_600_000L
        assertEquals(RelayTrouble(true, midnight), RelayTrouble.of(503, """{"reason":"full","until":$midnight}""", noon))
        assertEquals(RelayTrouble(true), RelayTrouble.of(503, """{"reason":"full"}""", noon))
        assertEquals(RelayTrouble(true, midnight), RelayTrouble.of(429, "<html>Error 1027</html>", noon))
        assertEquals(RelayTrouble(false), RelayTrouble.of(502, "", noon))
        assertNull(RelayTrouble.of(429, """{"error":"too many new pairings"}""", noon))
        assertNull(RelayTrouble.of(401, """{"error":"bad token"}""", noon))
        assertEquals("OpenComs is full right now", computerHealth(RelayState.OFFLINE, ComputerReach.WAITING, dev.opencoms.protocol.Problems.relayFull()).second)
        assertEquals("Can't reach the computer", computerHealth(RelayState.OFFLINE, ComputerReach.WAITING).second)
    }

    @Test fun aPushWaitsForItsMessage() = runBlocking {
        val link = link()
        link.awaitOnline()
        until { sockets.size == 1 }
        val env = Envelope.make(Types.AGENTS_LIST, EmptyBody(), from = Senders.BRIDGE, pair = "p_1")
        val push = async { Push.arrived(link) }
        delay(200)
        assertFalse(push.isCompleted)
        sockets[0].send(env.encode())
        assertTrue(push.await())
        assertFalse(link.fetch("another", withinMs = 200))
    }

    @Test fun anAnswerMovedToAnotherAgentIsNotShown() = runBlocking {
        val (computer, phone) = X1.generateKeyPair() to X1.generateKeyPair()
        val key = X1.deriveKey(computer.priv, phone.pub, "p_1")
        val got = CopyOnWriteArrayList<Envelope>()
        val link = encryptedLink(computer, phone, got)
        until { sockets.size == 1 }
        fun plain(type: String) = Envelope.make(type, EmptyBody(), from = Senders.BRIDGE, pair = "p_1", agent = "claude")
        fun make(type: String) = X1.seal(key, plain(type))
        /** As versions before the proof sent it. */
        fun old(type: String) = plain(type).let { e ->
            val n = Random.nextBytes(24)
            val c = X1.xchacha(true, key, n, X1.aad(e), "{}".toByteArray())
            e.copy(body = JsonObject(mapOf("\$enc" to "x1", "n" to X1.b64(n), "c" to X1.b64(c)).mapValues { JsonPrimitive(it.value) }))
        }
        suspend fun arrives(env: Envelope) {
            sockets.last().send(env.encode())
            assertTrue(link.fetch(env.id, withinMs = 5_000))
        }

        // The computer has an older version: its messages count.
        arrives(old(Types.MSG_AGENT))
        sockets.last().send(make(Types.MSG_AGENT).copy(agent = "grok").encode())
        // Taking the proof off doesn't make it look like an old one.
        sockets.last().send(make(Types.MSG_AGENT).let { it.copy(agent = "grok", body = JsonObject(it.body - "h")) }.encode())
        // It was updated. From now on a message without the proof was changed on the way, or it went back.
        arrives(make(Types.MSG_AGENT))
        assertEquals(listOf("claude", "claude"), got.map { it.agent })
        assertNull(link.trouble.value)
        sockets.last().send(old(Types.MSG_AGENT).copy(agent = "grok").encode())
        until { link.trouble.value == Problems.COMPUTER_OLD }
        assertEquals("Your computer needs an update", computerHealth(RelayState.ONLINE, ComputerReach.WAITING, link.trouble.value).second)
        arrives(old(Types.SETUP_STATE))
        assertEquals(3, got.size)
        arrives(make(Types.MSG_AGENT))
        assertNull(link.trouble.value)

        // Also after the app was closed.
        val later = CopyOnWriteArrayList<Envelope>()
        val again = RelayLink(ApplicationProvider.getApplicationContext(), scope) { later += it }.also { it.start() }
        until { sockets.size == 2 }
        sockets.last().send(old(Types.MSG_AGENT).encode())
        until { again.trouble.value == Problems.COMPUTER_OLD }
        assertEquals(0, later.size)
    }

    @Test fun unlinkingAsksTheRelayToForgetThisPhone() = runBlocking {
        val link = link()
        link.awaitOnline()
        link.pushAddress = "a1"
        until { addresses.size == 1 }
        leaveCode = 503
        link.unpair()
        assertEquals(RelayState.UNPAIRED, link.state.value)
        until { goodbyes.size == 1 }
        assertEquals("""/v0/pairs/p_1/leave Bearer d_p_1.x {"pushToken":"a1"}""", goodbyes[0])
        // The relay had a problem, so it is asked again, and then no more.
        delay(300)
        leaveCode = 200
        link.nudge()
        until { goodbyes.size == 2 }
        delay(300)
        link.nudge()
        delay(300)
        assertEquals(2, goodbyes.size)
    }

    @Test fun theGooglePlayBuildTakesOnlyEncryptedPairings() {
        fun pairing(url: String, e: Int) = PairingLink.parse("opencoms://pair?r=$url&p=p_1&c=c&k=k&e=$e")
        assertNull(refusal(pairing("https://relay.example.com", 1), play = true))
        assertNotNull(refusal(pairing("https://relay.example.com", 0), play = true))
        assertNotNull(refusal(pairing("http://192.168.1.5:8787", 1), play = true))
        assertNull(refusal(pairing("http://192.168.1.5:8787", 0), play = false))
    }

    @Test fun theRelayGetsThePushAddressOnce() = runBlocking {
        val link = link()
        link.pushAddress = "a1"
        until { addresses.size == 1 }
        assertEquals("""{"token":"a1"}""", addresses[0])
        delay(300)
        link.pushAddress = "a1"
        link.pushAddress = "a2"
        until { addresses.size == 2 }
        delay(300)
        assertEquals(listOf("""{"token":"a1"}""", """{"token":"a2"}"""), addresses.toList())
    }

    /** Stands in for Google and writes down what the app asks of it. */
    private class FakeGoogle : Push.Google {
        val asked = CopyOnWriteArrayList<String>()
        var works = true
        override suspend fun address(): String { asked += "address"; if (!works) error("offline"); return "a${asked.size}" }
        override suspend fun forget() { asked += "forget"; if (!works) error("offline") }
    }

    private fun follow(link: RelayLink, google: Push.Google) =
        scope.launch { Push.follow(ApplicationProvider.getApplicationContext(), link, google) }

    @Test fun googleHearsNothingOfAPhoneWithoutAComputer() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("opencoms_relay", Context.MODE_PRIVATE).edit().clear().commit()
        val google = FakeGoogle()
        follow(RelayLink(context, scope) {}.also { it.start() }, google)
        delay(300)
        assertEquals(emptyList<String>(), google.asked.toList())
    }

    @Test fun unlinkingDeletesThePhoneAtGoogle() = runBlocking {
        val link = link()
        val google = FakeGoogle()
        val app = follow(link, google)
        until { addresses.size == 1 }
        assertEquals("""{"token":"a1"}""", addresses[0])
        google.works = false
        link.unpair()
        until { "forget" in google.asked }
        assertNull(link.pushAddress)
        until { goodbyes.size == 1 }
        assertTrue(goodbyes[0], """{"pushToken":"a1"}""" in goodbyes[0])
        // Google couldn't be reached, so the next start of the app asks again, and then no more.
        google.works = true
        app.cancel()
        repeat(2) { follow(link, google).also { delay(300) }.cancel() }
        assertEquals(listOf("address", "forget", "forget"), google.asked.toList())
    }
}
