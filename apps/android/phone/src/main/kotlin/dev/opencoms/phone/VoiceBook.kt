package dev.opencoms.phone

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import dev.opencoms.protocol.Protocol
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.FloatBuffer
import java.security.MessageDigest

/** A voice the person chose to remember, after its owner agreed. [print] has length 1. */
@Serializable
internal data class SavedVoice(val name: String, val print: List<Float>, val from: Int, val usedAt: Long)

/**
 * The voices to recognize. A voiceprint says who somebody is, so there is one only for people who agreed, it stays in this
 * file on this phone, wrapped by the phone's keystore, and it goes after a year without use.
 */
internal class VoiceBook(private val file: File, private val wrap: (String) -> String?, private val unwrap: (String) -> String?, private val now: () -> Long = System::currentTimeMillis) {
    private val list = ListSerializer(SavedVoice.serializer())

    @Synchronized
    fun all(): List<SavedVoice> {
        val saved = runCatching { Protocol.json.decodeFromString(list, unwrap(file.readText())!!) }.getOrNull().orEmpty()
        val kept = saved.filter { now() - it.usedAt < FORGET_MS }
        return if (kept.size < saved.size) shrink(kept) else kept
    }

    /** The more recordings a voice comes from, the better it's known. */
    @Synchronized
    fun remember(name: String, print: FloatArray) {
        val all = all()
        val old = all.firstOrNull { it.name == name }
        val sum = if (old == null) print else FloatArray(print.size) { old.print[it] * old.from + print[it] }
        val new = SavedVoice(name, sum.toLengthOne().toList(), (old?.from ?: 0) + 1, now())
        if (!write(all.filter { it.name != name } + new)) throw Told("This phone couldn't lock the voice away, so it isn't saved. Try again.")
    }

    /** Null when it's nobody here, or could be two of them. */
    @Synchronized
    fun who(print: FloatArray): String? {
        val all = all()
        val ranked = all.map { it to alike(it.print.toFloatArray(), print) }.sortedByDescending { it.second }
        val (best, score) = ranked.firstOrNull() ?: return null
        if (score < SURE || ranked.getOrNull(1)?.let { score - it.second < AHEAD } == true) return null
        write(all.map { if (it.name == best.name) it.copy(usedAt = now()) else it })
        return best.name
    }

    @Synchronized
    fun forget(name: String?) { shrink(if (name == null) emptyList() else all().filter { it.name != name }) }

    /** Deleting never fails: when the rest can't be saved without the deleted voice, everything goes. Returns what is left. */
    private fun shrink(voices: List<SavedVoice>): List<SavedVoice> {
        if (voices.isNotEmpty() && write(voices)) return voices
        tmp.delete()
        file.delete()
        return emptyList()
    }

    private val tmp get() = File(file.path + ".tmp")

    /** False when it couldn't, and then the file is as it was. */
    private fun write(voices: List<SavedVoice>): Boolean = try {
        file.parentFile?.mkdirs()
        val locked = wrap(Protocol.json.encodeToString(list, voices))
        if (locked != null) tmp.writeText(locked)
        locked != null && tmp.renameTo(file)
    } catch (e: Exception) {
        Log.w(RecorderCenter.TAG, "voices not saved", e)
        false
    }

    companion object {
        private const val FORGET_MS = 365L * 86_400_000
        /**
         * On clean test clips the same person scored 0.50 to 0.77 and strangers up to 0.38. A stranger with an
         * artificial voice reached 0.52. A missed name is better than a wrong one.
         */
        const val SURE = 0.55f
        const val AHEAD = 0.1f
    }
}

/**
 * Turns a voice into a voiceprint, on this phone. The model is WeSpeaker's ResNet34, trained on VoxCeleb (CC BY 4.0), from the
 * sherpa-onnx project. It's 27 MB, so it comes the first time somebody wants it.
 */
internal class VoiceModel(private val file: File, private val url: String = URL, private val sum: String = SHA256) {
    val here: Boolean get() = file.isFile

