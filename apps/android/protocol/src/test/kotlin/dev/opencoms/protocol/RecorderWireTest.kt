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
    private fun move(dir: File, keep: (Recording, File) -> Unit): Pair<Boolean, Int> {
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
        val (ok, _) = move(dir) { r, f -> got = r; assertArrayEquals(sound, f.readBytes()) }
        assertTrue(ok)
        assertEquals(rec, got)
    }

    @Test fun goesOnWhereItBrokeOff() {
        val dir = tmp.newFolder()
        File(dir, "a-1.part").writeBytes(sound.copyOf(90_000))
        val (ok, sent) = move(dir) { _, f -> assertArrayEquals(sound, f.readBytes()) }
        assertTrue(ok)
        assertTrue("sent $sent", sent < 11_000)
    }

    @Test fun watchKeepsItsCopyWhenThePhoneCantSave() {
        val (ok, _) = move(tmp.newFolder()) { _, _ -> error("disk full") }
        assertFalse(ok)
    }

    @Test fun breakingOffKeepsWhatArrived() {
        val dir = tmp.newFolder()
        val offer = Protocol.json.encodeToString(AudioOffer.serializer(), AudioOffer(rec, sound.size.toLong())) + "\n"
        val r = runCatching { AudioLane.receive(dir, ByteArrayInputStream(offer.toByteArray() + sound.copyOf(40_000)), ByteArrayOutputStream()) { _, _ -> error("not whole") } }
        assertTrue(r.exceptionOrNull() is java.io.EOFException)
        assertEquals(40_000L, File(dir, "a-1.part").length())
    }

    @Test fun idsCantLeaveTheFolder() {
        assertTrue(rec.safe)
        assertFalse(rec.copy(id = "../x").safe)
        assertFalse(rec.copy(id = "").safe)
    }

    @Test fun clockShowsHoursOnlyWhenThereAreAny() {
        assertEquals("0:07", clock(7_900))
        assertEquals("12:34", clock(754_000))
        assertEquals("1:02:03", clock(3_723_000))
    }
}
