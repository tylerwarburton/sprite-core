package dev.opencoms.phone

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

class SpeechPressTest {
    /** Runs everything right away, so the order in the tests is the order that happens. */
    private object Now : AbstractExecutorService() {
        override fun execute(command: Runnable) = command.run()
        override fun shutdown() {}
        override fun shutdownNow() = mutableListOf<Runnable>()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    private inner class Fake(val onPartial: (String) -> Unit, val onFinal: (String) -> Unit, val onError: (String) -> Unit) : Listening {
        var bytes = 0
        var finished = false
        override fun audio(pcm: ByteArray) { bytes += pcm.size }
        override fun finish() { finished = true; if (deaf) onError("z") else onFinal("heard $bytes") }
        override fun cancel() {}
    }

    private var deaf = false
    private val opened = mutableListOf<Fake>()
    private val shown = mutableListOf<String>()
    private fun press() = SpeechPress({ p, f, e -> Fake(p, f, e).also { opened += it } }, { shown += it }, timeoutMs = 200, events = Now)

    @Test fun `a dropped connection hears the whole message again`() = runBlocking {
        val p = press()
        p.audio(ByteArray(3_200)); p.audio(ByteArray(3_200))
        opened[0].onPartial("first words")
        opened[0].onError("connection closed")
        p.audio(ByteArray(3_200))
        assertEquals("heard 9600", p.finish().getOrThrow())
        assertEquals(2, opened.size)
        assertTrue(opened[1].finished)
    }

    @Test fun `words already heard survive a second failure`() = runBlocking {
        val p = press()
        p.audio(ByteArray(3_200))
        opened[0].onPartial("first words")
        opened[0].onError("x"); opened[1].onError("y")
        deaf = true
        assertEquals("first words", p.finish().getOrThrow())
    }

    @Test fun `after two failures the end hears everything, also what was said since`() = runBlocking {
        val p = press()
        p.audio(ByteArray(3_200))
        opened[0].onPartial("first words")
        opened[0].onError("x"); opened[1].onError("y")
        p.audio(ByteArray(3_200))
        assertEquals("heard 6400", p.finish().getOrThrow())
        assertEquals(3, opened.size)
    }

    @Test fun `says so when nothing is linked`() = runBlocking {
        val p = SpeechPress({ _, _, _ -> null }, {}, timeoutMs = 200, events = Now)
        p.audio(ByteArray(3_200))
        assertTrue(p.finish().isFailure)
    }
}
