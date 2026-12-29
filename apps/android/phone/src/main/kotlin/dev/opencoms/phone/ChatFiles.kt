package dev.opencoms.phone

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import dev.opencoms.ui.Log
import android.util.LruCache
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.FileGetBody
import dev.opencoms.protocol.FileShelf
import dev.opencoms.protocol.Ulid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** Something picked for the next message. [files] is null while it's being made ready. */
data class Draft(val key: String, val files: List<Attachment>? = null)

/** Pictures and files in chats: getting picked ones ready, and opening what came in. */
class ChatFiles(private val context: Context, private val scope: CoroutineScope, ask: suspend (FileGetBody) -> Boolean) {
    val shelf = FileShelf(File(context.filesDir, "files"), scope, ask = ask)

    private val _drafts = MutableStateFlow<Map<String, List<Draft>>>(emptyMap())
    /** by contact id */
    val drafts: StateFlow<Map<String, List<Draft>>> = _drafts.asStateFlow()

    private class Refused(message: String) : IOException(message)

    /** [takes] is what the AI understands. */
    fun add(contactId: String, uris: List<Uri>, takes: List<String>) {
        for (uri in uris) {
            val draft = Draft(Ulid.next())
            _drafts.update { it + (contactId to it[contactId].orEmpty() + draft) }
            scope.launch(Dispatchers.IO) {
                val made = try {
                    prepare(uri, takes)
                } catch (e: Exception) {
                    Log.w(TAG, "can't use a picked file", e)
                    say((e as? Refused)?.message ?: "Can't open that file")
                    emptyList()
                }
                settle(contactId, draft.key, made)
            }
        }
    }

    private fun settle(contactId: String, key: String, made: List<Attachment>) {
        var kept = false
        var full = false
        _drafts.update { all ->
            val list = all[contactId].orEmpty()
            val there = list.any { it.key == key } // it may have been taken off meanwhile
            full = there && list.sumOf { it.files?.size ?: 0 } + made.size > FileShelf.MAX_FILES
            kept = there && !full && made.isNotEmpty()
            all + (contactId to if (kept) list.map { if (it.key == key) it.copy(files = made) else it } else list.filterNot { it.key == key })
        }
        if (full) say("Up to ${FileShelf.MAX_FILES} at a time")
        if (!kept) shelf.delete(made.mapNotNull { it.id })
    }

    fun remove(contactId: String, key: String) {
        val before = _drafts.getAndUpdate { all -> all + (contactId to all[contactId].orEmpty().filterNot { it.key == key }) }
        before[contactId].orEmpty().firstOrNull { it.key == key }?.files?.let { gone -> shelf.delete(gone.mapNotNull { it.id }) }
    }

    /** What goes with the message being sent now. The tray is empty afterwards. */
    fun take(contactId: String): List<Attachment> =
        _drafts.getAndUpdate { it - contactId }[contactId].orEmpty().flatMap { it.files.orEmpty() }

    /** They weren't sent after all. */
    fun giveBack(contactId: String, files: List<Attachment>) {
        if (files.isNotEmpty()) _drafts.update { it + (contactId to it[contactId].orEmpty() + files.map { f -> Draft(Ulid.next(), listOf(f)) }) }
    }

    private fun prepare(uri: Uri, takes: List<String>): List<Attachment> {
        val (name, size) = describe(uri)
        val mime = context.contentResolver.getType(uri) ?: mimeOf(name)
        if (mime.startsWith("image/")) {
            val picture = runCatching { decode(uri) }.getOrNull()
            if (picture != null) return listOf(picture(picture, stem(name) + ".jpg"))
        }
        // An AI that can't watch a video can still look at pictures from it.
        if (mime.startsWith("video/") && ("video" !in takes || size > FileShelf.MAX_BYTES)) return stills(uri, stem(name))
        return listOf(copy(uri, name, mime, takes))
    }