    fun get(progress: (Float) -> Unit) {
        if (here) return
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        val hash = MessageDigest.getInstance("SHA-256")
        speechHttp.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val body = r.body
            if (!r.isSuccessful || body == null) throw Told("Couldn't download the voice model. Try again.")
            val total = body.contentLength()
            part.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                val input = body.byteStream()
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    hash.update(buf, 0, n)
                    done += n
                    if (total > 0) progress(done.toFloat() / total)
                }
            }
        }
        val ok = hash.digest().joinToString("") { "%02x".format(it) } == sum
        if (!ok || !part.renameTo(file)) {
            part.delete()
            throw Told("The voice model didn't arrive whole. Try again.")
        }
    }

    /** One voiceprint for each voice, or null when there's too little of it. */
    fun prints(voices: List<ShortArray>): List<FloatArray?> {
        val env = OrtEnvironment.getEnvironment()
        return env.createSession(file.path, OrtSession.SessionOptions()).use { s ->
            voices.map { pcm -> if (pcm.size < LEAST) null else print(env, s, pcm) }
        }
    }

    private fun print(env: OrtEnvironment, s: OrtSession, pcm: ShortArray): FloatArray {
        val sum = FloatArray(SIZE)
        var at = 0
        while (at < pcm.size) {
            // A short rest goes with the piece before it.
            val to = if (pcm.size - at < PIECE * 3 / 2) pcm.size else at + PIECE
            val bands = VoiceBands.of(pcm.copyOfRange(at, to))
            OnnxTensor.createTensor(env, FloatBuffer.wrap(bands), longArrayOf(1, (bands.size / VoiceBands.BANDS).toLong(), VoiceBands.BANDS.toLong())).use { t ->
                s.run(mapOf(s.inputNames.first() to t)).use { out ->
                    val b = (out.get(0) as OnnxTensor).floatBuffer
                    val one = FloatArray(b.remaining()).also { b.get(it) }.toLengthOne()
                    for (i in sum.indices) sum[i] += one[i] * (to - at)
                }
            }
            at = to
        }
        return sum.toLengthOne()
    }

    companion object {
        const val URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/wespeaker_en_voxceleb_resnet34_LM.onnx"
        const val SHA256 = "ce2c5db3fb2c438f1d58de35577c951bc27ea0d41ef74968de4a480a1a59e39b"
        private const val SIZE = 256
        private const val PIECE = 10 * SOUND_RATE
        const val LEAST = 3 * SOUND_RATE
    }
}

/** Plays a recording into [onPcm] as fast as the phone can, a small piece at a time. */
internal fun decodeSound(file: File, onPcm: (ShortArray) -> Unit) {
    val source = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        try { source.setDataSource(file.path) } catch (e: IOException) { throw Told("The sound of this recording can't be read.") }
        val track = (0 until source.trackCount).firstOrNull { source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: throw Told("There's no sound in it.")
        source.selectTrack(track)
        val format = source.getTrackFormat(track)
        val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
        c.configure(format, null, null, 0)
        c.start()
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val info = MediaCodec.BufferInfo()
        var fed = false
        while (true) {
            if (!fed) {
                val i = c.dequeueInputBuffer(WAIT_US)
                if (i >= 0) {
                    val n = source.readSampleData(c.getInputBuffer(i)!!, 0)
                    if (n < 0) {
                        c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        fed = true
                    } else {
                        c.queueInputBuffer(i, 0, n, source.sampleTime, 0)
                        source.advance()
                    }
                }
            }
            val o = c.dequeueOutputBuffer(info, WAIT_US)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                channels = c.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                rate = c.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            }
            if (o < 0) continue
            if (info.size > 0) {
                if (rate != SOUND_RATE) throw Told("This sound has an unknown format.")
                val b = c.getOutputBuffer(o)!!.position(info.offset).limit(info.offset + info.size) as java.nio.ByteBuffer
                val s = b.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                onPcm(ShortArray(s.remaining() / channels) { s.get(it * channels) })
            }
            c.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    } finally {
        runCatching { codec?.stop() }
        codec?.release()
        source.release()
    }
}

private const val WAIT_US = 10_000L

/** Gives every piece of sound that belongs to a line: its number, the piece, and from where to where in it. */
internal fun eachLine(lines: List<TranscriptLine>, sound: ((ShortArray) -> Unit) -> Unit, onLine: (Int, ShortArray, Int, Int) -> Unit) {
    val spans = lines.mapIndexed { i, l ->
        // Older recordings only know where a line begins.
        val end = l.end ?: lines.getOrNull(i + 1)?.at ?: Long.MAX_VALUE
        l.at * SOUND_RATE / 1000 to if (end > Long.MAX_VALUE / SOUND_RATE) Long.MAX_VALUE else end * SOUND_RATE / 1000
    }
    var at = 0L
    sound { pcm ->
        val to = at + pcm.size
        spans.forEachIndexed { i, (a, b) -> if (a < to && b > at) onLine(i, pcm, (maxOf(a, at) - at).toInt(), (minOf(b, to) - at).toInt()) }
        at = to
    }
}

/** The longest lines of each speaker say the most about the voice. Half a minute is plenty. */
internal fun voicesOf(lines: List<TranscriptLine>, speakers: Collection<Int>, sound: ((ShortArray) -> Unit) -> Unit): Map<Int, ShortArray> {
    val wanted = speakers.flatMap { who ->
        var ms = 0L
        lines.indices.filter { lines[it].who == who }.sortedByDescending { lines[it].text.length }.takeWhile { i ->
            (ms < VOICE_MS).also { ms += (lines[i].end ?: lines.getOrNull(i + 1)?.at ?: (lines[i].at + VOICE_MS)) - lines[i].at }
        }
    }.toSet()
    val room = (VOICE_MS * SOUND_RATE / 1000).toInt()
    val got = speakers.associateWith { ShortArray(room) }
    val size = speakers.associateWith { 0 }.toMutableMap()
    eachLine(lines, sound) { i, pcm, a, b ->
        if (i !in wanted) return@eachLine
        val who = lines[i].who
        val n = minOf(b - a, room - size.getValue(who))
        pcm.copyInto(got.getValue(who), size.getValue(who), a, a + n)
        size[who] = size.getValue(who) + n
    }
    return got.mapValues { (who, pcm) -> pcm.copyOf(size.getValue(who)) }
}

private const val VOICE_MS = 30_000L
