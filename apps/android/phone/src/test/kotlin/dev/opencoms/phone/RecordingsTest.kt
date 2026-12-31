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

    @Test fun onlyNamesTheTalkBacksUpAreSuggested() {
        fun talk(vararg l: Pair<Int, String>) = l.mapIndexed { i, (who, text) -> TranscriptLine(i * 1_000L, text, who) }
        fun check(want: Map<Int, String>, guesses: Map<Int, String>, vararg l: Pair<Int, String>) = assertEquals(want, ElevenTranscriber.likely(guesses, talk(*l)))
        check(mapOf(1 to "Dana Kim"), mapOf(1 to "Dana Kim"), 1 to "Hi, I’m Dana.", 2 to "Hello.")
        check(mapOf(2 to "Sam"), mapOf(2 to "Sam"), 1 to "What do you think, Sam?", 2 to "Fine.")
        check(emptyMap(), mapOf(1 to "Sam"), 1 to "What do you think, Sam?", 2 to "Fine.")
        check(emptyMap(), mapOf(3 to "Sam"), 1 to "Sam called.", 2 to "Oh.", 3 to "Lunch?")
        check(emptyMap(), mapOf(2 to "Sam"), 1 to "The same again.", 2 to "Fine.")
        check(emptyMap(), mapOf(1 to "Sam", 3 to "Sam"), 1 to "Yes.", 2 to "Sam?", 3 to "Yes.")
        check(mapOf(2 to "José"), mapOf(2 to "José"), 1 to "¿Y tú?", 2 to "Me llamo José.")
    }

    @Test fun linesFollowSpeakersAndPauses() {
        val lines = ElevenTranscriber.read(body(word("Hello", 0.5, 0.9), word("there.", 1.0, 1.4), word("Hi!", 1.6, 1.9, "speaker_3"), word("So", 9.0, 9.2, "speaker_3"))).lines
        assertEquals(listOf(TranscriptLine(500, "Hello there.", 1, 1_400), TranscriptLine(1_600, "Hi!", 2, 1_900), TranscriptLine(9_000, "So", 2, 9_200)), lines)
    }

    @Test fun onePersonNeedsNoLabelAndSilenceGivesNoLines() {
        assertEquals(listOf(TranscriptLine(0, "Note to self", null, 600)), ElevenTranscriber.read(body(word("Note", 0.0, 0.2), word("to", 0.3, 0.4), word("self", 0.5, 0.6))).lines)
        assertEquals(emptyList<TranscriptLine>(), ElevenTranscriber.read("""{"text":"","words":[]}""").lines)
    }

    @Test fun aPauseSplitsLinesAndHighlights() {
        val words = body(word("See", 9.0, 9.4), word("you.", 9.6, 9.98), word("Back", 9.97, 10.3), word("again.", 10.4, 10.8))
        val lines = ElevenTranscriber.read(words, listOf(10_000)).lines
        assertEquals(listOf(TranscriptLine(9_000, "See you.", null, 9_980), TranscriptLine(10_000, "Back again.", null, 10_800)), lines)
        assertEquals(setOf(1), SavedRecording(Recording("x", 0, 30_000, listOf(10_500), resumed = listOf(Resumed(10_000, 3_600_000))), lines).highlighted)
    }

    @Test fun anAnswerThatMakesNoSenseIsAskedForOnlyOnce() {
        val c = center("odd")
        var asked = 0
        c.transcribe = { asked++; ElevenTranscriber.read("<html>") }
        runBlocking { c.writeAll(); c.writeAll() }
        assertEquals(1, asked)
        assertTrue(c.all.value.single { it.id == "odd" }.problem!!.contains("can't read"))
        c.delete("odd")
    }

    @Test fun aBrokenPageOnTheShelfIsWrittenAgain() {
        val dir = java.nio.file.Files.createTempDirectory("shelf").toFile()
        val shelf = RecordingShelf(dir)
        File(dir, "a.aac").writeText("s"); File(dir, "a.json").writeText("{\"rec")
        shelf.facts("a").writeText("""{"recording":{"id":"a","startedAt":77},"bytes":1}"""); shelf.words("a").writeText(body(word("Hi", 0.0, 0.4)))
        File(dir, "b.aac").writeText("s")
        shelf.rescue()
        assertEquals(setOf("a", "b"), shelf.all().map { it.id }.toSet())
        shelf.all().single { it.id == "a" }.let { assertEquals(77L, it.recording.startedAt); assertEquals("Hi", it.lines!!.single().text) }
    }

    @Test fun anOldListNeitherLosesANameNorPaysTwice() {
        val c = center("stale")
        val before = c.all.value
        var asked = 0
        c.transcribe = { asked++; WrittenDown(listOf(TranscriptLine(0, "Hello"))) }
        fun old() = RecorderCenter::class.java.getDeclaredField("_all").apply { isAccessible = true }.get(c).let { @Suppress("UNCHECKED_CAST") (it as kotlinx.coroutines.flow.MutableStateFlow<List<SavedRecording>>).value = before }
        runBlocking { c.writeAll() }; old(); runBlocking { c.writeAll() }
        assertEquals(1, asked)
        old(); c.name("stale", 1, "Dana")
        assertEquals("Hello", c.shelf.page("stale")!!.lines!!.single().text)
        c.delete("stale")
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
        val t = r.copy(names = mapOf(2 to "Dana")).asText()
        assertTrue(t, "] S1: Hi\n[0:10 | " in t && t.trimEnd().endsWith("] Dana: Friday it is\n★1 (highlight tapped here)"))
        assertTrue(t, "- S2: Dana (confirmed). 3 words." in t && "- S1: unknown" in t)
    }

    @Test fun sharedTextExplainsTheGaps() {
        val rec = Recording(
            "x", 1_798_207_200_000, 60_000, ended = true, resumed = listOf(Resumed(20_000, 1_798_210_800_000)), zone = "America/New_York",
            places = listOf(Place(0, 40.5, -74.25, 12f, 1_798_207_200_000), Place(20_000, 41.0, -75.0, null, 1_798_209_000_000)),
            events = listOf(Happened(Happened.SILENCED, 30_000, 1_798_210_810_000), Happened(Happened.HEARD, 40_000, 1_798_210_820_000), Happened(Happened.ENDED, 60_000, 1_798_210_840_000, why = "microphone error")),
        )
        val laugh = Protocol.json.parseToJsonElement("""{"words":[{"text":"(laughs)","start":2.0,"end":3.0,"type":"audio_event"}]}""").jsonObject
        val t = SavedRecording(rec, listOf(TranscriptLine(0, "Hi", 1), TranscriptLine(21_000, "Back", 2)), guesses = mapOf(2 to "Dana")).asText(laugh)
        listOf(
            "# Recording, Friday, December 25, 2026, 9:00:00 AM to 10:00:40 AM (America/New_York)", "It ended early: microphone error.",
            "Maybe Dana", "- Part 1: 9:00:00 AM to 9:00:20 AM, sound 0:00 to 0:20, at 40.50000, -74.25000 (within 12 m)", "sound 0:20 to 1:00, place not known",
            "S1: Hi\n(laughs)\n--- paused 9:00:20 AM to 10:00:00 AM, nothing recorded ---\n[0:21 | 10:00:01 AM] S2: Back\n--- the microphone was taken away", "microphone is back at 10:00:20 AM",
        ).forEach { assertTrue("$it\nnot in\n$t", it in t) }
    }

    @Test fun theSoundCanBeSharedUnderAReadableName() {
        freshFileProvider()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val c = center("share")
        val send = soundToShare(context, c.shelf.sound("share"), c.shelf.all().first { it.id == "share" })
        @Suppress("DEPRECATION") val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("s", context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() })
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use { it.moveToFirst(); it.getString(0) }
        assertTrue(name, Regex("Recording \\d{4}-\\d\\d-\\d\\d \\d\\d-\\d\\d-\\d\\d\\.aac").matches(name))
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val named = soundToShare(context, c.shelf.sound("share"), c.shelf.page("share")!!.copy(title = " Q3: plan/budget… " + "😀".repeat(40)))
        @Suppress("DEPRECATION") val called = context.contentResolver.query(named.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use { it.moveToFirst(); it.getString(0) }
        assertTrue(called, Regex("Recording [-0-9 ]+ Q3 plan budget… (😀)+\\.aac").matches(called))
        c.delete("share")
    }

    @Test fun namesHeardInTheTalkAreOnlyGuesses() {
        val words = """{"words":[${word("Dana?", 0.0, 0.2, "speaker_1")},${word("Yes", 0.4, 0.6, "speaker_0")}],"speaker_names":{"speaker_0":"Dana Kim"}}"""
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
        assertEquals("Dana", last.s("name")); assertEquals("true", last.s("highlight")); assertEquals("40.5", d["lines"]!!.jsonArray[0].jsonObject.s("lat"))
        assertEquals("after the pause it may be anywhere", null, last["lat"])
        assertEquals("true", d["speakers"]!!.jsonArray[0].jsonObject.s("me"))
        assertEquals("measured before it began", "2026-12-25T08:59:50-05:00", d["places"]!!.jsonArray[0].jsonObject.s("time"))
        assertEquals("2026-12-25T09:00:09-05:00", d["events"]!!.jsonArray[0].jsonObject.s("time")); assertEquals("stopped by the person", d["events"]!!.jsonArray[1].jsonObject.s("why"))
        assertEquals("automatic gain", d["recordedWith"]!!.jsonObject["effects"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("in a file of their own", null, d["words"])
    }

    @Test fun aLineCanGoToSomeoneElse() {
        val c = center("fix")
        c.transcribe = { WrittenDown(listOf(TranscriptLine(0, "Hi", 1), TranscriptLine(1_000, "Hello", 2))) }
        runBlocking { c.writeAll() }
        fun lines() = c.shelf.all().single { it.id == "fix" }.lines!!
        c.correct("fix", 1, 3); c.correct("fix", 1, 1)
        assertEquals("still says what was heard first", TranscriptLine(1_000, "Hello", 1, heard = 2), lines()[1])
        c.correct("fix", 1, 2)
        assertEquals(TranscriptLine(1_000, "Hello", 2), lines()[1])
        c.delete("fix")
    }

    @Test fun allOfThemFitInOneFile() {
        val c = center("zip")
        val out = java.io.ByteArrayOutputStream()
        writeAllTo(c.shelf, c.shelf.all().filter { it.id == "zip" }, out)
        val files = mutableMapOf<String, String>()
        java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { z -> generateSequence { z.nextEntry }.forEach { files[it.name.substringAfterLast('/').let { n -> if (n.startsWith("Recording")) n.substringAfterLast('.') else n }] = z.readBytes().decodeToString() } }
        assertEquals("s", files["aac"])
        assertTrue(files.toString(), "\"id\": \"zip\"" in files.getValue("json") && files.getValue("txt").startsWith("# Recording"))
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
        ElevenTranscriber.transcribe("k", sound, url = url).let { assertEquals("Yes", it.lines.single().text); assertEquals("scribe_v3", it.by?.model) }
        val sent = server.takeRequest()
        assertEquals("k", sent.getHeader("xi-api-key"))
        sent.body.readUtf8().let { b -> assertTrue("diarize" in b && "sound" in b && "scribe_v3" in b && "infer_speaker_names" in b) }
        val why = runCatching { ElevenTranscriber.transcribe("k", sound, url = url) }.exceptionOrNull()
        assertEquals("This key needs access to Speech to Text.", why?.message)
        server.shutdown()
    }

    @Test fun theGooglePlayBuildKeepsTheRecorderOff() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        fun open(offered: Boolean) = RecorderCenter(context, CoroutineScope(Dispatchers.Unconfined), offered)
        open(true).turn(true)
        assertTrue(open(true).on.value)
        val play = open(false)
        assertFalse(play.on.value)
        play.turn(true)
        assertFalse(play.on.value)
        open(true).turn(false)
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
        c.transcribe = { tries++; throw Told("Out of credits.") }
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