    private fun describe(uri: Uri): Pair<String, Long> {
        val found = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) (c.getString(0) ?: "") to (if (c.isNull(1)) 0L else c.getLong(1)) else null
            }
        }.getOrNull()
        val name = found?.first?.ifBlank { null } ?: uri.lastPathSegment ?: "file"
        return FileShelf.safeName(name) to (found?.second ?: 0L)
    }

    /** Something the app wrote itself, ready to send. */
    fun offer(name: String, text: String): Attachment {
        val id = Ulid.next()
        val file = shelf.place(id, FileShelf.safeName(name))
        file.writeText(text)
        shelf.offered(id)
        return Attachment("file", id = id, name = file.name, mime = "text/markdown", size = file.length())
    }

    /** Smaller, turned the right way up, and without the place it was taken. */
    private fun picture(from: Bitmap, name: String, side: Int = PICTURE_SIDE): Attachment {
        val bmp = fit(from, side)
        val id = Ulid.next()
        val file = shelf.place(id, name)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        shelf.offered(id)
        return Attachment("image", id = id, name = name, mime = "image/jpeg", size = file.length(), width = bmp.width, height = bmp.height)
    }

    private fun stills(uri: Uri, name: String): List<Attachment> {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val n = (ms / 2000 + 1).coerceIn(1, STILLS).toInt()
            val out = (0 until n).mapNotNull { i ->
                val at = ms * (2 * i + 1) / (2 * n)
                val frame = r.getFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST) ?: return@mapNotNull null
                picture(frame, "$name ${at / 60_000}:${(at / 1000 % 60).toString().padStart(2, '0')}.jpg", STILL_SIDE)
            }
            if (out.isEmpty()) throw Refused("Can't open that video")
            return out
        } finally {
            r.release()
        }
    }

    private fun copy(uri: Uri, name: String, mime: String, takes: List<String>): Attachment {
        val id = Ulid.next()
        val file = shelf.place(id, name)
        var size = 0L
        try {
            val from = context.contentResolver.openInputStream(uri) ?: throw Refused("Can't open that file")
            from.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        size += n
                        if (size > FileShelf.MAX_BYTES) throw Refused("Too big. Up to ${FileShelf.MAX_BYTES / 1024 / 1024} MB")
                        out.write(buf, 0, n)
                    }
                }
            }
            if (size == 0L) throw Refused("That file is empty")
        } catch (e: Exception) {
            shelf.delete(listOf(id))
            throw e
        }
        shelf.offered(id)
        val kind = mime.substringBefore('/').takeIf { (it == "video" || it == "audio") && it in takes } ?: "file"
        return Attachment(kind, id = id, name = name, mime = mime, size = size)
    }

    /** Pictures and small files come by themselves, a big one when it's tapped. */
    fun expect(list: List<Attachment>) = list.filter { it.kind == "image" || (it.size ?: 0) <= SMALL_FILE }.forEach(shelf::fetch)

    /** Where the camera app should put a picture. */
    fun cameraTarget(): Uri {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
        return lend(File(dir, "Photo ${Ulid.next().takeLast(4)}.jpg"))
    }

    private fun lend(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    /** Hands it to whichever app can show it. */
    fun open(a: Attachment) {
        val file = shelf.file(a) ?: return
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(lend(file), a.mime ?: mimeOf(file.name))
        try {
            context.startActivity(view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            share(a)
        }
    }

    fun share(a: Attachment) {
        val file = shelf.file(a) ?: return
        val send = Intent(Intent.ACTION_SEND).setType(a.mime ?: mimeOf(file.name)).putExtra(Intent.EXTRA_STREAM, lend(file))
        send.clipData = android.content.ClipData.newRawUri(null, lend(file))
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    private fun decode(uri: Uri): Bitmap? =
        if (Build.VERSION.SDK_INT >= 28) {
            decode(ImageDecoder.createSource(context.contentResolver, uri), PICTURE_SIDE)
        } else {
            sampled(PICTURE_SIDE) { o -> context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) } }
        }

    private fun say(text: String) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        private const val TAG = "OpenComsFiles"
        private const val PICTURE_SIDE = 2048
        private const val STILL_SIDE = 1024
        private const val STILLS = 6L
        private const val SMALL_FILE = 5L * 1024 * 1024
        /** A message to the watch holds about 100 KB, and base64 makes this a third longer. */
        private const val WATCH_BYTES = 60 * 1024
        private const val WATCH_SIDE = 450

        private fun stem(name: String) = name.substringBeforeLast('.').ifBlank { "Picture" }

        fun mimeOf(name: String): String = when (val ext = name.substringAfterLast('.', "").lowercase()) {
            "md", "markdown" -> "text/markdown"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: java.net.URLConnection.guessContentTypeFromName("x.$ext") ?: "application/octet-stream"
        }

        @androidx.annotation.RequiresApi(28)
        private fun decode(source: ImageDecoder.Source, side: Int): Bitmap =
            ImageDecoder.decodeBitmap(source) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val big = maxOf(info.size.width, info.size.height)
                if (big > side) d.setTargetSize((info.size.width * side / big).coerceAtLeast(1), (info.size.height * side / big).coerceAtLeast(1))
            }

        private fun sampled(side: Int, read: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            read(o)
            o.inSampleSize = 1
            while (maxOf(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= side) o.inSampleSize *= 2
            o.inJustDecodeBounds = false
            return read(o)
        }

        /** A picture, or the first moment of a video. Null when it can't be shown. */
        fun decode(file: File, side: Int): Bitmap? = try {
            if (mimeOf(file.name).startsWith("video/")) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(file.path)
                    r.getFrameAtTime(0)?.let { fit(it, side) }
                } finally {
                    r.release()
                }
            } else if (Build.VERSION.SDK_INT >= 28) {
                decode(ImageDecoder.createSource(file), side)
            } else {
                sampled(side) { BitmapFactory.decodeFile(file.path, it) }
            }
        } catch (e: Exception) {
            null
        }

        /** No longer than [side], and white where it was see-through, since JPEG has no such thing. */
        private fun fit(bmp: Bitmap, side: Int): Bitmap {
            val big = maxOf(bmp.width, bmp.height)
            if (big <= side && !bmp.hasAlpha()) return bmp
            val f = minOf(1f, side.toFloat() / big)
            val out = Bitmap.createBitmap((bmp.width * f).toInt().coerceAtLeast(1), (bmp.height * f).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            Canvas(out).apply {
                drawColor(Color.WHITE)
                scale(out.width.toFloat() / bmp.width, out.height.toFloat() / bmp.height)
                drawBitmap(bmp, 0f, 0f, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            }
            return out
        }

        /** A version small enough to send to the watch. */
        fun forWatch(file: File): ByteArray? {
            val bmp = decode(file, WATCH_SIDE)?.let { fit(it, WATCH_SIDE) } ?: return null
            for (quality in listOf(82, 65, 45, 25)) {
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (out.size() <= WATCH_BYTES) return out.toByteArray()
            }
            return null
        }
    }
}

/** Pictures already decoded, so scrolling back doesn't flicker. */
internal object Pictures {
    private val cache = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    private fun key(file: File, side: Int) = "$side ${file.path}"

    fun ready(file: File, side: Int): ImageBitmap? = cache.get(key(file, side))

    fun load(file: File, side: Int): ImageBitmap? =
        ready(file, side) ?: ChatFiles.decode(file, side)?.asImageBitmap()?.also { cache.put(key(file, side), it) }
}
