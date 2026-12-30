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
    private val live = mutableListOf<Boolean>()
    private fun TestScope.speech() = SpeechToPhone(backgroundScope, { ears.removeFirstOrNull() ?: throw PhoneAway() }, { partials += it }, { currentTime }, { live += it })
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

    @Test fun `when everything hangs it ends, and half a message isn't sent as if it were all`() = runTest {
        repeat(20) { ears += Ear(frozenAfter = 1) }
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1, 2); after(1_000)
        s.end(); after(SpeechToPhone.LIMIT_MS)
        assertTrue(text.isCompleted)
        assertNull(text.await())
        assertTrue(s.again)
        assertEquals(listOf<Byte>(1, 2), s.all().toList())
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

    @Test fun `without a phone it goes on recording, and says so`() = runTest {
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1); after(30_000)
        assertFalse(text.isCompleted)
        assertFalse(live.last())
        s.say(2); s.end(); after(2_000)
        assertNull(text.await())
        assertTrue(s.again)
        assertTrue(s.away)
        assertEquals(WatchHub.NO_PHONE, s.problem)
        assertEquals(listOf<Byte>(1, 2), s.all().toList())
    }

    @Test fun `a phone that is off but looks reachable counts as away`() = runTest {
        val s = SpeechToPhone(backgroundScope, { awaitCancellation() }, { partials += it }, { currentTime })
        val text = backgroundScope.async { s.run() }
        s.say(1); s.end(); after(SpeechToPhone.LIMIT_MS)
        assertNull(text.await())
        assertTrue(s.again)
        assertTrue(s.away)
    }

    @Test fun `a phone that shows up while you talk hears it from the start`() = runTest {
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1, 2); after(5_000)
        ears += Ear(); after(3_000)
        assertEquals("1 2", partials.last())
        assertTrue(live.last())
        s.say(3); s.end(); after(500)
        assertEquals("1 2 3.", text.await())
        assertFalse(s.again)
    }

    @Test fun `an end that comes while you still talk isn't the end`() = runTest {
        val early = Ear()
        ears += early; ears += Ear()
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1); after(100)
        early.events.trySend(HeardEvent(final = "1")); after(1_500)
        assertFalse(text.isCompleted)
        s.say(2); s.end(); after(500)
        assertEquals("1 2.", text.await())
    }

    @Test fun `a refusal while you talk doesn't interrupt`() = runTest {
        val e = Ear()
        ears += e
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1); e.events.trySend(HeardEvent(error = "Wrong key.")); after(5_000)
        assertFalse(text.isCompleted)
        s.end(); after(500)
        assertTrue(text.isCompleted)
        assertFalse(s.again)
    }

    @Test fun `a phone that is still at it gets more time`() = runTest {
        val e = Ear(answers = false)
        ears += e
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1); s.end(); after(100)
        repeat(15) { e.events.trySend(HeardEvent(busy = true)); after(2_500) }
        assertFalse(text.isCompleted)
        assertFalse(live.last())
        e.events.trySend(HeardEvent(final = "all of it")); after(300)
        assertEquals("all of it", text.await())
    }

    @Test fun `but not for ever`() = runTest {
        val e = Ear(answers = false)
        ears += e
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1); s.end(); after(100)
        repeat(26) { e.events.trySend(HeardEvent(busy = true)); after(2_500) }
        assertTrue(text.isCompleted)
        assertTrue(s.again)
    }

    @Test fun `a phone without a signal means later, at once`() = runTest {
        val e = Ear(answers = false)
        ears += e; ears += Ear()
        val s = speech()
        val text = backgroundScope.async { s.run() }
        s.say(1); s.end(); after(10)
        e.events.trySend(HeardEvent(error = "No answer.", again = true)); after(300)
        assertNull(text.await())
        assertTrue(s.again)
        assertFalse(s.away)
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
