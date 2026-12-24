package dev.opencoms.wear

import dev.opencoms.protocol.HeardEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpeechToPhoneTest {
    /** [frozenAfter]: takes this many pieces of sound and then nothing, like an app that Android froze. */
    private class Ear(val frozenAfter: Int = Int.MAX_VALUE, val answers: Boolean = true) : PhoneEar {
        val got = mutableListOf<Byte>()
        val events = Channel<HeardEvent?>(Channel.UNLIMITED)
        var closed = false
        override suspend fun write(pcm: ByteArray) {
            if (got.size >= frozenAfter) awaitCancellation()
            got += pcm[0]
            events.trySend(HeardEvent(partial = got.joinToString(" ")))
        }
        override suspend fun done() { if (answers) events.trySend(HeardEvent(final = got.joinToString(" ") + ".")) }
        override suspend fun read() = events.receive()
        override fun close() { closed = true }
    }

    private val ears = ArrayDeque<Ear>()
    private val partials = mutableListOf<String>()
    private fun TestScope.speech() = SpeechToPhone(backgroundScope, { ears.removeFirstOrNull() ?: throw PhoneAway() }, { partials += it }, { currentTime })
    private fun TestScope.after(ms: Long) { advanceTimeBy(ms); runCurrent() }
    private fun SpeechToPhone.say(vararg b: Byte) = b.forEach { add(byteArrayOf(it)) }

    @Test fun `words come back`() = runTest {
        ears += Ear()
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1, 2); after(100)
        assertEquals("1 2", partials.last())
        assertFalse(text.isCompleted)
        s.say(3); s.end(); after(100)
        assertEquals("1 2 3.", text.await())
        assertNull(s.problem)
    }

    @Test fun `a phone that freezes halfway hears it all again, while you still talk`() = runTest {
        val frozen = Ear(frozenAfter = 2)
        val fresh = Ear()
        ears += frozen; ears += fresh
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1, 2, 3); after(100)
        assertEquals("1 2", partials.last())
        after(SpeechToPhone.STUCK_MS + 1_000)
        assertTrue(frozen.closed)
        assertEquals("1 2 3", partials.last())
        // The words on screen never get shorter while the new connection catches up.
        assertEquals(partials.sortedBy { it.length }, partials)
        s.say(4); s.end(); after(100)
        assertEquals("1 2 3 4.", text.await())
    }

    @Test fun `letting go sends what was heard, even if everything hangs`() = runTest {
        repeat(20) { ears += Ear(frozenAfter = 1) }
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1, 2); after(1_000)
        s.end(); after(SpeechToPhone.LIMIT_MS)
        assertTrue(text.isCompleted)
        assertEquals("1", text.await())
    }

    @Test fun `without any words it says why`() = runTest {
        repeat(20) { ears += Ear(frozenAfter = 0) }
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1); s.end(); after(SpeechToPhone.LIMIT_MS)
        assertNull(text.await())
        assertEquals("Lost the phone while you talked. Try again.", s.problem)
    }

    @Test fun `a phone that never answers is asked twice`() = runTest {
        ears += Ear(answers = false); ears += Ear()
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1); s.end(); after(SpeechToPhone.ANSWER_MS + 2_000)
        assertEquals("1.", text.await())
    }

    @Test fun `a connection that breaks is replaced`() = runTest {
        val broken = Ear()
        ears += broken; ears += Ear()
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1); after(100)
        broken.events.trySend(null); after(1_000)
        s.say(2); s.end(); after(100)
        assertEquals("1 2.", text.await())
    }

    @Test fun `no phone is said at once`() = runTest {
        val s = speech()
        val text = backgroundScope.async { s.run() }
        after(10)
        assertTrue(text.isCompleted)
        assertEquals(WatchHub.NO_PHONE, s.problem)
    }

    @Test fun `the phone's own reason is kept`() = runTest {
        val e = Ear(answers = false)
        ears += e
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1); s.end(); after(10)
        e.events.trySend(HeardEvent(error = "Wrong key.")); after(300)
        assertEquals("1", text.await())
        assertEquals("Speech to text failed. Wrong key.", s.problem)
    }
}
