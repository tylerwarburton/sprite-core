package dev.opencoms.phone

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.core.content.FileProvider
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.SoundSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private fun Recording.zoneId(): ZoneId = zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()

/** The file name says when it was, so the sound and the data of one recording sort together. */
private fun Recording.fileName(ending: String) =
    "Recording ${DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss").format(Instant.ofEpochMilli(startedAt).atZone(zoneId()))}.$ending"

/**
 * Everything known about a recording, for other software. Moments are milliseconds into the sound (`at`, `end`) and the
 * wall clock with its offset (`time`). [answer] is what the speech service said, its words with seconds, or null for older
 * recordings.
 */
internal fun SavedRecording.asData(answer: JsonObject?): JsonObject {
    val zone = recording.zoneId()
    fun wall(ms: Long) = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.MILLIS).atZone(zone))
    fun time(at: Long) = wall(recording.timeOf(at))
    fun JsonObjectBuilder.moment(at: Long, wall: Long? = null) { put("at", at); put("time", if (wall != null) wall(wall) else time(at)) }
    val words = answer?.get("words")
    // Its names for the speakers, which it counts like we do: by who talks first.
    val labels = (words as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.takeIf { w -> w.str("type") == "word" }?.str("speaker_id") }.distinct()
    val stars = highlighted
    return buildJsonObject {
        put("format", "opencoms-recording"); put("version", 1)
        put("id", recording.id)
        put("startedAt", time(0)); put("timeZone", zone.id); put("durationMs", recording.durationMs)
        recording.device?.let { put("device", it) }
        recording.source?.let { put("recordedWith", Protocol.json.encodeToJsonElement(SoundSource.serializer(), it)) }
        by?.let { put("writtenDownBy", Protocol.json.encodeToJsonElement(WrittenBy.serializer(), it)) }
        answer?.str("language_code")?.let { put("language", it) }
        put("sound", recording.fileName("aac"))
        putJsonArray("speakers") {
            speakers.forEach { s ->
                addJsonObject {
                    put("speaker", s)
                    labels.getOrNull(s - 1)?.let { put("label", it) }
                    val name = known(s)
                    val guess = guesses[s]
                    if (name != null) put("name", name) else if (guess != null) put("guess", guess)
                    put("me", s in me)
                }
            }
        }
        putJsonArray("highlights") { recording.marks.forEach { addJsonObject { moment(it) } } }
        // Pauses, silence that Android gave, and why it ended. A gap in the talk may be one of these.
        putJsonArray("events") {
            recording.events.forEach { e -> addJsonObject { put("kind", e.kind); moment(e.at, e.time); e.by?.let { put("by", it) }; e.why?.let { put("why", it) } } }
        }
        putJsonArray("places") {
            recording.places.forEach { p -> addJsonObject { moment(p.at, p.time); put("lat", p.lat); put("lon", p.lon); p.accuracy?.let { put("accuracyMeters", it) } } }
        }
        putJsonArray("lines") {
            lines.orEmpty().forEachIndexed { i, l ->
                addJsonObject {
                    moment(l.at)
                    l.end?.let { put("end", it) }
                    put("speaker", l.who)
                    known(l.who)?.let { put("name", it) }
                    put("text", l.text)
                    put("highlight", i in stars)
                    recording.placeOf(l.at)?.let { put("lat", it.lat); put("lon", it.lon) }
                }
            }
        }
        if (words != null && words != JsonNull) put("words", words)
    }
}

internal fun textToShare(context: Context, r: SavedRecording): Intent {
    val time = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm:ss" else "h:mm:ss a")
    val zone = r.recording.zoneId()
    return Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, r.asText(whenRecorded(context, r.recording)) { time.format(Instant.ofEpochMilli(it).atZone(zone)) })
}

/** Lends the sound itself to the app the person picks. */
internal fun soundToShare(context: Context, sound: File, r: Recording): Intent = lend(context, sound, r.fileName("aac"), "audio/aac")

private fun data(shelf: RecordingShelf, r: SavedRecording): String =
    r.asData(runCatching { Protocol.json.parseToJsonElement(shelf.words(r.id).readText()).jsonObject }.getOrNull()).toString()

/** Every recording, sound and data, in one file that stays when the app goes. Returns how many had no sound to save. */
internal fun writeAllTo(shelf: RecordingShelf, all: List<SavedRecording>, out: OutputStream): Int = ZipOutputStream(out.buffered()).use { zip ->
    var silent = 0
    // Sound is as small as it gets already.
    zip.setLevel(Deflater.BEST_SPEED)
    all.forEach { r ->
        // Phone and watch may have started in the same second.
        val folder = r.recording.fileName(r.id.take(8)) + "/"
        fun text(name: String, text: String) {
            zip.putNextEntry(ZipEntry(folder + name))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
        text(r.recording.fileName("json"), data(shelf, r))
        // For the app itself, to load it again. Before the sound, see [readAllFrom].
        text(SAVED, Protocol.json.encodeToString(SavedRecording.serializer(), r))
        shelf.words(r.id).takeIf { it.exists() }?.let { text(WORDS, it.readText()) }
        shelf.facts(r.id).takeIf { it.exists() }?.let { text(FACTS, it.readText()) }
        val sound = shelf.sound(r.id)
        if (sound.exists()) {
            zip.putNextEntry(ZipEntry(folder + r.recording.fileName("aac")))
            sound.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        } else silent++
    }
    zip.putNextEntry(ZipEntry(END))
    zip.closeEntry()
    silent
}

/** Loads what [writeAllTo] wrote, except what is here already. Returns how many came back. */
internal fun readAllFrom(shelf: RecordingShelf, input: InputStream): Int = ZipInputStream(input.buffered()).use { zip ->
    var next: SavedRecording? = null
    var words: String? = null
    /** without the watch's own, the page as it was written: it may be from a newer app */
    var facts = ""
    var loaded = 0
    /** One without sound still has its text. */
    fun finish() {
        next?.let { shelf.load(it, words, facts, null); loaded++ }
        next = null
        words = null
    }
    while (true) {
        // A file that broke off can look like it just ends, and then the last recording isn't without sound, but cut.
        val name = (zip.nextEntry ?: throw IOException("the file broke off after $loaded")).name.substringAfterLast('/')
        when {
            name == END -> break
            name == SAVED -> {
                finish()
                facts = zip.readBytes().decodeToString()
                next = Protocol.json.decodeFromString(SavedRecording.serializer(), facts).takeIf { it.recording.safe && !shelf.has(it.id) }
            }
            name == WORDS -> words = zip.readBytes().decodeToString()
            name == FACTS -> facts = zip.readBytes().decodeToString()
            name.endsWith(".aac") -> next?.let { r ->
                shelf.load(r, words, facts, zip)
                next = null
                words = null
                loaded++
            }
        }
    }
    finish()
    loaded
}

private const val SAVED = "opencoms.json"
private const val WORDS = "opencoms.words"
private const val FACTS = "opencoms.facts"
private const val END = "opencoms.end"

internal fun sharedDir(context: Context) = File(context.cacheDir, "shared")

internal fun dataToShare(context: Context, shelf: RecordingShelf, r: SavedRecording): Intent {
    val dir = sharedDir(context)
    // The last one has long been read.
    dir.deleteRecursively()
    dir.mkdirs()
    val file = File(dir, r.recording.fileName("json")).apply { writeText(data(shelf, r)) }
    return lend(context, file, file.name, "application/json")
}

private fun lend(context: Context, file: File, name: String, mime: String): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file, name)
    return Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri(null, uri) }
}
