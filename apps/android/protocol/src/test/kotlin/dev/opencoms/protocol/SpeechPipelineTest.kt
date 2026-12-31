package dev.opencoms.protocol

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class SpeechPipelineTest {
    private val log = mutableListOf<String>()
    private val out = object : AudioOut {
        override suspend fun write(pcm: ByteArray) { log += "audio:" + String(pcm) }
        override suspend fun drain() { delay(100); log += "drained" }
        override fun stop() {}
    }

    private val reasons = mutableListOf<String?>()

    private fun TestScope.pipeline(source: SpeechSource) = SpeechPipeline(
        backgroundScope, source, out, builtIn = { log += "builtin:$it" }, onPlaying = { log += "playing:${it?.index}" }, firstAudioTimeoutMs = 1_000,
        onFallback = { reasons += it },
    )

    private fun piece(i: Int, text: String) = SpeechPipeline.Piece("claude", text, "talking", i)

    @Test fun `plays pieces in order and reports the end once`() = runTest {
        val p = pipeline { _, text, onAudio -> onAudio(text.toByteArray()) }
        p.speak(listOf(piece(0, "ab"), piece(1, "cd")), append = false)
        log.clear()
        advanceTimeBy(500); runCurrent()
        assertEquals(listOf("playing:0", "audio:ab", "drained", "playing:1", "audio:cd", "drained", "playing:null"), log)
    }

    @Test fun `append queues behind what is playing`() = runTest {
        val p = pipeline { _, text, onAudio -> onAudio(text.toByteArray()) }
        p.speak(listOf(piece(0, "ab")), append = false)
        advanceTimeBy(50); runCurrent()
        p.speak(listOf(piece(0, "cd")), append = true)
        advanceTimeBy(500); runCurrent()
        assertEquals(listOf("audio:ab", "drained", "audio:cd", "drained"), log.filter { !it.startsWith("playing") })
    }

    @Test fun `a new reply interrupts the old one`() = runTest {
        val p = pipeline { _, text, onAudio -> onAudio(text.toByteArray()) }
        p.speak(listOf(piece(0, "ab"), piece(1, "xx")), append = false)
        advanceTimeBy(50); runCurrent()
        p.speak(listOf(piece(0, "cd")), append = false)
        advanceTimeBy(500); runCurrent()
        assertEquals(listOf("audio:ab", "audio:cd"), log.filter { it.startsWith("audio") })
    }

    @Test fun `falls back to the built-in voice when the source fails or hangs`() = runTest {
        val p = pipeline { _, text, _ -> if (text == "fail") error("no key") else awaitCancellation() }
        p.speak(listOf(piece(0, "fail"), piece(1, "hang")), append = false)
        advanceTimeBy(3_000); runCurrent()
        assertEquals(listOf("builtin:fail", "builtin:hang"), log.filter { it.startsWith("builtin") })
        assertEquals(listOf<String?>("no key", "no sound in time"), reasons)
    }

    @Test fun `waits only once for a source that hangs`() = runTest {
        val p = pipeline { _, _, _ -> awaitCancellation() }
        p.speak(listOf(piece(0, "a"), piece(1, "b"), piece(2, "c")), append = false)
        advanceTimeBy(1_300); runCurrent()
        assertEquals(listOf("builtin:a", "builtin:b", "builtin:c"), log.filter { it.startsWith("builtin") })
    }

    @Test fun `samples split across chunks are put back together`() {
        val a = SampleAligner()
        assertContentEquals(byteArrayOf(1, 2), a.align(byteArrayOf(1, 2, 3)))
        assertContentEquals(byteArrayOf(3, 4), a.align(byteArrayOf(4)))
        assertContentEquals(byteArrayOf(), a.align(byteArrayOf(5)))
        assertContentEquals(byteArrayOf(5, 6, 7, 8), a.align(byteArrayOf(6, 7, 8)))
    }
}
