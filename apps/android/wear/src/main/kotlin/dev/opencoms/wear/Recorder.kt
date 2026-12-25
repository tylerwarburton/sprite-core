package dev.opencoms.wear

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import dev.opencoms.protocol.AudioLane
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.RecorderNow
import dev.opencoms.protocol.RecorderWire
import dev.opencoms.protocol.Recording
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Recordings on the watch's own storage: `<id>.aac` with its `<id>.json`. */
internal class RecordingFiles(private val dir: File) {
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

    /** Finished ones, oldest first. One that the watch went off in is finished as far as its sound goes. [running] isn't. */
    fun waiting(running: String? = null): List<Recording> = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
        val r = runCatching { Protocol.json.decodeFromString(Recording.serializer(), f.readText()) }.getOrNull() ?: return@mapNotNull null
        val sound = sound(r.id)
        when {
            r.id == running -> null
            sound.length() == 0L -> { delete(r.id); null }
            r.ended -> r
            else -> r.copy(durationMs = (sound.lastModified() - r.startedAt).coerceAtLeast(0), ended = true).also(::save)
        }
    }.sortedBy { it.startedAt }
}

/** What the recorder's page says under its button. */
internal enum class Delivery { NONE, SENDING, WAITING, SENT }

/**
 * The recorder as the screens see it. [RecorderService] holds the microphone. It runs only between a press on
 * Record and Stop, never by itself.
 */
class Recorder(private val context: Context, private val scope: CoroutineScope, private val node: suspend () -> String?) {
    internal val files = RecordingFiles(File(context.filesDir, "recordings"))

    private val _on = MutableStateFlow(false)
    /** Switched on in the phone app. */
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private val _now = MutableStateFlow<Recording?>(null)
    val now: StateFlow<Recording?> = _now.asStateFlow()

    private val _delivery = MutableStateFlow(Delivery.NONE)
    internal val delivery: StateFlow<Delivery> = _delivery.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    /** by SystemClock.elapsedRealtime */
    @Volatile private var beganAt = 0L
    @Volatile internal var service: RecorderService? = null

    private val onData = DataClient.OnDataChangedListener { events -> events.forEach { read(it.dataItem) } }

    init {
        scope.launch {
            try {
                val data = Wearable.getDataClient(context)
                data.addListener(onData).await()
                val items = data.dataItems.await()
                items.forEach(::read)
                items.release()
                // Whatever the phone still shows from before the app was closed is over.
                if (_now.value == null) tellPhone()
            } catch (e: Exception) {
                Log.w(TAG, "can't read whether the recorder is on", e)
            }
        }
    }

    private fun read(item: DataItem) {
        if (item.uri.path == RecorderWire.PATH_ON) _on.value = DataMapItem.fromDataItem(item).dataMap.getBoolean(RecorderWire.KEY)
    }

    val elapsed: Long get() = SystemClock.elapsedRealtime() - beganAt

