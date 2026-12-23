package dev.opencoms.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FileShelfTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val id = "01JFAAAAAAAAAAAAAAAAAAAAG0"

    private fun outcome(s: FileShelf) = runBlocking { withTimeout(10_000) { s.state.first { it[id] != null && it[id] != FileShelf.Fetch.LOADING }[id] } }

    @Test fun aFileCrossesWholeEvenWhenPiecesGetLost() {
        val data = Random(1).nextBytes(FileShelf.PART_BYTES * 6 + 9)
        val there = FileShelf(tmp.newFolder("a"), scope) { true }
        there.place(id, "clip.mp4").writeBytes(data)
        there.offered(id)
        val lose = mutableSetOf(2, 5)
        lateinit var here: FileShelf
        here = FileShelf(tmp.newFolder("b"), scope, waitMs = 50) { get ->
            if (!synchronized(lose) { lose.remove(get.part) }) here.onPart(there.part(get))
            true
        }
        val a = Attachment("video", id = id, name = "clip.mp4", size = data.size.toLong())
        assertNull(here.file(a))
        here.fetch(a)
        assertEquals(FileShelf.Fetch.HERE, outcome(here))
        assertContentEquals(data, assertNotNull(here.file(a)).readBytes())
        here.delete(listOf(id, "../a"))
        assertNull(here.file(a))
        assertNotNull(there.file(a))
    }

    @Test fun givesUpWhenItIsGoneSilentOrDamaged() {
        val a = Attachment("image", id = id, name = "a.jpg", size = 5)
        for (answer in listOf(FilePartBody(id, 0, error = "gone"), null, FilePartBody(id, 0, 1, "aGk="))) {
            lateinit var s: FileShelf
            s = FileShelf(tmp.newFolder(), scope, waitMs = 5) { answer?.let(s::onPart); true }
            s.fetch(a)
            assertEquals(FileShelf.Fetch.FAILED, outcome(s))
            assertNull(s.file(a))
        }
    }

    @Test fun handsOutOnlyWhatWasOffered() {
        val s = FileShelf(tmp.root, scope) { true }
        s.place(id, "secret.txt").writeText("x")
        assertEquals("gone", s.part(FileGetBody(id, 0)).error)
        s.offered(id)
        assertEquals("eA==", s.part(FileGetBody(id, 0)).b64)
        for (bad in listOf(FileGetBody(id, 1), FileGetBody(id, -1), FileGetBody("..", 0), FileGetBody("$id/..", 0))) assertEquals("gone", s.part(bad).error)
    }

    @Test fun waitsForAFileAndSweepsWhatNobodyUses() {
        val a = Attachment("file", id = id, name = "a.txt", size = 1)
        lateinit var s: FileShelf
        s = FileShelf(tmp.root, scope, waitMs = 50) { s.onPart(FilePartBody(it.id, 0, 1, "eA==")); true }
        assertEquals("x", runBlocking { withTimeout(10_000) { s.get(a) } }?.readText())
        val later = System.currentTimeMillis() + 2 * 86_400_000L
        s.sweep(setOf(id), later)
        s.sweep(emptySet())
        assertNotNull(s.file(a))
        s.sweep(emptySet(), later)
        assertNull(s.file(a))
    }

    @Test fun namesAreOnlyNames() {
        assertEquals(listOf("passwd", "a.txt", "a_b.png", "file", "file"), listOf("../../etc/passwd", "C:\\x\\a.txt", "a:b.png", "..", null).map(FileShelf::safeName))
        assertEquals(80, FileShelf.safeName("x".repeat(300) + ".pdf").length)
    }
}
