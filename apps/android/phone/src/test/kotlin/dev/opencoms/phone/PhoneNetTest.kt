package dev.opencoms.phone

import android.app.Application
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Problems.Unreached
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/** The phone calls some agents itself. A failure there is seldom about the phone's internet (Tyler, Dec 29 2026). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhoneNetTest {
    private val server = MockWebServer()
    private val online = PhoneNet(open = true, working = true, kind = "Wi-Fi")
    private val lost = UnknownHostException("Unable to resolve host \"openrouter.ai\"")
    private val fast = listOf(1L, 1L, 1L)

    @After fun stop() = server.shutdown()

    @Test fun `tells what really kept the phone from it`() {
        assertEquals(Unreached.NAME, online.why(lost))
        assertEquals(Unreached.VPN, online.copy(vpn = true).why(lost))
        assertEquals(Unreached.HELD_BACK, online.copy(open = false).why(lost))
        assertEquals(Unreached.OFFLINE, PhoneNet(open = false, working = false).why(lost))
        assertEquals("Wi-Fi without internet", Unreached.OFFLINE, online.copy(working = false).why(lost))
        assertEquals(Unreached.NO_ANSWER, online.why(ConnectException("Connection refused")))
        assertEquals(Unreached.NO_ANSWER, online.why(SSLHandshakeException("Trust anchor not found")))
        assertEquals(Unreached.NO_ANSWER, online.why(SocketTimeoutException("failed to connect to openrouter.ai (port 443) after 15000ms")))
        for (e in listOf(SocketException("Connection reset"), SocketException("Software caused connection abort"), IOException("unexpected end of stream")))
            assertEquals(e.message, Unreached.BROKE_OFF, online.copy(vpn = true).why(e))
        assertEquals("reached, only slow", null, online.why(SocketTimeoutException("timeout")))
        assertEquals("OpenRouter took too long.", online.explain("OpenRouter", SocketTimeoutException("Read timed out")).title)
    }

    @Test fun `the details say what happened and how the phone was connected`() {
        assertEquals("UnknownHostException: ${lost.message} (phone online, Wi-Fi, VPN)", online.copy(vpn = true).details(lost))
        assertEquals("phone online, but not for OpenComs", PhoneNet(open = false, working = true).words)
    }

    @Test fun `a short hiccup is over before anyone hears of it`() = runBlocking {
        var tries = 0
        assertEquals("Hi", DirectBackend.patiently("OpenRouter", fast) { if (++tries < 4) throw lost else "Hi" })
        assertEquals(4, tries)
    }

    @Test fun `gives up in the end, and asks what may cost only once more`() {
        fun triesFor(e: IOException): Int {
            var tries = 0
            assertThrows(e.javaClass) { runBlocking { DirectBackend.patiently("OpenRouter", fast) { tries++; throw e } } }
            return tries
        }
        assertEquals(4, triesFor(lost))
        assertEquals(2, triesFor(SocketException("Connection reset")))
        assertEquals("slow, so not again", 1, triesFor(SocketTimeoutException("timeout")))
    }

    @Test fun `an answer comes through although the first connection broke`() = runBlocking {
        server.start()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"Hello."}}]}"""))
        // A second one in case Java itself asked again, as some versions do.
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"Hello."}}]}"""))
        assertEquals("Hello.", ask())
        val got = server.takeRequest()
        assertEquals("/chat/completions", got.path)
        assertEquals("close", got.getHeader("Connection"))
    }

    @Test fun `trouble behind the provider keeps its code`() {
        server.start()
        server.enqueue(MockResponse().setBody("""{"error":{"code":429,"message":"Slow down"}}"""))
        val e = assertThrows(Refused::class.java) { runBlocking { ask() } }
        assertEquals("OpenRouter returned 429: Slow down", e.message)
        assertEquals("asked once", 1, server.requestCount)
    }

    private suspend fun ask(): String {
        val here = Vendors.openrouter.copy(baseUrl = server.url("/").toString().trimEnd('/'))
        return DirectBackend(here, Connection("openrouter", "k", "openrouter/auto")).reply(Cast.byId("openrouter"), emptyList(), "Hi", false, "")
    }
}
