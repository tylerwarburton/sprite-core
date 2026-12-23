package dev.opencoms.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.FileGetBody
import dev.opencoms.protocol.FileShelf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ChatFilesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val files = ChatFiles(context, CoroutineScope(Dispatchers.Default)) { true }

    private fun source(name: String, write: (File) -> Unit): Uri = Uri.fromFile(File(context.cacheDir, name).also(write))

    /** Waits until nothing is being prepared any more. */
    private fun pick(uri: Uri, vararg takes: String): List<Draft> {
        files.add("pc:x", listOf(uri), takes.toList())
        repeat(200) {
            val now = files.drafts.value["pc:x"].orEmpty()
            if (now.all { it.files != null }) return now
            Thread.sleep(25)
        }
        throw AssertionError("still preparing")
    }

    @Test fun aPictureIsMadeSmallerAndCanBeFetched() {
        val big = source("IMG 1.png") { f ->
            val b = Bitmap.createBitmap(3000, 1500, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val a = pick(big, "image").single().files!!.single()
        assertEquals(listOf("image", "IMG 1.jpg", "image/jpeg", 2048, 1024), listOf(a.kind, a.name, a.mime, a.width, a.height))
        assertNotNull(files.shelf.part(FileGetBody(a.id!!, 0)).b64)
        val small = ChatFiles.forWatch(files.shelf.file(a)!!)!!
        assertTrue(small.size <= 60 * 1024)
        // Sent: the tray is empty and the file stays. Taken off instead: the file goes.
        assertEquals(listOf(a), files.take("pc:x"))
        assertTrue(files.drafts.value["pc:x"].isNullOrEmpty())
        assertNotNull(files.shelf.file(a))
        val again = pick(big, "image").single()
        files.remove("pc:x", again.key)
        assertNull(files.shelf.file(again.files!!.single()))
    }

    @Test fun anyOtherFileGoesAsItIs() {
        val a = pick(source("notes.md") { it.writeText("# Hi") }, "image", "file").single().files!!.single()
        assertEquals(listOf("file", "notes.md", "text/markdown", 4L), listOf(a.kind, a.name, a.mime, a.size))
        assertTrue(readsHere(a))
    }

    @Test fun tooBigOrEmptyIsRefused() {
        assertEquals(emptyList<Draft>(), pick(source("empty.txt") { it.writeText("") }, "file"))
        assertEquals(emptyList<Draft>(), pick(source("big.bin") { f -> java.io.RandomAccessFile(f, "rw").use { it.setLength(FileShelf.MAX_BYTES + 1) } }, "file"))
    }
}
