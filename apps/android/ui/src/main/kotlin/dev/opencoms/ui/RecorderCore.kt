package dev.opencoms.ui

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import dev.opencoms.protocol.Happened
import dev.opencoms.protocol.Place
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.RecordingNow
import dev.opencoms.protocol.Resumed
import dev.opencoms.protocol.SoundSource
import dev.opencoms.protocol.adtsMillis
import dev.opencoms.protocol.recordingOf
import dev.opencoms.protocol.writeWhole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.TimeZone
import java.util.UUID

/** Recordings made on this device: `<id>.aac` with its `<id>.json`. */
class RecordingFiles(private val dir: File) {
    fun sound(id: String) = File(dir, "$id.aac")
    private fun meta(id: String) = File(dir, "$id.json")

    fun save(r: Recording) {
        dir.mkdirs()
        meta(r.id).writeWhole(Protocol.json.encodeToString(Recording.serializer(), r))
    }

    /** Android keeps the newest sound in memory for a while, and a power cut would take it along. */
    fun settle(id: String) {
        runCatching { if (sound(id).exists()) RandomAccessFile(sound(id), "rw").use { it.fd.sync() } }.onFailure { Log.w(RecorderCore.TAG, "sound not on disk yet", it) }
    }

    private fun read(id: String): Recording? = runCatching { Protocol.json.decodeFromString(Recording.serializer(), meta(id).readText()) }.getOrNull()

    fun delete(id: String) {
        sound(id).delete()
        meta(id).delete()
    }

    /** Finished ones, oldest first. One that the device went off in is finished as far as its sound goes. [running] isn't. */
    fun waiting(running: String? = null): List<Recording> = dir.listFiles { f -> f.extension == "json" || f.extension == "aac" }.orEmpty().map { it.nameWithoutExtension }.distinct().mapNotNull { id ->
        if (id == running) return@mapNotNull null
        val sound = sound(id)
        if (sound.length() == 0L) { delete(id); return@mapNotNull null }
        val r = read(id) ?: recordingOf(id, sound).copy(device = Build.MODEL, ended = false)
        when {
            r.ended -> r
            else -> adtsMillis(sound).let { r.copy(durationMs = it, ended = true).with(Happened(Happened.ENDED, it, sound.lastModified(), why = RecorderCore.CUT_OFF)) }.also { r -> runCatching { save(r) } }
        }
    }.sortedBy { it.startedAt }
}

/**
 * One recorder, the same on phone and watch: the microphone, highlights, pause, and what's wrong. A foreground
 * service on each keeps it going while the screen is off or another app is open.
 */
