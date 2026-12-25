package dev.opencoms.wear

import dev.opencoms.protocol.Recording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordingFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val files by lazy { RecordingFiles(tmp.root) }

    private fun record(r: Recording, bytes: Int = 10) {
        files.save(r)
        files.sound(r.id).writeBytes(ByteArray(bytes))
    }

    @Test fun oldestFirstWithoutTheRunningOne() {
        record(Recording("b", 2_000, 5, ended = true)); record(Recording("a", 1_000, 5, ended = true)); record(Recording("now", 3_000))
        assertEquals(listOf("a", "b"), files.waiting(running = "now").map { it.id })
    }

    /** The battery died: the sound is there, only its end was never written. */
    @Test fun aRecordingThatWasCutOffIsKept() {
        record(Recording("a", 1_000_000, marks = listOf(4_000)))
        files.sound("a").setLastModified(1_060_000)
        val r = files.waiting().single()
        assertEquals(60_000L, r.durationMs)
        assertEquals(listOf(4_000L), r.marks)
        assertTrue(r.ended)
    }

    @Test fun nothingRecordedLeavesNothingBehind() {
        record(Recording("a", 1_000), bytes = 0)
        assertTrue(files.waiting().isEmpty())
        assertFalse(files.sound("a").exists())
    }
}
