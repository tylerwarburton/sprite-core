package dev.opencoms.wear

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** What was said without a signal isn't lost. Runs in real time: files are written on another thread. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UnsentTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val sent = CopyOnWriteArrayList<String>()
    private val told = CopyOnWriteArrayList<String>()
    private val heard = CopyOnWriteArrayList<ByteArray>()
    @Volatile private var answer: Heard = Heard.Words("hello")
    @Volatile private var phone = true
    @Volatile private var reachable = true
    @Volatile private var alarm = false
    @Volatile private var clock = 1_000L

    private fun unsent(dir: File = folder.root) = Unsent(
        dir, scope, hear = { _, pcm -> heard += pcm; answer }, send = { m, t -> phone.also { if (it) sent += "${m.agent}: $t" } },
        tell = { _, what -> told += what }, reach = { reachable }, alarm = { alarm = it }, now = { clock },
    )

    @After fun stop() = scope.cancel()

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!ok()) {
            assertTrue("never: $what", System.currentTimeMillis() < end)
            Thread.sleep(20)
        }
    }

    @Test fun `it goes out, in order, and leaves nothing behind`() {
        val u = unsent()
        u.add("claude", byteArrayOf(1, 2), null)
        u.add("grok", "typed", null)
        until("sent") { sent.size == 2 && u.waiting.value.isEmpty() }
        assertEquals(listOf("claude: hello", "grok: typed"), sent)
        assertArrayEquals(byteArrayOf(1, 2), heard.single())
        assertEquals(emptyList<String>(), folder.root.list()!!.toList())
    }

    @Test fun `it survives the app and goes out when the phone is back`() {
        answer = Heard.Later(away = true)
        val u = unsent()
        u.add("claude", byteArrayOf(1, 2), "m1")
        until("tried") { heard.size == 1 }
        // As after a restart.
        answer = Heard.Words("hello")
        val next = unsent()
        assertEquals("m1", next.waiting.value.single().replyTo)
        next.start()
        until("sent") { sent.isNotEmpty() }
        assertEquals("claude: hello", sent.first())
    }

    @Test fun `opening the app doesn't wait for the next try`() {
        answer = Heard.Later(away = false)
        val u = unsent()
        u.add("claude", byteArrayOf(1, 2), null)
        until("tried and counted") { u.waiting.value.singleOrNull()?.tries == 1 }
        answer = Heard.Words("hello")
        u.kick(here = true)
        until("sent") { sent.isNotEmpty() }
    }

    @Test fun `one that arrived after all isn't sent again`() {
        phone = false
        val u = unsent()
        u.add("claude", "typed", null, id = "q1")
        assertEquals("q1", u.waiting.value.single().id)
        u.arrived("q1")
        assertEquals(emptyList<UnsentMessage>(), u.waiting.value)
        assertEquals(emptyList<String>(), folder.root.list()!!.toList())
        phone = true
        u.kick(here = true)
        Thread.sleep(200)
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun `nothing is tried while the phone doesn't answer, and it goes out by itself when it does`() {
        reachable = false
        val u = unsent()
        u.add("claude", byteArrayOf(1, 2), null)
        Thread.sleep(300)
        assertEquals(0, heard.size)
        assertTrue(alarm)
        assertEquals(0, u.waiting.value.single().tries)
        reachable = true
        u.kick(here = false)
        until("sent") { sent.isNotEmpty() }
        until("no alarm") { !alarm }
    }

    @Test fun `it is written down only once`() {
        phone = false
        val u = unsent()
        u.add("claude", byteArrayOf(1, 2), null)
        until("written down") { u.waiting.value.singleOrNull()?.text == "hello" }
        phone = true
        u.kick(here = true)
        until("sent") { sent.isNotEmpty() }
        assertEquals(1, heard.size)
    }

    @Test fun `what can't work is said, not tried for ever`() {
        answer = Heard.Never("Wrong key.")
        val u = unsent()
        u.add("claude", byteArrayOf(1, 2), null)
        until("told") { told.isNotEmpty() }
        assertEquals(listOf("Wrong key."), told)
        until("gone") { u.waiting.value.isEmpty() }
    }

    @Test fun `a message from yesterday isn't sent any more`() {
        answer = Heard.Later(away = false)
        val before = unsent()
        before.add("claude", byteArrayOf(1, 2), null)
        until("tried") { before.waiting.value.singleOrNull()?.tries == 1 }
        clock += Unsent.KEEP_MS + 1
        answer = Heard.Words("turn on the heating")
        unsent().start()
        until("given up") { told.isNotEmpty() }
        assertEquals(emptyList<String>(), sent)
        assertTrue(told.single().startsWith("An earlier message"))
    }
}
