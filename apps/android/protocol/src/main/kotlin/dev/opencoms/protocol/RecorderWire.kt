package dev.opencoms.protocol

import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * The recorder on the watch. It records by itself, and the phone keeps the recordings. Like [VoiceWire]
 * this stays between watch and phone, outside envelopes.
 * - [PATH_ON]: a data item from the phone: whether the watch shows its recorder ([KEY] holds a Boolean), and whether
 *   it notes where it records ([PLACES], also a Boolean, missing from older phones).
 * - [PATH_NOW]: a data item from the watch with [RecorderNow], so the phone can show a running recording.
 * - [PATH_DO]: a message from the phone, [MARK], [PAUSE], [RESUME] or [STOP].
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
    const val PLACES = "places"
    const val MARK = "mark"
    const val PAUSE = "pause"
    const val RESUME = "resume"
    const val STOP = "stop"
}

/** After a pause it went on [at] ms into the sound, when the wall clock said [time]. */
@Serializable
data class Resumed(val at: Long, val time: Long)

/** Where it was from [at] ms into the sound on. [accuracy] in meters. [time] is when that was measured: maybe in a pause, or shortly before the start. */
@Serializable
data class Place(val at: Long, val lat: Double, val lon: Double, val accuracy: Float? = null, val time: Long? = null)

/**
 * Something that happened [at] ms into the sound, when the wall clock said [time]. [kind] is one of the words below;
 * a newer app may know more. [by] is the device a highlight was pressed on, "watch" or "phone"; [why] is what ended it.
 */
@Serializable
data class Happened(val kind: String, val at: Long, val time: Long, val by: String? = null, val why: String? = null) {
    companion object {
        const val HIGHLIGHT = "highlight"
        const val PAUSE = "pause"
        const val RESUME = "resume"
        /** From here Android gave silence, such as during a call, until [HEARD]. Nobody may have been quiet. */
        const val SILENCED = "silenced"
        const val HEARD = "heard"
        const val ENDED = "ended"
    }
}

/** How the sound was made. Someone who measures loudness must know whether [effects] such as "automatic gain" changed it. */
@Serializable
data class SoundSource(
    val source: String,
    val sampleRate: Int,
    val bitRate: Int,
    /** "built-in", or the name of what was plugged in or connected */
    val microphone: String? = null,
    /** what the microphone itself ran at */
    val microphoneRate: Int? = null,
    /** null when Android didn't say */
    val effects: List<String>? = null,
    val app: String? = null,
)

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
    val resumed: List<Resumed> = emptyList(),
    /** only if the person switched it on */
    val places: List<Place> = emptyList(),
    /** where the wall clock was, such as America/New_York */
    val zone: String? = null,
    /** what recorded it, such as SM-L500 */
    val device: String? = null,
    /** everything that happened, in order. Highlights and ends of pauses are in [marks] and [resumed] too, for older apps. */
    val events: List<Happened> = emptyList(),
    val source: SoundSource? = null,
    /** 1 has no [events] and no [source] */
    val format: Int = 1,
) {
    /** The wall clock at [at] ms into the sound. */
    fun timeOf(at: Long): Long = resumed.lastOrNull { it.at <= at }?.let { it.time + at - it.at } ?: (startedAt + at)

    /**
     * Where [at] was said. The first fix takes a moment, so what came just before it counts as there too. During a pause
     * it may have gone anywhere, so after one only what was measured since then counts.
     */
    fun placeOf(at: Long): Place? {
        val from = resumed.lastOrNull { it.at <= at }
        val to = resumed.firstOrNull { it.at > at }?.at ?: Long.MAX_VALUE
        val here = places.filter { it.at < to && (from == null || it.at >= from.at && (it.time ?: from.time) >= from.time) }
        return here.lastOrNull { it.at <= at } ?: here.firstOrNull()?.takeIf { it.at - at <= FIRST_FIX_MS }
    }

    fun with(what: Happened) = copy(events = events + what)

    /** It becomes a file name. */
    val safe: Boolean get() = id.isNotEmpty() && id.length <= 64 && id.all { it.isLetterOrDigit() || it == '-' }

    companion object {
        const val FORMAT = 2
        private const val FIRST_FIX_MS = 120_000L
    }
}

/**
 * A running recording. [elapsedMs] is what was recorded until [since]; unless [paused] it has been running from then
 * on. [since] is on the clock of whoever reads it: the time since boot on the device itself, wall time on the wire.
 */
@Serializable
data class RecordingNow(val recording: Recording, val elapsedMs: Long, val since: Long, val paused: Boolean = false) {
    fun at(now: Long): Long = elapsedMs + if (paused) 0 else (now - since).coerceAtLeast(0)
}

@Serializable
data class RecorderNow(
    val now: RecordingNow? = null,
    /** finished recordings that the phone doesn't have yet */
    val waiting: Int = 0,
)

