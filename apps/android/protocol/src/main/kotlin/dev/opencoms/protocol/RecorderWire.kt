package dev.opencoms.protocol

import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * The recorder. The watch records, the phone keeps the recordings and gets them written down. Like [VoiceWire]
 * this stays between watch and phone, outside envelopes.
 * - [PATH_ON]: a data item from the phone: whether the watch shows its recorder ([KEY] holds a Boolean).
 * - [PATH_NOW]: a data item from the watch with [RecorderNow], so the phone can show a running recording.
 * - [PATH_DO]: a message from the phone, [MARK] or [STOP].
 * - [PATH_PING]: a message from the watch that keeps the phone's app awake while sound is on its way.
 * - [PATH_AUDIO]: a channel for one recording, see [AudioLane].
 */
object RecorderWire {
    const val PATH_ON = "/opencoms/recorder/on"
    const val PATH_NOW = "/opencoms/recorder/now"
    const val PATH_DO = "/opencoms/recorder/do"
    const val PATH_PING = "/opencoms/recorder/ping"
    const val PATH_AUDIO = "/opencoms/recorder/audio"
    const val KEY = "json"
    const val MARK = "mark"
    const val STOP = "stop"
}

/** [marks] are highlights, in milliseconds from the start. The sound is AAC with a header on every frame, so it plays up to wherever it ends. */
@Serializable
data class Recording(
    val id: String,
    /** wall clock, so the phone can count along */
    val startedAt: Long,
    val durationMs: Long = 0,
    val marks: List<Long> = emptyList(),
    /** finished; false on disk means the watch went off in the middle */
    val ended: Boolean = false,
) {
    /** It becomes a file name. */
    val safe: Boolean get() = id.isNotEmpty() && id.length <= 64 && id.all { it.isLetterOrDigit() || it == '-' }
}

@Serializable
data class RecorderNow(val recording: Recording? = null)

@Serializable
data class AudioOffer(val recording: Recording, val bytes: Long)

/**
 * Moves one recording from watch to phone. An hour takes minutes over Bluetooth and can break off, so the phone
 * first says how much it already has, and only the rest is sent. The watch keeps its copy until the phone says [OK].
 */
object AudioLane {
    const val OK = "ok"

    /** Watch side. True once the phone has all of it. */
    fun send(recording: Recording, sound: File, input: InputStream, output: OutputStream): Boolean {
        val size = sound.length()
        writeLine(output, Protocol.json.encodeToString(AudioOffer.serializer(), AudioOffer(recording, size)))
        val have = readLine(input).toLongOrNull()?.takeIf { it in 0..size } ?: return false
        sound.inputStream().use { s ->
            var skip = have
            while (skip > 0) {
                val n = s.skip(skip)
                if (n <= 0) return false
                skip -= n
            }
            s.copyTo(output, CHUNK)
        }
        output.flush()
        return readLine(input) == OK
    }

    /** Phone side. [keep] gets the whole sound and must have saved it when it returns, because then the watch deletes its copy. */
    fun receive(dir: File, input: InputStream, output: OutputStream, keep: (Recording, File) -> Unit) {
        val offer = Protocol.json.decodeFromString(AudioOffer.serializer(), readLine(input))
        require(offer.recording.safe && offer.bytes >= 0) { "bad recording" }
        dir.mkdirs()
        val part = File(dir, "${offer.recording.id}.part")
        if (part.length() > offer.bytes) part.delete()
        var have = part.length()
        writeLine(output, "$have")
        FileOutputStream(part, true).use { out ->
            val buf = ByteArray(CHUNK)
            while (have < offer.bytes) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), offer.bytes - have).toInt())
                if (n < 0) throw EOFException("the recording broke off at $have of ${offer.bytes}")
                out.write(buf, 0, n)
                have += n
            }
        }
        keep(offer.recording, part)
        writeLine(output, OK)
    }

    private const val CHUNK = 16 * 1024

    private fun writeLine(output: OutputStream, line: String) {
        output.write((line + "\n").toByteArray())
        output.flush()
    }

    private fun readLine(input: InputStream): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) return line.toString("UTF-8")
            line.write(b)
        }
    }
}

/** 0:07, 12:34, 1:02:03 */
fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    val tail = "%02d".format(java.util.Locale.ROOT, s % 60)
    return if (s < 3600) "${s / 60}:$tail" else "${s / 3600}:${"%02d".format(java.util.Locale.ROOT, s / 60 % 60)}:$tail"
}
