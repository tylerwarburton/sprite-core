package dev.opencoms.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.Recording
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingsTest {
    private fun word(t: String, start: Double, end: Double, who: String = "speaker_0") = """{"text":"$t","start":$start,"end":$end,"type":"word","speaker_id":"$who"},{"text":" ","start":$end,"end":$end,"type":"spacing","speaker_id":"$who"}"""
    private fun body(vararg words: String) = """{"language_code":"en","text":"x","words":[${words.joinToString(",")}]}"""

    @Test fun linesFollowSpeakersAndPauses() {
        val lines = ElevenTranscriber.lines(body(word("Hello", 0.5, 0.9), word("there.", 1.0, 1.4), word("Hi!", 1.6, 1.9, "speaker_3"), word("So", 9.0, 9.2, "speaker_3")))
        assertEquals(listOf(TranscriptLine(500, "Hello there.", 1), TranscriptLine(1_600, "Hi!", 2), TranscriptLine(9_000, "So", 2)), lines)
    }

    @Test fun onePersonNeedsNoLabelAndSilenceGivesNoLines() {
        assertEquals(listOf(TranscriptLine(0, "Note to self", null)), ElevenTranscriber.lines(body(word("Note", 0.0, 0.2), word("to", 0.3, 0.4), word("self", 0.5, 0.6))))
        assertEquals(emptyList<TranscriptLine>(), ElevenTranscriber.lines("""{"text":"","words":[]}"""))
    }

    @Test fun aHighlightBelongsToWhatWasJustSaid() {
        val lines = listOf(TranscriptLine(0, "a"), TranscriptLine(10_000, "b"), TranscriptLine(20_000, "c"))
        fun at(vararg ms: Long) = SavedRecording(Recording("x", 0, 30_000, ms.toList()), lines).highlighted
        assertEquals(setOf(1), at(15_000))
        assertEquals("c had only just begun", setOf(1), at(20_500))
        assertEquals(setOf(0, 2), at(500, 29_000))
        assertTrue(SavedRecording(Recording("x", 0, 1, listOf(5))).highlighted.isEmpty())
    }

    @Test fun sharedTextHasTimesSpeakersAndStars() {
        val r = SavedRecording(Recording("x", 0, 30_000, listOf(15_000)), listOf(TranscriptLine(0, "Hi", 1), TranscriptLine(10_000, "Friday it is", 2)))
        assertEquals("Meeting\n\n[0:00] Speaker 1: Hi\n★ [0:10] Speaker 2: Friday it is", r.asText("Meeting"))
    }

    @Test fun theSoundCanBeSharedUnderAReadableName() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val c = center("share")
        val send = soundToShare(context, c.shelf.sound("share"), c.shelf.all().first { it.id == "share" }.recording)
        @Suppress("DEPRECATION") val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("s", context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() })
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use { it.moveToFirst(); it.getString(0) }
        assertTrue(name, Regex("Recording \\d{4}-\\d\\d-\\d\\d \\d\\d-\\d\\d\\.aac").matches(name))
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test fun asksForSpeakersAndSaysWhyItFailed() = runBlocking {
        val server = MockWebServer().apply { start() }
        val sound = File.createTempFile("rec", ".aac").apply { writeText("sound") }
        server.enqueue(MockResponse().setBody(body(word("Yes", 0.0, 0.2))))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"detail":{"status":"missing_permissions","message":"needs speech_to_text"}}"""))
        val url = server.url("/v1/speech-to-text").toString()
        assertEquals("Yes", ElevenTranscriber.transcribe("k", sound, url).single().text)
        val sent = server.takeRequest()
        assertEquals("k", sent.getHeader("xi-api-key"))
        sent.body.readUtf8().let { b -> assertTrue("diarize" in b && "sound" in b && "scribe_v3" in b) }
        val why = runCatching { ElevenTranscriber.transcribe("k", sound, url) }.exceptionOrNull()
        assertEquals("This key needs access to Speech to Text.", why?.message)
        server.shutdown()
    }

    private fun center(id: String): RecorderCenter {
        val c = RecorderCenter(ApplicationProvider.getApplicationContext(), CoroutineScope(Dispatchers.Unconfined))
        c.shelf.keep(Recording(id, 1_000, 5_000), File.createTempFile("part", ".part").apply { writeText("s") })
        c.reload()
        c.canTranscribe = { true }
        return c
    }

    @Test fun noConnectionIsTriedAgainAndAnythingElseWaitsForThePerson() = runBlocking {
        val c = center("one")
        var tries = 0
        c.transcribe = { tries++; throw UnknownHostException() }
        assertFalse(c.writeAll())
        assertNull(c.all.value.single().problem)
        c.transcribe = { tries++; throw IOException("Out of credits.") }
        assertTrue(c.writeAll()); assertTrue(c.writeAll())
        assertEquals("a paid try isn't repeated", 2, tries)
        assertEquals("Out of credits.", c.all.value.single().problem)
        c.delete("one")
    }

    @Test fun textIsKeptAndDeletingRemovesTheSoundToo() = runBlocking {
        val c = center("two")
        c.transcribe = { listOf(TranscriptLine(0, "Hello")) }
        assertTrue(c.writeAll())
        assertEquals("Hello", c.shelf.all().single().lines!!.single().text)
        // the watch sends it again when it missed the answer
        c.shelf.keep(Recording("two", 1_000, 5_000), File.createTempFile("part", ".part").apply { writeText("s") })
        assertEquals("Hello", c.shelf.all().single().lines!!.single().text)
        c.delete("two")
        assertFalse(c.shelf.sound("two").exists())
        assertTrue(c.shelf.all().isEmpty())
    }
}