@Serializable
data class AudioOffer(val recording: Recording, val bytes: Long, /** of the whole sound; missing from older watches */ val sha256: String? = null)

/**
 * Moves one recording from watch to phone. An hour takes minutes over Bluetooth and can break off, so the phone
 * first says how much it already has, and only the rest is sent. The watch keeps its copy until the phone says [OK].
 */
object AudioLane {
    const val OK = "ok"

    /** Watch side. True once the phone has all of it. */
    fun send(recording: Recording, sound: File, input: InputStream, output: OutputStream): Boolean {
        val size = sound.length()
        writeLine(output, Protocol.json.encodeToString(AudioOffer.serializer(), AudioOffer(recording, size, sha256(sound))))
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

    /**
     * Phone side. [keep] gets the whole sound and must have saved it when it returns, because then the watch deletes its copy. It
     * also gets the watch's own words, an [AudioOffer] as text: a newer watch may say more than this app understands.
     */
    fun receive(dir: File, input: InputStream, output: OutputStream, keep: (Recording, File, String) -> Unit) {
        val said = readLine(input)
        val offer = Protocol.json.decodeFromString(AudioOffer.serializer(), said)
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
            // Really on the disk, before the watch deletes the only other copy.
            out.fd.sync()
        }
        if (offer.sha256 != null && offer.sha256 != sha256(part)) {
            // Better all of it again than a damaged meeting.
            part.delete()
            writeLine(output, "damaged")
            throw IOException("the recording arrived damaged")
        }
        keep(offer.recording, part, said)
        writeLine(output, OK)
    }

    /**
     * Runs [work] on the two streams, and [close]s the connection when nothing has moved for [quietMs]. Without that,
     * one side that went away without a word would keep the other waiting for good.
     */
    fun <T> watched(input: InputStream, output: OutputStream, close: () -> Unit, quietMs: Long = QUIET_MS, work: (InputStream, OutputStream) -> T): T {
        val moved = AtomicLong(System.nanoTime())
        fun touch() = moved.set(System.nanoTime())
        val guard = thread(isDaemon = true, name = "recording guard") {
            try {
                while (System.nanoTime() - moved.get() < quietMs * 1_000_000) Thread.sleep(quietMs / 4 + 1)
                close()
            } catch (_: InterruptedException) {
                // done in time
            }
        }
        val from = object : FilterInputStream(input) {
            override fun read(): Int = super.read().also { touch() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { touch() }
        }
        val to = object : FilterOutputStream(output) {
            // The one it inherits writes every byte on its own.
            override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); touch() }
        }
        try { return work(from, to) } finally { guard.interrupt() }
    }

    private fun sha256(file: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { s ->
            val buf = ByteArray(CHUNK)
            while (true) { val n = s.read(buf); if (n < 0) break; d.update(buf, 0, n) }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    private const val QUIET_MS = 60_000L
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

/** Written aside, and really on the disk, before it takes the place of the old one: a dead battery must not leave half a page. */
fun File.writeWhole(text: String) {
    val tmp = File(parentFile, "$name.tmp")
    FileOutputStream(tmp).use { it.write(text.toByteArray()); it.fd.sync() }
    if (!tmp.renameTo(this)) throw IOException("can't save $name")
}

/** What the sound alone tells, when its page is missing or broken. It's still somebody's meeting. */
fun recordingOf(id: String, sound: File): Recording = adtsMillis(sound).let { Recording(id, startedAt = sound.lastModified() - it, durationMs = it, ended = true) }

/** 0:07, 12:34, 1:02:03 */
fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    val tail = "%02d".format(java.util.Locale.ROOT, s % 60)
    return if (s < 3600) "${s / 60}:$tail" else "${s / 3600}:${"%02d".format(java.util.Locale.ROOT, s / 60 % 60)}:$tail"
}

/** How long an AAC file of this recorder plays: its frames say so themselves, also when the end is missing. */
fun adtsMillis(file: File): Long {
    val rates = intArrayOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350)
    var millis = 0.0
    file.inputStream().buffered().use { s ->
        val h = ByteArray(7)
        while (true) {
            var n = 0
            while (n < h.size) n += s.read(h, n, h.size - n).also { if (it < 0) return millis.toLong() }
            fun at(i: Int) = h[i].toInt() and 0xff
            val rate = rates.getOrNull(at(2) shr 2 and 0xf)
            val size = (at(3) and 3 shl 11) or (at(4) shl 3) or (at(5) shr 5)
            if (at(0) != 0xff || at(1) and 0xf0 != 0xf0 || rate == null || size < h.size) return millis.toLong()
            millis += 1024 * 1000.0 / rate
            var skip = (size - h.size).toLong()
            while (skip > 0) {
                val k = s.skip(skip)
                if (k <= 0) return millis.toLong()
                skip -= k
            }
        }
    }
}