class RecorderCore(
    private val context: Context,
    val files: RecordingFiles,
    /** What to say while Android gives us silence: the microphone is switched off, or a call has it. */
    private val deaf: (inCall: Boolean) -> String,
    /** after everything another screen would want to show */
    private val changed: () -> Unit = {},
) {
    private val _now = MutableStateFlow<RecordingNow?>(null)
    val now: StateFlow<RecordingNow?> = _now.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    /** for whoever else works along with the microphone, until this recording ends */
    var onPause: ((Boolean) -> Unit)? = null

    private var mic: MediaRecorder? = null
    /** how often in a row the microphone gave nothing at all */
    private var silent = 0
    /** cut off ones that were already spoken of */
    private val told = mutableSetOf<String>()
    private val main = Handler(Looper.getMainLooper())

    val inCall: Boolean get() = context.getSystemService(AudioManager::class.java).mode.let { it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION }

    fun say(problem: String?) { _problem.value = problem }

    /** Throws when the microphone can't be had. [onBroken] comes when it's lost for good. */
    @Synchronized
    fun begin(onBroken: () -> Unit) {
        if (mic != null) return
        val app = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        var r = Recording(
            UUID.randomUUID().toString(), System.currentTimeMillis(), zone = TimeZone.getDefault().id, device = Build.MODEL,
            source = SoundSource("MIC", RATE, BIT_RATE, app = app), format = Recording.FORMAT,
        )
        val file = files.sound(r.id).also { it.parentFile?.mkdirs() }
        var tick = 0L
        val m = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            m.setAudioSource(MediaRecorder.AudioSource.MIC)
            // Plays up to its last frame even if the battery dies. About 14 MB an hour.
            m.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            m.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            m.setAudioChannels(1)
            m.setAudioSamplingRate(RATE)
            m.setAudioEncodingBitRate(BIT_RATE)
            m.setOutputFile(file.path)
            m.setOnErrorListener { _, what, _ ->
                Log.w(TAG, "microphone error $what")
                say("The recording stopped early.")
                onBroken()
            }
            m.prepare()
            // Without it recording goes on, and [listen] still notices silence.
            if (Build.VERSION.SDK_INT >= 29) runCatching { m.registerAudioRecordingCallback({ main.post(it) }, object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                    if (mic !== m) return
                    configs.firstOrNull()?.let(::learn)
                    heard(configs.none { it.isClientSilenced })
                }
            }) }.onFailure { Log.w(TAG, "can't follow the microphone", it) }
            m.start()
            // The clocks start with the sound. Saving may take a while, and that is in the sound already.
            tick = SystemClock.elapsedRealtime()
            r = r.copy(startedAt = System.currentTimeMillis())
            files.save(r)
        } catch (e: Exception) {
            m.release()
            file.delete()
            throw e
        }
        mic = m
        silent = 0
        _problem.value = null
        startTick = tick
        _now.value = RecordingNow(r, 0, tick)
        changed()
    }

    /** One clock for a whole recording, even when someone sets the device's own in the middle of it. */
    private fun clock(tick: Long = SystemClock.elapsedRealtime()): Long = _now.value?.let { it.recording.startedAt + tick - startTick } ?: System.currentTimeMillis()
    private var startTick = 0L

    /** A full disk must not end the recording: the next save has it all again, and the sound can stand alone. */
    private fun keep(r: Recording) { runCatching { files.save(r) }.onFailure { Log.w(TAG, "page not saved", it) } }

    /** [since] is how long ago it began. */
    @Synchronized
    private fun heard(sound: Boolean, since: Long = 0) {
        if (sound) silent = 0
        _problem.value = if (sound) null else deaf(inCall)
        val n = _now.value ?: return
        val last = n.recording.events.lastOrNull { it.kind == Happened.SILENCED || it.kind == Happened.HEARD }?.kind
        if (sound == (last != Happened.SILENCED) || n.recording.events.size >= MAX_EVENTS) return
        val now = elapsed
        // Never before whatever was noted last: the silence is only found out about a little later.
        val at = (now - since).coerceIn(n.recording.events.lastOrNull()?.at?.coerceAtMost(now) ?: 0L, now)
        note(n, n.recording.with(Happened(if (sound) Happened.HEARD else Happened.SILENCED, at, clock() - (now - at))))
    }

    /** What Android really does with the microphone. It says so once recording runs. */
    @RequiresApi(29)
    @Synchronized
    private fun learn(c: AudioRecordingConfiguration) {
        val n = _now.value ?: return
        val old = n.recording.source ?: return
        val new = old.copy(
            microphone = c.audioDevice?.let { if (it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) "built-in" else it.productName?.toString() } ?: old.microphone,
            microphoneRate = c.format.sampleRate,
            effects = (c.effects + c.clientEffects).map {
                when (it.type) {
                    AudioEffect.EFFECT_TYPE_AGC -> "automatic gain"
                    AudioEffect.EFFECT_TYPE_NS -> "noise suppression"
                    AudioEffect.EFFECT_TYPE_AEC -> "echo cancelling"
                    else -> it.name
                }
            }.distinct(),
        )
        if (new != old) note(n, n.recording.copy(source = new))
    }

    private fun note(n: RecordingNow, r: Recording) {
        keep(r)
        _now.value = n.copy(recording = r)
    }

    /** How much has been recorded, without the pauses. */
    val elapsed: Long get() = _now.value?.at(SystemClock.elapsedRealtime()) ?: 0

    /** [by] is the device it was pressed on. False when nothing was marked: two taps in one go are one highlight. */
    @Synchronized
    fun mark(by: String): Boolean {
        val n = _now.value ?: return false
        val at = elapsed
        if (n.paused || n.recording.marks.lastOrNull()?.let { at - it < DOUBLE_MS } == true) return false
        files.settle(n.recording.id)
        note(n, n.recording.copy(marks = n.recording.marks + at).with(Happened(Happened.HIGHLIGHT, at, clock(), by = by)))
        changed()
        return true
    }

    @Synchronized
    fun pause(on: Boolean) {
        val n = _now.value ?: return
        if (n.paused == on) return
        try { if (on) mic?.pause() else mic?.resume() } catch (e: IllegalStateException) {
            Log.w(TAG, "can't ${if (on) "pause" else "go on"}", e)
            return
        }
        // Now, before saving: it may take a while, and the microphone has already changed over.
        val tick = SystemClock.elapsedRealtime()
        val at = n.at(tick)
        val time = clock(tick)
        silent = 0
        val r = if (on) n.recording.with(Happened(Happened.PAUSE, at, time)) else n.recording.copy(resumed = n.recording.resumed + Resumed(at, time)).with(Happened(Happened.RESUME, at, time))
        keep(r)
        _now.value = n.copy(recording = r, elapsedMs = at, since = tick, paused = on)
        if (on) _problem.value = null
        onPause?.invoke(on)
        changed()
    }

    /** Where it is now. Without a word to the other screens: they don't show it while it runs. */
    @Synchronized
    fun place(lat: Double, lon: Double, accuracy: Float?, time: Long) {
        val n = _now.value ?: return
        if (n.recording.places.size >= MAX_PLACES) return
        note(n, n.recording.copy(places = n.recording.places + Place(elapsed, lat, lon, accuracy, time)))
    }

    /** [why] for whoever reads it later: [STOPPED], or what went wrong. */
    @Synchronized
    fun end(why: String) {
        val n = _now.value ?: return
        val took = elapsed
        onPause = null
        val m = mic
        mic = null
        // stop() throws when nothing was recorded yet.
        runCatching { m?.stop() }
        m?.release()
        keep(n.recording.copy(durationMs = took, ended = true).with(Happened(Happened.ENDED, took, clock(), why = why)))
        _now.value = null
        if (why == CLOSED) say(ENDED_EARLY)
        changed()
    }

    /** Everything finished on this device. Not while one is just beginning: it would look like one that was cut off. */
    @Synchronized
    fun finished(): List<Recording> = files.waiting(_now.value?.recording?.id).also { all ->
        val cut = all.filter { r -> r.events.lastOrNull()?.why == CUT_OFF && told.add(r.id) }
        if (cut.isNotEmpty() && _now.value == null && _problem.value == null) say(ENDED_EARLY)
    }

    /** Older Androids don't tell that they silence us. A live microphone is never exactly zero. */
    @Synchronized
    private fun listen() {
        val loud = runCatching { mic?.maxAmplitude }.getOrNull() ?: 0
        silent = if (loud == 0 && _now.value?.paused == false) silent + 1 else 0
        if (silent >= 2) heard(false, silent * CHECK_MS) else if (loud > 0) heard(true)
    }

    /** Runs as long as the recording. Ends a forgotten one, and one that would fill the device. */
    suspend fun lookAfter(id: String, onEnd: (why: String) -> Unit) {
        while (true) {
            delay(CHECK_MS)
            val n = _now.value?.takeIf { it.recording.id == id } ?: return
            listen()
            withContext(Dispatchers.IO) { files.settle(id) }
            val free = files.sound(id).parentFile?.usableSpace ?: Long.MAX_VALUE
            val why = if (SystemClock.elapsedRealtime() - n.since + n.elapsedMs > MAX_MS) TOO_LONG else if (free < MIN_FREE) FULL else null
            if (why != null) {
                say(why)
                onEnd(why)
                return
            }
        }
    }

    companion object {
        private const val TOO_LONG = "Stopped after 12 hours."
        private const val FULL = "Stopped: storage is full."
        const val TAG = "OpenComsRecorder"
        const val MIC_BUSY = "The microphone is busy. Try again."
        const val MAX_MS = 12 * 3_600_000L
        const val STOPPED = "stopped by the person"
        const val BROKEN = "microphone error"
        const val CLOSED = "Android closed the recorder"
        /** the battery was empty, the app was updated, or Android closed it */
        const val CUT_OFF = "cut off"
        const val ENDED_EARLY = "The last recording ended early. What was heard until then is kept."
        const val UPDATE_LATER = "Stop the recording first. An update would end it."
        private const val RATE = 16_000
        private const val BIT_RATE = 32_000
        /** only for silence that comes and goes; the rest is always noted */
        private const val MAX_EVENTS = 2_000
        private const val MAX_PLACES = 1_000
        private const val DOUBLE_MS = 600L
        private const val CHECK_MS = 5_000L
        /** Android refuses to write long before nothing is left */
        private const val MIN_FREE = 500L * 1024 * 1024
    }
}
