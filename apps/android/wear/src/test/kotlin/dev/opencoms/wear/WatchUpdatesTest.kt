package dev.opencoms.wear

import dev.opencoms.protocol.AppFile
import dev.opencoms.protocol.AppRelease
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class WatchUpdatesTest {
    private val app = ByteArray(200_000) { (it % 251).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(app).joinToString("") { "%02x".format(it) }
    private val file = AppFile("https://example.invalid/watch.apk", sha, app.size.toLong())
    private val release = AppRelease("0.1.120", 120, file, file)

    @Test fun offersOnlyANewerApp() {
        assertEquals("Update to 0.1.120", updateLabel(UpdateStep.Idle, release, 119))
        assertNull(updateLabel(UpdateStep.Idle, release, 120))
        assertNull(updateLabel(UpdateStep.Idle, release, 121))
        assertNull(updateLabel(UpdateStep.Idle, null, 119))
        assertEquals("Update to 0.1.120", updateLabel(UpdateStep.Failed("no"), release, 119))
        assertEquals("Downloading 42%", updateLabel(UpdateStep.Downloading(0.425f), release, 119))
        assertEquals("Installing…", updateLabel(UpdateStep.Installing, release, 119))
    }

    @Test fun takesOnlyThePublishedFile() {
        val out = ByteArrayOutputStream()
        var last = 0f
        copyChecked(app.inputStream(), out, file) { last = it }
        assertArrayEquals(app, out.toByteArray())
        assertEquals(1f, last, 0f)
        val changed = app.copyOf().also { it[100]++ }
        assertThrows(WrongFile::class.java) { copyChecked(changed.inputStream(), ByteArrayOutputStream(), file) {} }
        assertThrows(WrongFile::class.java) { copyChecked((app + 1).inputStream(), ByteArrayOutputStream(), file) {} }
        assertThrows(WrongFile::class.java) { copyChecked(app.copyOf(100).inputStream(), ByteArrayOutputStream(), file) {} }
    }
}
