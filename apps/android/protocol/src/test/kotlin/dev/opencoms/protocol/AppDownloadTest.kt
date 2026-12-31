package dev.opencoms.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

class AppDownloadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app = ByteArray(200_000) { (it % 251).toByte() }
    private val file = published(app)
    private val dir by lazy { File(tmp.root, "update") }
    private val download by lazy { AppDownload(dir) }

    /** What the server was asked for: how much was there already. */
    private val asked = mutableListOf<Long>()

    private fun published(bytes: ByteArray) =
        AppFile("https://example.invalid/app.apk", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }, bytes.size.toLong())

    private fun server(bytes: ByteArray, resumes: Boolean = true) = { have: Long ->
        asked += have
        val from = if (resumes) have.toInt() else 0
        AppDownload.Answer(ByteArrayInputStream(bytes, from, bytes.size - from), resumed = from > 0)
    }

    /** The connection is lost after [n] bytes. */
    private fun lostAfter(n: Int) = { have: Long ->
        asked += have
        AppDownload.Answer(object : InputStream() {
            var at = have.toInt()
            override fun read() = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (at >= n) throw IOException("lost")
                val some = minOf(len, n - at)
                app.copyInto(b, off, at, at + some)
                at += some
                return some
            }
        }, resumed = have > 0)
    }

    @Test fun isFetchedOnlyOnce() {
        var last = 0f
        assertArrayEquals(app, download.get(file, server(app)) { last = it }.readBytes())
        assertEquals(1f, last, 0f)
        // Not installed the first time. Also after the app was closed in between.
        repeat(5) { assertArrayEquals(app, AppDownload(dir).get(file, server(app)) {}.readBytes()) }
        assertEquals(listOf(0L), asked)
    }

    @Test fun goesOnWhereItStopped() {
        assertThrows(IOException::class.java) { download.get(file, lostAfter(120_000)) {} }
        assertThrows(IOException::class.java) { download.get(file, lostAfter(150_000)) {} }
        assertArrayEquals(app, download.get(file, server(app)) {}.readBytes())
        assertEquals(listOf(0L, 120_000L, 150_000L), asked)
    }

    @Test fun anAnswerThatEndsTooSoonIsGoneOnWith() {
        val e = assertThrows(IOException::class.java) { download.get(file, server(app.copyOf(100))) {} }
        assertEquals("the download broke off", e.message)
        assertArrayEquals(app, download.get(file, server(app)) {}.readBytes())
        assertEquals(listOf(0L, 100L), asked)
    }

    @Test fun startsAgainWhenTheServerCannotGoOn() {
        assertThrows(IOException::class.java) { download.get(file, lostAfter(120_000)) {} }
        assertArrayEquals(app, download.get(file, server(app, resumes = false)) {}.readBytes())
    }

    @Test fun takesOnlyThePublishedFile() {
        val changed = app.copyOf().also { it[100]++ }
        for (wrong in listOf(changed, app + 1)) {
            assertThrows(WrongFile::class.java) { download.get(file, server(wrong)) {} }
            assertEquals(emptyList<File>(), dir.listFiles()!!.toList())
        }
        // One that was damaged later isn't used either.
        download.get(file, server(app)) {}.writeBytes(changed)
        assertArrayEquals(app, download.get(file, server(app)) {}.readBytes())
    }

    @Test fun keepsOnlyTheNewestVersion() {
        download.get(file, server(app)) {}
        val next = app + 7
        assertArrayEquals(next, download.get(published(next), server(next)) {}.readBytes())
        assertEquals(1, dir.listFiles()!!.size)
        download.clear()
        assertEquals(0, dir.listFiles()!!.size)
    }
}
