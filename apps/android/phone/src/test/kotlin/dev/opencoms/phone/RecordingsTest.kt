package dev.opencoms.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.Happened
import dev.opencoms.protocol.Place
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.Resumed
import dev.opencoms.protocol.SoundSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
        val lines = ElevenTranscriber.read(body(word("Hello", 0.5, 0.9), word("there.", 1.0, 1.4), word("Hi!", 1.6, 1.9, "speaker_3"), word("So", 9.0, 9.2, "speaker_3"))).lines
        assertEquals(listOf(TranscriptLine(500, "Hello there.", 1, 1_400), TranscriptLine(1_600, "Hi!", 2, 1_900), TranscriptLine(9_000, "So", 2, 9_200)), lines)
    }

    @Test fun onePersonNeedsNoLabelAndSilenceGivesNoLines() {
        assertEquals(listOf(TranscriptLine(0, "Note to self", null, 600)), ElevenTranscriber.read(body(word("Note", 0.0, 0.2), word("to", 0.3, 0.4), word("self", 0.5, 0.6))).lines)
        assertEquals(emptyList<TranscriptLine>(), ElevenTranscriber.read("""{"text":"","words":[]}""").lines)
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
        assertEquals("Meeting\n\n[0:00 · t0] Speaker 1: Hi\n★ [0:10 · t10000] Dana: Friday it is", r.copy(names = mapOf(2 to "Dana")).asText("Meeting") { "t$it" })
    }

    @Test fun theSoundCanBeSharedUnderAReadableName() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val c = center("share")
        val send = soundToShare(context, c.shelf.sound("share"), c.shelf.all().first { it.id == "share" }.recording)
        @Suppress("DEPRECATION") val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("s", context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() })
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use { it.moveToFirst(); it.getString(0) }
        assertTrue(name, Regex("Recording \\d{4}-\\d\\d-\\d\\d \\d\\d-\\d\\d-\\d\\d\\.aac").matches(name))
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        c.delete("share")
    }

    @Test fun namesHeardInTheTalkAreOnlyGuesses() {
        val words = """{"words":[${word("Hi", 0.0, 0.2, "speaker_1")},${word("Yes", 0.4, 0.6, "speaker_0")}],"speaker_names":{"speaker_0":"Dana Kim"}}"""
        val t = ElevenTranscriber.read(words)
        assertEquals("numbered in the order they speak", mapOf(2 to "Dana Kim"), t.guesses)
        val r = SavedRecording(Recording("x", 0), t.lines, guesses = t.guesses)
        assertEquals("Dana Kim?", r.label(2)); assertNull(r.known(2)); assertEquals("Speaker 1", r.label(1))
    }

    @Test fun olderRecordingsCanGetNamesToo() {
        val old = """{"recording":{"id":"old","startedAt":1000,"durationMs":5000,"ended":true},"lines":[{"at":0,"text":"Hi","speaker":1},{"at":900,"text":"Hey","speaker":2}]}"""
        val c = center("old")
        c.shelf.save(Protocol.json.decodeFromString(SavedRecording.serializer(), old)); c.reload()
        c.name("old", 1, "me"); c.name("old", 2, " Dana ")
        val r = c.shelf.all().single { it.id == "old" }
        assertEquals("Me", r.label(1)); assertEquals("Dana", r.label(2)); assertEquals(listOf("Dana"), c.people())
        c.name("old", 1, null)
        assertEquals("Speaker 1", c.shelf.all().single { it.id == "old" }.label(1))
        c.delete("old")
    }

    @Test fun dataSaysWhoWhenAndWhere() {
        val rec = Recording("x", 1_798_207_200_000, 30_000, listOf(15_000), true, listOf(Resumed(9_000, 1_798_210_800_000)), listOf(Place(0, 40.5, -74.25, 12f, 1_798_207_190_000)), "America/New_York", "SM-L500",
            listOf(Happened(Happened.PAUSE, 9_000, 1_798_207_209_000), Happened(Happened.ENDED, 30_000, 1_798_210_821_000, why = "stopped by the person")), SoundSource("MIC", 16_000, 32_000, effects = listOf("automatic gain")))
        val r = SavedRecording(rec, listOf(TranscriptLine(0, "Hi", 1, 400), TranscriptLine(10_000, "Friday it is", 2, 11_000)), names = mapOf(2 to "Dana"), me = setOf(1))
        val d = r.asData(ElevenTranscriber.read(body(word("Hi", 0.0, 0.4))).raw!!.let { Protocol.json.parseToJsonElement(it).jsonObject })
        fun JsonObject.s(k: String) = get(k)!!.jsonPrimitive.content
        assertEquals("2026-12-25T09:00:00-05:00", d.s("startedAt"))
        val last = d["lines"]!!.jsonArray[1].jsonObject
        assertEquals("an hour's pause before it", "2026-12-25T10:00:01-05:00", last.s("time"))
        assertEquals("Dana", last.s("name")); assertEquals("true", last.s("highlight")); assertEquals("40.5", last.s("lat"))
        assertEquals("true", d["speakers"]!!.jsonArray[0].jsonObject.s("me"))
        assertEquals("measured before it began", "2026-12-25T08:59:50-05:00", d["places"]!!.jsonArray[0].jsonObject.s("time"))
        assertEquals("2026-12-25T09:00:09-05:00", d["events"]!!.jsonArray[0].jsonObject.s("time")); assertEquals("stopped by the person", d["events"]!!.jsonArray[1].jsonObject.s("why"))
        assertEquals("automatic gain", d["recordedWith"]!!.jsonObject["effects"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("Hi", d["words"]!!.jsonArray[0].jsonObject.s("text"))
    }

    @Test fun allOfThemFitInOneFile() {
        val c = center("zip")
        val out = java.io.ByteArrayOutputStream()
        writeAllTo(c.shelf, c.shelf.all().filter { it.id == "zip" }, out)
        val files = mutableMapOf<String, String>()
        java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { z -> generateSequence { z.nextEntry }.forEach { files[it.name.substringAfterLast('/').let { n -> if (n.startsWith("Recording")) n.substringAfterLast('.') else n }] = z.readBytes().decodeToString() } }
        assertEquals("s", files["aac"])
        assertTrue(files.toString(), "\"id\":\"zip\"" in files.getValue("json"))
        assertEquals("what is here stays as it is", 0, readAllFrom(c.shelf, out.toByteArray().inputStream()))
        c.delete("zip")
    }

    @Test fun aSavedFileBringsEverythingBack() {
        val c = center("back")
        c.transcribe = { WrittenDown(listOf(TranscriptLine(0, "Hello")), raw = "{}") }
        runBlocking { c.writeAll() }
        c.name("back", 1, "Dana")
        val before = c.shelf.all().single { it.id == "back" }
        c.shelf.facts("back").writeText("{\"new\":1}")
        val out = java.io.ByteArrayOutputStream()
        writeAllTo(c.shelf, listOf(before), out)
        c.delete("back")
        assertEquals(1, readAllFrom(c.shelf, out.toByteArray().inputStream()))
        assertEquals(before, c.shelf.all().single { it.id == "back" })
        assertEquals("s", c.shelf.sound("back").readText()); assertEquals("{}", c.shelf.words("back").readText())
        assertEquals("{\"new\":1}", c.shelf.facts("back").readText())
        c.delete("back")
    }

    @Test fun textComesBackWithoutItsSoundButNothingFromABrokenFile() {
        val c = center("mute")
        c.transcribe = { WrittenDown(listOf(TranscriptLine(0, "Hello"))) }
        runBlocking { c.writeAll() }
        val whole = java.io.ByteArrayOutputStream().also { writeAllTo(c.shelf, c.shelf.all().filter { it.id == "mute" }, it) }.toByteArray()
        c.shelf.sound("mute").delete()
        val out = java.io.ByteArrayOutputStream()
        assertEquals("says so", 1, writeAllTo(c.shelf, c.shelf.all().filter { it.id == "mute" }, out))
        c.delete("mute")
        for (cut in whole.indices step 7) if (runCatching { readAllFrom(c.shelf, whole.copyOf(cut).inputStream()) }.isSuccess) break
        // Whatever was cut, it's either whole or not there.
        if (c.shelf.has("mute")) assertEquals("s", c.shelf.sound("mute").readText())
        c.delete("mute")
        assertEquals(1, readAllFrom(c.shelf, out.toByteArray().inputStream()))
        assertEquals("Hello", c.shelf.all().single { it.id == "mute" }.lines!!.single().text)
        c.delete("mute")
    }

    @Test fun asksForSpeakersAndSaysWhyItFailed() = runBlocking {
        val server = MockWebServer().apply { start() }
        val sound = File.createTempFile("rec", ".aac").apply { writeText("sound") }
        server.enqueue(MockResponse().setBody(body(word("Yes", 0.0, 0.2))))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"detail":{"status":"missing_permissions","message":"needs speech_to_text"}}"""))
        val url = server.url("/v1/speech-to-text").toString()
        ElevenTranscriber.transcribe("k", sound, url).let { assertEquals("Yes", it.lines.single().text); assertEquals("scribe_v3", it.by?.model) }
        val sent = server.takeRequest()
        assertEquals("k", sent.getHeader("xi-api-key"))
        sent.body.readUtf8().let { b -> assertTrue("diarize" in b && "sound" in b && "scribe_v3" in b && "infer_speaker_names" in b) }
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
        c.transcribe = { WrittenDown(listOf(TranscriptLine(0, "Hello")), raw = "{}") }
        assertTrue(c.writeAll())
        assertTrue(c.shelf.words("two").exists())
        assertEquals("Hello", c.shelf.all().single().lines!!.single().text)
        // the watch sends it again when it missed the answer
        c.shelf.keep(Recording("two", 1_000, 5_000), File.createTempFile("part", ".part").apply { writeText("s") })
        assertEquals("Hello", c.shelf.all().single().lines!!.single().text)
        c.delete("two")
        assertFalse(c.shelf.sound("two").exists() || c.shelf.words("two").exists())
        assertTrue(c.shelf.all().isEmpty())
    }

    @Test fun soundWithABrokenPageIsNotLost() {
        val dir = java.nio.file.Files.createTempDirectory("rec").toFile()
        val files = dev.opencoms.ui.RecordingFiles(dir)
        File(dir, "a.aac").writeText("sound"); File(dir, "a.json").writeText("{\"id\":\"a")
        File(dir, "b.aac").writeText("sound")
        File(dir, "c.aac").writeText("sound"); File(dir, "d.aac").writeText("")
        val found = files.waiting(running = "c")
        assertEquals(setOf("a", "b"), found.map { it.id }.toSet())
        assertTrue(found.all { it.ended && it.events.single().why == "cut off" })
        assertEquals("the same the next time", found.toSet(), files.waiting(running = "c").toSet())
    }
}
