package dev.opencoms.phone

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class VoiceCheckTest {
    private val second = ByteArray(48_000) { 1 }

    /** Answers once everything was said. */
    private class Ear(private val answer: () -> Unit) : Listening {
        var bytes = 0
        override fun audio(pcm: ByteArray) { bytes += pcm.size }
        override fun finish() = answer()
        override fun cancel() = Unit
    }

    @Test fun `it works when the service understands its own words`() = runBlocking<Unit> {
        var ear: Ear? = null
        val found = tryOut({ _, sound -> sound(second) }, { done, _ -> Ear { done("Hello") }.also { ear = it } })
        assertTrue(found.works)
        // One second at 16 kHz and the silence after it.
        assertEquals(32_000 + 16_000, ear!!.bytes)
    }

    @Test fun `each direction says what went wrong`() = runBlocking<Unit> {
        val mute = tryOut({ _, _ -> throw IOException("401: wrong key") }, { _, _ -> error("must not listen") })
        assertEquals(VoiceCheck.Failed("The key was refused. Paste it again in Settings, Voice."), mute.talks)
        assertNull(mute.hears)
        assertEquals(VoiceCheck.Failed("No sound came back."), tryOut({ _, _ -> }, { _, _ -> error("must not listen") }).talks)

        val deaf = tryOut({ _, sound -> sound(second) }, { _, failed -> Ear { failed("no access") } })
        assertEquals(VoiceCheck(VoiceCheck.Works, VoiceCheck.Failed("No access.")), deaf)
        assertTrue(tryOut({ _, sound -> sound(second) }, { done, _ -> Ear { done(" ") } }).failed)
    }

    @Test fun `silence from the service ends the test`() = runBlocking<Unit> {
        assertEquals(VoiceCheck.Failed("It didn't answer. Check your phone's internet, then try again."), tryOut({ _, _ -> awaitCancellation() }, { _, _ -> error("must not listen") }, waitMs = 50).talks)
        assertEquals(VoiceCheck.Failed("It didn't answer. Check your phone's internet, then try again."), tryOut({ _, sound -> sound(second) }, { _, _ -> Ear { } }, waitMs = 50).hears)
    }
}
