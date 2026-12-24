package dev.opencoms.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.EmptyBody
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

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
    private var acceptSockets = true
    private var answerPings = true

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v0/ws") -> if (acceptSockets) MockResponse().withWebSocketUpgrade(relay) else MockResponse().setResponseCode(503)
                    request.method == "GET" -> {
                        polls += path
                        if (path.endsWith("wait=0")) MockResponse().setBody("""{"envelopes":[]}""") else MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                    }
                    path.endsWith("/push-token") -> {
                        addresses += request.body.readUtf8()
                        MockResponse().setBody("{}")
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

    private suspend fun RelayLink.awaitOnline() = withTimeout(10_000) { state.first { it == RelayState.ONLINE } }
    private suspend fun until(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(20) }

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

    @Test fun aPushWaitsForItsMessage() = runBlocking {
        val link = link()
        link.awaitOnline()
        until { sockets.size == 1 }
        val env = Envelope.make(Types.AGENTS_LIST, EmptyBody(), from = Senders.BRIDGE, pair = "p_1")
        val push = async { Push.arrived(link, mapOf("pair" to "p_1", "id" to env.id)) }
        delay(200)
        assertFalse(push.isCompleted)
        sockets[0].send(env.encode())
        assertTrue(push.await())
        assertFalse(link.fetch("another", withinMs = 200))
        // Left over from an earlier pairing.
        assertFalse(Push.arrived(link, mapOf("pair" to "p_0", "id" to env.id)))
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
}
