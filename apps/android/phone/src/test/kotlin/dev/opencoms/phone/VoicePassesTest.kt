package dev.opencoms.phone

import dev.opencoms.protocol.VoiceGetBody
import dev.opencoms.protocol.VoiceStateBody
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class VoicePassesTest {
    private var time = 1_000_000L
    private val asked = mutableListOf<VoiceGetBody>()
    private var online = true
    private var made = 0

    // Unconfined: requests are recorded right away, in order.
    private val passes = VoicePasses(CoroutineScope(Dispatchers.Unconfined), { time }, waitMs = 200) { asked += it; online }

    /** What the computer sends back for the last request. */
    private fun answer(expiresIn: Int = 900) {
        val a = asked.last()
        passes.onState(VoiceStateBody("r", true, List(a.listen ?: 0) { "l${++made}" }, List(a.speak ?: 0) { "s${++made}" }, expiresIn))
    }

    @Test fun `keeps spares, uses each once and replaces it`() = runBlocking {
        passes.refresh(spares = true)
        assertEquals(VoiceGetBody(1, 3, true), asked.single())
        answer()
        val first = passes.take(Pass.SPEAK)
        assertEquals(VoiceGetBody(0, 1, null), asked.last())
        answer()
        val more = List(3) { passes.take(Pass.SPEAK) }
        assertEquals(4, (more + first).toSet().size)
    }

    @Test fun `asks for no passes while ElevenLabs is off`() {
        passes.refresh(spares = false)
        assertEquals(VoiceGetBody(0, 0, true), asked.single())
    }

    @Test fun `someone who needs one now waits for the answer`() = runBlocking {
        val got = async(Dispatchers.Unconfined) { passes.take(Pass.LISTEN) }
        assertEquals(VoiceGetBody(2, 3, null), asked.single())
        answer()
        assertEquals("l1", got.await())
    }

    @Test fun `an old pass is never used`() = runBlocking {
        passes.refresh(spares = true)
        answer()
        time += 15 * 60_000
        val got = async(Dispatchers.Unconfined) { passes.take(Pass.LISTEN) }
        answer()
        assertTrue(got.await() !in listOf("l1"))
    }

    @Test fun `says why there are none, and recovers`() = runBlocking {
        online = false
        val e = runCatching { passes.take(Pass.SPEAK) }.exceptionOrNull()
        assertTrue(e is IOException)
        assertEquals("Your computer isn't connected.", passes.down.value)
        online = true
        time += 60_000
        passes.retry()
        answer()
        assertNull(passes.down.value)
        assertTrue(passes.take(Pass.SPEAK).startsWith("s"))
    }

    @Test fun `right after a failure nobody waits, later it's tried again`() = runBlocking {
        online = false
        runCatching { passes.take(Pass.SPEAK) }
        val before = asked.size
        assertEquals("Your computer isn't connected.", runCatching { passes.take(Pass.SPEAK) }.exceptionOrNull()?.message)
        assertEquals(before, asked.size)
        online = true
        time += 23_000
        val got = async(Dispatchers.Unconfined) { passes.take(Pass.SPEAK) }
        answer()
        assertTrue(got.await().startsWith("s"))
        assertNull(passes.down.value)
    }

    @Test fun `a slow reply is still spoken when an old request counts as lost`() = runBlocking {
        val gap = CompletableDeferred<Boolean>()
        val sent = mutableListOf<VoiceGetBody>()
        val p = VoicePasses(CoroutineScope(Dispatchers.Unconfined), { time }, waitMs = 200) { sent += it; if (sent.size == 2) gap.await() else true }
        p.refresh(spares = true)
        p.onState(VoiceStateBody("r", true, listOf("l1"), listOf("s1", "s2", "s3"), 900))
        // You talk: the request for the next pass gets through, but its answer to the phone is cut off.
        p.take(Pass.LISTEN)
        p.onState(VoiceStateBody("r", true, listOf("l2"), emptyList(), 900))
        time += 20_000
        gap.complete(false)
        assertNull(p.down.value)
        assertEquals("s1", p.take(Pass.SPEAK))
    }

    @Test fun `silence is a failure too`() = runBlocking {
        assertTrue(runCatching { passes.take(Pass.LISTEN) }.exceptionOrNull() is IOException)
        assertEquals("Your computer didn't answer.", passes.down.value)
        val before = asked.size
        passes.retry() // too soon
        assertEquals(before, asked.size)
    }

    private class Fake : Listening {
        val sound = mutableListOf<Byte>()
        var finished = false
        var cancelled = false
        override fun audio(pcm: ByteArray) { sound += pcm.toList() }
        override fun finish() { finished = true }
        override fun cancel() { cancelled = true }
    }

    @Test fun `words spoken before the pass arrives are kept`() {
        val live = Fake()
        val l = LateListening(CoroutineScope(Dispatchers.Unconfined), {}) { passes.take(Pass.LISTEN); live }
        l.audio(byteArrayOf(1)); l.audio(byteArrayOf(2)); l.finish()
        assertTrue(live.sound.isEmpty())
        answer()
        assertEquals(listOf<Byte>(1, 2), live.sound)
        assertTrue(live.finished)
    }

    @Test fun `no pass is reported once, and not after giving up`() {
        val errors = mutableListOf<String>()
        LateListening(CoroutineScope(Dispatchers.Unconfined), { errors += it }) { passes.take(Pass.LISTEN); Fake() }
        passes.failed("away")
        assertEquals(listOf("away"), errors)
        time += 20_000
        LateListening(CoroutineScope(Dispatchers.Unconfined), { errors += it }) { passes.take(Pass.LISTEN); Fake() }.cancel()
        passes.failed("away again")
        assertEquals(1, errors.size)
    }
}
