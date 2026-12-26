package dev.opencoms.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread

class RecorderWireTest {
    @get:Rule val tmp = TemporaryFolder()
    private val rec = Recording("a-1", 1_000, 60_000, listOf(5_000, 30_000), ended = true)
    private val sound = ByteArray(100_000) { (it * 7).toByte() }

    /** Runs both ends against each other. Returns what the watch was told, and how many bytes it sent. */
    private fun move(dir: File, keep: (Recording, File, String) -> Unit): Pair<Boolean, Int> {
        val file = tmp.newFile().apply { writeBytes(sound) }
        val toPhone = PipedOutputStream(); val atPhone = PipedInputStream(toPhone, 4_096)
        val toWatch = PipedOutputStream(); val atWatch = PipedInputStream(toWatch, 4_096)
        var sent = 0
        val counting = object : java.io.OutputStream() {
            override fun write(b: Int) { sent++; toPhone.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) { sent += len; toPhone.write(b, off, len) }
            override fun flush() = toPhone.flush()
        }
        val phone = thread { runCatching { toWatch.use { AudioLane.receive(dir, atPhone, it, keep) } } }
        val ok = AudioLane.send(rec, file, atWatch, counting)
        phone.join(5_000)
        return ok to sent
    }

    @Test fun wholeRecordingArrives() {
        var got: Recording? = null
        val dir = tmp.newFolder()
        val (ok, _) = move(dir) { r, f, _ -> got = r; assertArrayEquals(sound, f.readBytes()) }
        assertTrue(ok)
        assertEquals(rec, got)
    }

    @Test fun goesOnWhereItBrokeOff() {
        val dir = tmp.newFolder()
        File(dir, "a-1.part").writeBytes(sound.copyOf(90_000))
        val (ok, sent) = move(dir) { _, f, _ -> assertArrayEquals(sound, f.readBytes()) }
        assertTrue(ok)
        assertTrue("sent $sent", sent < 11_000)
    }

    @Test fun damagedSoundIsSentAgain() {
        val dir = tmp.newFolder()
        File(dir, "a-1.part").writeBytes(sound.copyOf(90_000).also { it[5]++ })
        assertFalse(move(dir) { _, _, _ -> error("damaged") }.first)
        val (ok, sent) = move(dir) { _, f, _ -> assertArrayEquals(sound, f.readBytes()) }
        assertTrue(ok); assertTrue("all of it", sent >= sound.size)
    }

    @Test(timeout = 10_000) fun aSilentOtherSideIsGivenUp() {
        val file = tmp.newFile().apply { writeBytes(sound) }
        val end = PipedOutputStream(); val never = PipedInputStream(end)
        val r = runCatching { AudioLane.watched(never, ByteArrayOutputStream(), close = { end.close() }, quietMs = 200) { i, o -> AudioLane.send(rec, file, i, o) } }
        assertFalse(r.getOrDefault(false))
    }

    @Test fun watchKeepsItsCopyWhenThePhoneCantSave() {
        val (ok, _) = move(tmp.newFolder()) { _, _, _ -> error("disk full") }
        assertFalse(ok)
    }

    @Test fun whatANewerWatchSaysIsKept() {
        val offer = """{"recording":{"id":"a-1","startedAt":1000,"mood":"new"},"bytes":1}"""
        var said = ""
        AudioLane.receive(tmp.newFolder(), ByteArrayInputStream("$offer\n!".toByteArray()), ByteArrayOutputStream()) { _, _, s -> said = s }
        assertEquals(offer, said)
    }

    @Test fun breakingOffKeepsWhatArrived() {
        val dir = tmp.newFolder()
        val offer = Protocol.json.encodeToString(AudioOffer.serializer(), AudioOffer(rec, sound.size.toLong())) + "\n"
        val r = runCatching { AudioLane.receive(dir, ByteArrayInputStream(offer.toByteArray() + sound.copyOf(40_000)), ByteArrayOutputStream()) { _, _, _ -> error("not whole") } }
        assertTrue(r.exceptionOrNull() is java.io.EOFException)
        assertEquals(40_000L, File(dir, "a-1.part").length())
    }

    @Test fun idsCantLeaveTheFolder() {
        assertTrue(rec.safe)
        assertFalse(rec.copy(id = "../x").safe)
        assertFalse(rec.copy(id = "").safe)
    }

    @Test fun pausesDontCount() {
        val n = RecordingNow(rec, elapsedMs = 10_000, since = 500)
        assertEquals(12_000L, n.at(2_500))
        assertEquals(10_000L, n.copy(paused = true).at(2_500))
        assertEquals("another clock can be a little behind", 10_000L, n.at(400))
    }

    @Test fun everyMomentHasItsTimeAndPlace() {
        val home = Place(2_000, 1.0, 2.0); val away = Place(40_000, 3.0, 4.0)
        val r = rec.copy(resumed = listOf(Resumed(10_000, 500_000)), places = listOf(home, away))
        assertEquals(6_000L, r.timeOf(5_000))
        assertEquals("the pause is on the clock, not in the sound", 505_000L, r.timeOf(15_000))
        assertEquals(home, r.placeOf(0)); assertEquals(home, r.placeOf(9_999)); assertEquals(away, r.placeOf(40_000))
        assertEquals("the first fix after the pause, just before it came", away, r.placeOf(10_000))
        val road = Place(10_000, 5.0, 6.0, time = 400_000)
        assertEquals("one from the pause isn't where it went on", null, r.copy(places = listOf(home, road)).placeOf(10_000))
        assertEquals(null, rec.placeOf(0))
        assertEquals("a fix that came much later says nothing about the start", null, rec.copy(places = listOf(home.copy(at = 3_000_000))).placeOf(0))
        assertEquals("one from before there were places", rec, Protocol.json.decodeFromString(Recording.serializer(), """{"id":"a-1","startedAt":1000,"durationMs":60000,"marks":[5000,30000],"ended":true}"""))
    }

    @Test fun soundKnowsHowLongItIs() {
        // 16 kHz: a frame is 64 ms
        val size = 20
        val frame = byteArrayOf(-1, 0xf1.toByte(), (1 shl 6 or (8 shl 2)).toByte(), 0x40, (size shr 3).toByte(), (size and 7 shl 5).toByte(), 0) + ByteArray(size - 7)
        val f = tmp.newFile().apply { writeBytes(frame + frame + frame + frame.copyOf(4)) }
        assertEquals(192L, adtsMillis(f))
        assertEquals(0L, adtsMillis(tmp.newFile().apply { writeBytes(ByteArray(50)) }))
    }

    @Test fun clockShowsHoursOnlyWhenThereAreAny() {
        assertEquals("0:07", clock(7_900))
        assertEquals("12:34", clock(754_000))
        assertEquals("1:02:03", clock(3_723_000))
    }
}
