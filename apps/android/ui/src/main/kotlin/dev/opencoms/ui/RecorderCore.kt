package dev.opencoms.ui

import android.content.Context
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.opencoms.protocol.Place
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.RecordingNow
import dev.opencoms.protocol.Resumed
import dev.opencoms.protocol.adtsMillis
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.TimeZone
import java.util.UUID

/** Recordings made on this device: `<id>.aac` with its `<id>.json`. */
class RecordingFiles(private val dir: File) {
    fun sound(id: String) = File(dir, "$id.aac")
    private fun meta(id: String) = File(dir, "$id.json")

    fun save(r: Recording) {
        dir.mkdirs()
        meta(r.id).writeText(Protocol.json.encodeToString(Recording.serializer(), r))
    }

    fun delete(id: String) {
        sound(id).delete()
        meta(id).delete()
    }

    /** Finished ones, oldest first. One that the device went off in is finished as far as its sound goes. [running] isn't. */
    fun waiting(running: String? = null): List<Recording> = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
        val r = runCatching { Protocol.json.decodeFromString(Recording.serializer(), f.readText()) }.getOrNull() ?: return@mapNotNull null
        val sound = sound(r.id)
        when {
            r.id == running -> null
            sound.length() == 0L -> { delete(r.id); null }
            r.ended -> r
            else -> r.copy(durationMs = adtsMillis(sound), ended = true).also(::save)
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

    private var mic: MediaRecorder? = null
    private val main = Handler(Looper.getMainLooper())

    val inCall: Boolean get() = context.getSystemService(AudioManager::class.java).mode.let { it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION }

    fun say(problem: String?) { _problem.value = problem }

    /** Throws when the microphone can't be had. [onBroken] comes when it's lost for good. */
    @Synchronized
    fun begin(onBroken: () -> Unit) {
        if (mic != null) return
        val r = Recording(UUID.randomUUID().toString(), System.currentTimeMillis(), zone = TimeZone.getDefault().id, device = Build.MODEL)
        val file = files.sound(r.id).also { it.parentFile?.mkdirs() }
        val m = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            m.setAudioSource(MediaRecorder.AudioSource.MIC)
            // Plays up to its last frame even if the battery dies. About 14 MB an hour.
            m.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            m.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            m.setAudioChannels(1)
            m.setAudioSamplingRate(16_000)
            m.setAudioEncodingBitRate(32_000)
            m.setOutputFile(file.path)
            m.setOnErrorListener { _, what, _ ->
                Log.w(TAG, "microphone error $what")
                say("The recording stopped early.")
                onBroken()
            }
            m.prepare()
            if (Build.VERSION.SDK_INT >= 29) m.registerAudioRecordingCallback({ main.post(it) }, object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                    if (mic === m) heard(configs.none { it.isClientSilenced })
                }
            })
            m.start()
        } catch (e: Exception) {
            m.release()
            file.delete()
            throw e
        }
        mic = m
        files.save(r)
        _problem.value = null
        _now.value = RecordingNow(r, 0, SystemClock.elapsedRealtime())
        changed()
    }

    private fun heard(sound: Boolean) { _problem.value = if (sound) null else deaf(inCall) }

    /** How much has been recorded, without the pauses. */
    val elapsed: Long get() = _now.value?.at(SystemClock.elapsedRealtime()) ?: 0

    /** False when nothing was marked: two taps in one go are one highlight. */
    @Synchronized
    fun mark(): Boolean {
        val n = _now.value ?: return false
        val at = elapsed
        if (n.paused || n.recording.marks.lastOrNull()?.let { at - it < DOUBLE_MS } == true) return false
        val r = n.recording.copy(marks = n.recording.marks + at)
        files.save(r)
        _now.value = n.copy(recording = r)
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
        val at = elapsed
        val r = if (on) n.recording else n.recording.copy(resumed = n.recording.resumed + Resumed(at, System.currentTimeMillis())).also(files::save)
        _now.value = n.copy(recording = r, elapsedMs = at, since = SystemClock.elapsedRealtime(), paused = on)
        if (on) _problem.value = null
        changed()
    }

    /** Where it is now. Without a word to the other screens: they don't show it while it runs. */
    @Synchronized
    fun place(lat: Double, lon: Double, accuracy: Float?) {
        val n = _now.value ?: return
        if (n.recording.places.size >= MAX_PLACES) return
        val r = n.recording.copy(places = n.recording.places + Place(elapsed, lat, lon, accuracy))
        files.save(r)
        _now.value = n.copy(recording = r)
    }

    @Synchronized
    fun end() {
        val n = _now.value ?: return
        val took = elapsed
        val m = mic
        mic = null
        // stop() throws when nothing was recorded yet.
        runCatching { m?.stop() }
        m?.release()
        files.save(n.recording.copy(durationMs = took, ended = true))
        _now.value = null
        changed()
    }

    /** Everything finished on this device. Not while one is just beginning: it would look like one that was cut off. */
    @Synchronized
    fun finished(): List<Recording> = files.waiting(_now.value?.recording?.id)

    /** Runs as long as the recording. Ends a forgotten one, and one that would fill the device. */
    suspend fun lookAfter(id: String, onEnd: () -> Unit) {
        var silent = 0
        while (true) {
            delay(CHECK_MS)
            val n = _now.value?.takeIf { it.recording.id == id } ?: return
            // Older Androids don't tell that they silence us. A live microphone is never exactly zero.
            val loud = synchronized(this) { runCatching { mic?.maxAmplitude }.getOrNull() ?: 0 }
            silent = if (loud == 0 && !n.paused) silent + 1 else 0
            if (silent >= 2) heard(false) else if (loud > 0) heard(true)
            val free = files.sound(id).parentFile?.usableSpace ?: Long.MAX_VALUE
            val why = if (SystemClock.elapsedRealtime() - n.since + n.elapsedMs > MAX_MS) "Stopped after 12 hours." else if (free < MIN_FREE) "Stopped: storage is full." else null
            if (why != null) {
                say(why)
                onEnd()
                return
            }
        }
    }

    companion object {
        const val TAG = "OpenComsRecorder"
        const val MIC_BUSY = "The microphone is busy. Try again."
        const val MAX_MS = 12 * 3_600_000L
        private const val MAX_PLACES = 1_000
        private const val DOUBLE_MS = 600L
        private const val CHECK_MS = 5_000L
        private const val MIN_FREE = 150L * 1024 * 1024
    }
}
