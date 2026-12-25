package dev.opencoms.phone

import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.RecorderNow
import dev.opencoms.protocol.RecordingNow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Test branch only: prints what happens instead of asserting. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecorderProbe {
    private fun center(n: Int): RecorderCenter {
        val c = RecorderCenter(ApplicationProvider.getApplicationContext(), CoroutineScope(Dispatchers.Unconfined))
        c.shelf.all().forEach { c.shelf.delete(it.id) }
        repeat(n) { i -> c.shelf.keep(Recording("r$i", 1_000L + i, 5_000), File.createTempFile("part", ".part").apply { writeText("s") }) }
        c.reload()
        c.canTranscribe = { true }
        return c
    }

    @Test fun reloadWhileNaming() {
        val c = center(40)
        val stop = AtomicBoolean()
        val t = List(2) { thread { while (!stop.get()) c.reload() } }
        var lost = 0
        for (i in 0 until 40) for (s in 1..5) c.name("r$i", s, "N$s")
        stop.set(true); t.forEach { it.join() }
        for (r in c.shelf.all()) lost += 5 - r.names.size
        println("PROBE names given 200, lost on disk after reloads in between: $lost")
    }

    @Test fun reloadWhileWriting() = runBlocking {
        val c = center(40)
        val stop = AtomicBoolean(); val paid = AtomicInteger()
        c.transcribe = { paid.incrementAndGet(); WrittenDown(listOf(TranscriptLine(0, "Hello")), raw = "{}") }
        val t = List(2) { thread { while (!stop.get()) c.reload() } }
        c.writeAll()
        stop.set(true); t.forEach { it.join() }
        println("PROBE recordings 40, transcriptions paid: ${paid.get()}")
    }

    @Test fun oddAnswer() = runBlocking {
        val c = center(1); var tries = 0
        c.transcribe = { tries++; ElevenTranscriber.read("<html>") }
        repeat(3) { println("PROBE odd answer: writeAll gives ${runCatching { c.writeAll() }}, problem saved: ${c.shelf.all().single().problem}, paid tries $tries") }
        c.transcribe = { throw java.net.SocketException("Software caused connection abort") }
        c.writeAll(); println("PROBE Wi-Fi changes during the upload: shown to the person: ${c.shelf.all().single().problem}")
        c.again("r0"); c.transcribe = { throw java.net.SocketTimeoutException("timeout") }
        c.again("r0"); println("PROBE answer takes too long: shown: ${c.shelf.all().single().problem}")
    }

    @Test fun travelled() {
        val was = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Tokyo"))
        val r = SavedRecording(Recording("x", 1_798_207_200_000, 9_000, zone = "America/New_York"), listOf(TranscriptLine(0, "Hi")))
        println("PROBE recorded 9:00 AM in New York, text shared in Tokyo: " + textToShare(ApplicationProvider.getApplicationContext(), center(0).shelf, r).getStringExtra(android.content.Intent.EXTRA_TEXT)!!.replace("\n", " | "))
        java.util.TimeZone.setDefault(was)
    }
}
