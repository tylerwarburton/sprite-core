package dev.opencoms.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.AgentsListResultBody
import dev.opencoms.protocol.DeviceDidBody
import dev.opencoms.protocol.DeviceDoBody
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.MsgUserBody
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Types
import dev.opencoms.protocol.UnsupportedBody
import dev.opencoms.protocol.X1
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The whole way: what an agent on the computer asks for, to the watch, and what became of it back to the computer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceUseWayTest {
    @get:Rule val stopHub = StopHub()
    private val app = ApplicationProvider.getApplicationContext<OpenComsApp>()
    private val hub = app.hub
    private val prefs = app.getSharedPreferences("opencoms_relay", Context.MODE_PRIVATE)
    private val computer = X1.generateKeyPair()
    private val phone = X1.generateKeyPair()
    private val server = MockWebServer()
    private val toComputer = Channel<Envelope>(Channel.UNLIMITED)
    private val toWatch = Channel<Pair<String, Envelope>>(Channel.UNLIMITED)

    @Suppress("UNCHECKED_CAST")
    private val state = hub.relay.javaClass.getDeclaredField("_state").apply { isAccessible = true }.get(hub.relay) as MutableStateFlow<RelayState>

    @Before fun start() {
        val key = X1.deriveKey(computer.priv, phone.pub, "p_1")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                runCatching { X1.open(Envelope.decode(request.body.readByteArray()), key, null) }.onSuccess { toComputer.trySend(it) }
                return MockResponse().setBody("{}")
            }
        }
        server.start()
        prefs.edit().putString("url", server.url("/").toString().trimEnd('/')).putString("pair", "p_1").putString("token", "d_p_1.x")
            .putBoolean("secure", true).putString("priv", phone.priv).putString("peer", computer.pub).commit()
        state.value = RelayState.ONLINE
        hub.watchSender.carry = { node, env -> toWatch.trySend(node to env) }
        val agents = listOf(AgentInfo("claude-code", "Claude", "claude", "claude", true, vendor = "claude", usesDevice = true), AgentInfo("grok", "Grok", "grok", "grok", true, vendor = "grok"))
        hub.onRelayEnvelope(Envelope.make(Types.AGENTS_LIST_RESULT, AgentsListResultBody(agents), from = Senders.BRIDGE))
    }

    @After fun stop() {
        state.value = RelayState.UNPAIRED
        prefs.edit().clear().commit()
        server.shutdown()
    }

    private suspend fun heard(type: String): Envelope = withTimeout(20_000) {
        while (true) toComputer.receive().let { if (it.type == type) return@withTimeout it }
        error("never")
    }

    private suspend fun onWatch(type: String): Pair<String, Envelope> = withTimeout(20_000) {
        while (true) toWatch.receive().let { if (it.second.type == type) return@withTimeout it }
        error("never")
    }

    /** The person says something on the watch. */
    private suspend fun say(): Envelope {
        val said = Envelope.make(Types.MSG_USER, MsgUserBody("ten minutes for the pasta"), from = Senders.WATCH, agent = "pc:claude-code")
        hub.handle(said, "w1")
        return heard(Types.MSG_USER).also { assertEquals(said.id, it.id) }
    }

    private fun wants(ref: String, action: String = "timer", agent: String = "claude-code", from: String = Senders.BRIDGE) =
        Envelope.make(Types.DEVICE_DO, DeviceDoBody(ref, action, seconds = 600), from = from, agent = agent).also(hub::onRelayEnvelope)

    private suspend fun became(of: Envelope): String {
        val did = heard(Types.DEVICE_DID)
        assertEquals(of.agent, did.agent)
        return did.bodyAs<DeviceDidBody>().also { assertEquals(of.id, it.ref) }.state
    }

    @Test fun `a timer asked for on the watch starts there, and the computer hears it`() = runBlocking {
        hub.deviceUse.turn(listOf("pc:claude-code"), true)
        val said = say()
        assertEquals(DeviceDoBody.ACTIONS, said.bodyAs<MsgUserBody>().can)
        val timer = wants(said.id)
        val (node, there) = onWatch(Types.DEVICE_DO)
        assertEquals("the watch that asked", "w1", node)
        assertEquals(timer.id, there.id)
        assertEquals(DeviceDoBody(said.id, "timer", seconds = 600), there.bodyAs<DeviceDoBody>())
        hub.handle(Envelope.make(Types.DEVICE_DID, DeviceDidBody(timer.id, DeviceDidBody.DONE), from = Senders.WATCH, agent = there.agent), "w1")
        assertEquals("done", became(timer))
    }

    @Test fun `the phone does it for a watch that can't yet`() = runBlocking {
        hub.deviceUse.turn(listOf("pc:claude-code"), true)
        val timer = wants(say().id)
        onWatch(Types.DEVICE_DO)
        hub.handle(Envelope.make(Types.UNSUPPORTED, UnsupportedBody(Types.DEVICE_DO, timer.id), from = Senders.WATCH), "w1")
        // Nothing of OpenComs is on screen here, and it may not show notifications.
        assertEquals("cant", became(timer))
    }

    @Test fun `nothing reaches the watch that the person didn't allow or ask for`() = runBlocking {
        val said = say()
        assertNull("the agent isn't told of it", said.bodyAs<MsgUserBody>().can)
        assertEquals("off", became(wants(said.id)))
        hub.deviceUse.turn(listOf("pc:claude-code", "pc:grok"), true)
        assertEquals("another agent's message", "late", became(wants(said.id, agent = "grok")))
        assertEquals("nobody asked", "late", became(wants("m_unknown")))
        assertEquals("cant", became(wants(said.id, action = "unpair")))
        // An agent that writes through the relay's address gets no answer either.
        wants(said.id, from = "mcp")
        val timer = wants(said.id)
        assertEquals("the first and only one", timer.id, onWatch(Types.DEVICE_DO).second.id)
    }
}
