package dev.opencoms.protocol

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

class WrongFile : IOException("not the published file")

/**
 * The app file of an update, fetched once. It stays in [dir] until it's installed, so another try needs no second
 * download, and one that broke off goes on where it stopped.
 */
class AppDownload(private val dir: File) {
    /** What the server sends. [resumed]: only what was still missing. */
    class Answer(val body: InputStream, val resumed: Boolean)

    /** The published file, if it's here already. */
    @Synchronized
    fun kept(file: AppFile): File? = File(dir, "${file.sha256}.apk").takeIf { it.exists() && matches(it, file) }

    /** Exactly the published file, or an exception. [open] gets how much is there already. */
    @Synchronized
    fun get(file: AppFile, open: (have: Long) -> Answer, onPart: (Float) -> Unit): File {
        val whole = File(dir, "${file.sha256}.apk")
        val part = File(dir, "${file.sha256}.part")
        dir.mkdirs()
        dir.listFiles()?.filter { it != whole && it != part }?.forEach { it.delete() }
        kept(file)?.let { return it }
        whole.delete()
        if (part.length() > file.size) part.delete()
        if (part.length() < file.size) fetch(part, file, open, onPart)
        if (!matches(part, file)) {
            // All of it came, or too much, and it's something else. What is only cut off is kept.
            if (part.length() >= file.size) part.delete()
            throw if (part.exists()) IOException("the download broke off") else WrongFile()
        }
        if (!part.renameTo(whole)) throw IOException("can't keep the download")
        return whole
    }

    private fun fetch(part: File, file: AppFile, open: (Long) -> Answer, onPart: (Float) -> Unit) {
        val have = part.length()
        val answer = open(have)
        answer.body.use { from ->
            var done = if (answer.resumed) have else 0L
            FileOutputStream(part, answer.resumed).use { out ->
                val buf = ByteArray(64 * 1024)
                while (done <= file.size) {
                    val n = from.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    onPart((done.toFloat() / file.size).coerceAtMost(1f))
                }
            }
        }
    }

    /** Nothing here is needed any more. */
    @Synchronized
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun matches(f: File, file: AppFile): Boolean {
        if (f.length() != file.size) return false
        val hash = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { from ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = from.read(buf)
                if (n < 0) break
                hash.update(buf, 0, n)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) } == file.sha256
    }
}
