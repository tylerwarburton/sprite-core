package dev.opencoms.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.RandomAccessFile
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Files that go with messages, each in its own folder: [root]/<id>/<name>. The other
 * side can fetch only what this side [offered], by id, and nothing here is ever a
 * path that came from outside.
 */
class FileShelf(
    private val root: File,
    private val scope: CoroutineScope,
    private val waitMs: Long = 10_000,
    private val ask: suspend (FileGetBody) -> Boolean,
) {
    enum class Fetch { LOADING, HERE, FAILED }

    private val _state = MutableStateFlow<Map<String, Fetch>>(emptyMap())
    /** ids that were asked for since the app started; a file from before is simply there ([file]) */
    val state: StateFlow<Map<String, Fetch>> = _state.asStateFlow()

    private class Incoming(val parts: Int) {
        val got = ConcurrentHashMap<Int, ByteArray>()
        val news = Channel<Unit>(Channel.CONFLATED)
        @Volatile var gone = false
    }
    private val incoming = ConcurrentHashMap<String, Incoming>()

    private fun folder(id: String) = File(root, id)

    /** Where to write a file this side is about to send. */
    fun place(id: String, name: String): File {
        require(Ulid.REGEX.matches(id))
        return File(folder(id).apply { mkdirs() }, safeName(name))
    }

    /** Marks [id] as something the other side may fetch. Kept on disk, since it may ask after a restart. */
    fun offered(id: String) {
        require(Ulid.REGEX.matches(id))
        File(folder(id), OFFER).createNewFile()
    }

    /** The file, once it's all here. */
    fun file(a: Attachment): File? {
        val id = a.id?.takeIf { Ulid.REGEX.matches(it) } ?: return null
        return File(folder(id), safeName(a.name)).takeIf { it.isFile && it.length() == a.size }
    }

    /** Answer to file.get. */
    fun part(get: FileGetBody): FilePartBody {
        val gone = FilePartBody(get.id, get.part.coerceAtLeast(0), error = "gone")
        if (!Ulid.REGEX.matches(get.id) || get.part < 0) return gone
        return try {
            if (!File(folder(get.id), OFFER).exists()) return gone
            val f = folder(get.id).listFiles()?.firstOrNull { it.name != OFFER } ?: return gone
            val parts = partsOf(f.length())
            if (get.part >= parts) return gone
            RandomAccessFile(f, "r").use { r ->
                val from = get.part.toLong() * PART_BYTES
                val buf = ByteArray(minOf(PART_BYTES.toLong(), f.length() - from).toInt())
                r.seek(from)
                r.readFully(buf)
                FilePartBody(get.id, get.part, parts, Base64.getEncoder().encodeToString(buf))
            }
        } catch (e: Exception) {
            gone
        }
    }

    /** A file.part came in. Anything nobody asked for is ignored. */
    fun onPart(p: FilePartBody) {
        val w = incoming[p.id] ?: return
        val b64 = p.b64
        if (p.error != null) w.gone = true
        else if (b64 != null && p.part in 0 until w.parts) runCatching { w.got[p.part] = Base64.getDecoder().decode(b64) }
        w.news.trySend(Unit)
    }

    /** Get the file behind [a], unless it's here or on its way. */
    fun fetch(a: Attachment) {
        val id = a.id?.takeIf { Ulid.REGEX.matches(it) } ?: return
        val size = a.size ?: return
        if (a.kind == "link" || a.kind == "card" || size !in 1..MAX_BYTES || file(a) != null) return
        val w = Incoming(partsOf(size))
        if (incoming.putIfAbsent(id, w) != null) return
        _state.update { it + (id to Fetch.LOADING) }
        scope.launch(Dispatchers.IO) {
            val ok = try {
                receive(id, w) && store(a, w, size)
            } catch (e: java.io.IOException) {
                false
            } finally {
                incoming.remove(id)
            }
            _state.update { it + (id to if (ok) Fetch.HERE else Fetch.FAILED) }
        }
    }

    /** The file behind [a], fetched if need be; null when it can't be had. */
    suspend fun get(a: Attachment): File? {
        fetch(a)
        state.first { it[a.id] != Fetch.LOADING }
        return file(a)
    }

    private suspend fun receive(id: String, w: Incoming): Boolean {
        val asked = HashSet<Int>()
        var quiet = 0
        while (w.got.size < w.parts) {
            for (i in 0 until w.parts) {
                if (asked.size - w.got.size >= WINDOW) break
                if (i !in asked) {
                    asked += i
                    ask(FileGetBody(id, i))
                }
            }
            val before = w.got.size
            withTimeoutOrNull(waitMs) { w.news.receive() }
            if (w.gone) return false
            if (w.got.size > before) {
                quiet = 0
            } else if (++quiet >= 3) {
                return false
            } else {
                asked.retainAll(w.got.keys) // ask again for what is missing
            }
        }
        return true
    }

    private fun store(a: Attachment, w: Incoming, size: Long): Boolean {
        if (w.got.values.sumOf { it.size.toLong() } != size) return false
        val to = place(a.id!!, a.name.orEmpty())
        // Under another name until it's whole, so a half file is never taken for the real one.
        val tmp = File(root, "${a.id}.tmp")
        tmp.outputStream().use { o -> for (i in 0 until w.parts) o.write(w.got.getValue(i)) }
        return tmp.renameTo(to)
    }

    fun delete(ids: Collection<String>) {
        for (id in ids) if (Ulid.REGEX.matches(id)) folder(id).deleteRecursively()
    }

    /** Throws out what no message in [keep] uses. Newer than a day stays: it may be about to be sent. */
    fun sweep(keep: Set<String>, now: Long = System.currentTimeMillis()) {
        root.listFiles()?.filter { it.name !in keep && now - it.lastModified() > DAY_MS }?.forEach { it.deleteRecursively() }
    }

    companion object {
        private const val DAY_MS = 86_400_000L

        /** same as in packages/protocol */
        const val PART_BYTES = 128 * 1024
        const val MAX_BYTES = 25L * 1024 * 1024
        const val MAX_FILES = 10
        private const val WINDOW = 4
        private const val OFFER = ".offered"

        fun partsOf(size: Long) = ((size + PART_BYTES - 1) / PART_BYTES).toInt()

        fun safeName(name: String?): String {
            val clean = name.orEmpty().split('/', '\\').last().map { if (it < ' ' || it in "<>:\"|?*\u007f") '_' else it }.joinToString("").trimStart('.').trim()
            val dot = clean.lastIndexOf('.')
            val ext = if (dot > 0) clean.substring(dot).take(12) else ""
            return (if (clean.length > 80) clean.take(80 - ext.length) + ext else clean).ifEmpty { "file" }
        }
    }
}