    /** Only from a screen the person is looking at: Android gives the microphone to nothing else. */
    fun start() {
        if (_now.value != null) return
        _problem.value = null
        try {
            ContextCompat.startForegroundService(context, Intent(context, RecorderService::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "can't start", e)
            _problem.value = MIC_BUSY
        }
    }

    @Synchronized
    fun mark() {
        val r = _now.value ?: return
        val at = elapsed
        // Two taps in one go are one highlight.
        if (at - (r.marks.lastOrNull() ?: -DOUBLE_MS) < DOUBLE_MS) return
        r.copy(marks = r.marks + at).let {
            _now.value = it
            files.save(it)
        }
        buzz(60)
        tellPhone()
    }

    /** Also from the phone, on another thread. */
    fun stop() { service?.let { Handler(Looper.getMainLooper()).post(it::finish) } }

    fun onDo(what: String) = when (what) {
        RecorderWire.MARK -> mark()
        RecorderWire.STOP -> stop()
        else -> {}
    }

    // ------------------------------------------------ from the service

    internal fun newRecording() = Recording(UUID.randomUUID().toString(), System.currentTimeMillis())

    internal fun began(r: Recording) {
        beganAt = SystemClock.elapsedRealtime()
        files.save(r)
        _delivery.value = Delivery.NONE
        _now.value = r
        buzz(120)
        tellPhone()
    }

    @Synchronized
    internal fun ended() {
        val r = _now.value ?: return
        files.save(r.copy(durationMs = elapsed, ended = true))
        _now.value = null
        buzz(300)
        tellPhone()
    }

    internal fun failed(why: String) { _problem.value = why }

    /** Null = the microphone works again. */
    internal fun failedOrFine(why: String?) { _problem.value = why }

    private fun tellPhone() {
        val json = Protocol.json.encodeToString(RecorderNow.serializer(), RecorderNow(_now.value))
        scope.launch {
            try {
                val req = PutDataMapRequest.create(RecorderWire.PATH_NOW)
                req.dataMap.putString(RecorderWire.KEY, json)
                Wearable.getDataClient(context).putDataItem(req.asPutDataRequest().setUrgent()).await()
            } catch (e: Exception) {
                Log.w(TAG, "can't tell the phone", e)
            }
        }
    }

    // ------------------------------------------------ to the phone

    private val sending = Mutex()
    private var triedAt = -RETRY_MS
    private val awake = StayAwake(context, "recording", 15 * 60_000L)

    /** The phone just showed that it's there. */
    internal fun phoneSeen() {
        if (_now.value != null || SystemClock.elapsedRealtime() - triedAt < RETRY_MS) return
        triedAt = SystemClock.elapsedRealtime()
        scope.launch {
            if (!sending.tryLock()) return@launch
            try { deliverAll(tries = 1) } finally { sending.unlock() }
        }
    }

    /** Sends every finished recording, and deletes those the phone has. */
    internal suspend fun deliver() = sending.withLock { deliverAll(tries = 4) }

    private suspend fun deliverAll(tries: Int) {
        try {
            triedAt = SystemClock.elapsedRealtime()
            for (i in 0 until tries) {
                if (i > 0) delay(5_000L * i)
                val left = withContext(Dispatchers.IO) { files.waiting(_now.value?.id) }
                if (left.isEmpty()) {
                    if (_delivery.value != Delivery.NONE) _delivery.value = Delivery.SENT
                    return
                }
                _delivery.value = Delivery.SENDING
                awake.set(true)
                try {
                    left.forEach { sendOne(it) }
                    _delivery.value = Delivery.SENT
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "recording not sent yet: ${e.message}")
                }
            }
            _delivery.value = Delivery.WAITING
        } finally {
            awake.set(false)
        }
    }

    private suspend fun sendOne(r: Recording) = withContext(Dispatchers.IO) {
        val phone = node() ?: throw PhoneAway()
        val channels = Wearable.getChannelClient(context)
        val ch = channels.openChannel(phone, RecorderWire.PATH_AUDIO).await()
        coroutineScope {
            // Reads and writes block, so giving up closes the channel to free them.
            val watcher = launch { try { awaitCancellation() } finally { channels.close(ch) } }
            // Android can freeze the phone's app in the middle. A message wakes it.
            val ping = launch {
                while (true) {
                    delay(PING_MS)
                    runCatching { Wearable.getMessageClient(context).sendMessage(phone, RecorderWire.PATH_PING, ByteArray(0)).await() }
                }
            }
            try {
                val output = channels.getOutputStream(ch).await()
                val input = channels.getInputStream(ch).await()
                if (!AudioLane.send(r, files.sound(r.id), input, output)) throw java.io.IOException("the phone didn't keep it")
                files.delete(r.id)
                Log.i(TAG, "a recording of ${r.durationMs} ms is on the phone")
            } finally {
                ping.cancel()
                watcher.cancel()
            }
        }
    }

    private fun buzz(ms: Long) {
        try {
            context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
            Log.w(TAG, "vibrate failed", e)
        }
    }

    companion object {
        internal const val TAG = "OpenComsRecorder"
        internal const val MIC_BUSY = "The microphone is busy. Try again."
        private const val DOUBLE_MS = 600L
        private const val RETRY_MS = 60_000L
        private const val PING_MS = 5_000L
    }
}
