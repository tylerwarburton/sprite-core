package dev.opencoms.wear

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import dev.opencoms.ui.Log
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
import dev.opencoms.protocol.RecordingNow
import dev.opencoms.ui.PlaceLog
import dev.opencoms.ui.RecorderCore
import dev.opencoms.ui.RecordingFiles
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
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** What the recorder's page says under its button. */
internal enum class Delivery { NONE, SENDING, WAITING, SENT }

/**
 * The recorder as the screens see it. [RecorderService] holds the microphone. It runs only between a press on
 * Record and Stop, never by itself.
 */
class Recorder(private val context: Context, private val scope: CoroutineScope, private val node: suspend () -> String?) {
    internal val core = RecorderCore(
        context, RecordingFiles(File(context.filesDir, "recordings")),
        deaf = { inCall -> if (inCall) "Can't hear during a call here" else "Can't hear. Is the microphone off?" },
        changed = ::tellPhone,
    )

    private val _on = MutableStateFlow(false)
    /** Switched on in the phone app. */
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private val prefs = context.getSharedPreferences("opencoms_recorder", Context.MODE_PRIVATE)

    /** Switched on in the phone app: note where it records. */
    @Volatile var places = false
        private set

    /** Chosen in the phone app too: the exact place, or only the general area. */
    @Volatile var exact = true
        private set

    /** What the person said to [PlaceLog.WHY]. Null until then, and again when the app was closed. */
    @Volatile var placesOk: Boolean? = null

    /** Said before Android asks, so ask only once that was read. */
    val explainPlaces: Boolean get() = placesOk == null && placesToAsk.isNotEmpty()

    /** What Android still has to allow. Whoever allowed only the general area here is asked for the exact place once, not every time. */
    val placesToAsk: List<String> get() = when {
        !places -> emptyList()
        !PlaceLog.allowed(context) -> PlaceLog.permissions(exact && PlaceLog.exactOffered(context))
        exact && PlaceLog.exactOffered(context) && !PlaceLog.exactAllowed(context) && !prefs.getBoolean(ASKED, false) -> PlaceLog.permissions(true)
        else -> emptyList()
    }

    fun answered(ok: Boolean) {
        placesOk = ok
        if (exact) prefs.edit().putBoolean(ASKED, true).apply()
    }

    val now: StateFlow<RecordingNow?> get() = core.now

    private val _delivery = MutableStateFlow(Delivery.NONE)
    internal val delivery: StateFlow<Delivery> = _delivery.asStateFlow()

    val problem: StateFlow<String?> get() = core.problem

    @Volatile internal var service: RecorderService? = null

    // Above init, which may use it from another thread right away.
    private val telling = Mutex()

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
                if (now.value == null) tellPhone()
            } catch (e: Exception) {
                Log.w(TAG, "can't read whether the recorder is on", e)
            }
        }
    }

    private fun read(item: DataItem) {
        if (item.uri.path != RecorderWire.PATH_ON) return
        val map = DataMapItem.fromDataItem(item).dataMap
        // The Google Play build has no recorder (src/release/AndroidManifest.xml).
        _on.value = !BuildConfig.PLAY && map.getBoolean(RecorderWire.KEY)
        places = map.getBoolean(RecorderWire.PLACES)
        exact = map.getBoolean(RecorderWire.EXACT, true)
        // Chosen again later, it's a new wish.
        if (!exact) prefs.edit().remove(ASKED).apply()
    }

    val elapsed: Long get() = core.elapsed

    /** Only from a screen the person is looking at: Android gives the microphone to nothing else. */
    fun start() {
        if (now.value != null) return
        core.say(null)
        _delivery.value = Delivery.NONE
        try {
            ContextCompat.startForegroundService(context, Intent(context, RecorderService::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "can't start", e)
            core.say(RecorderCore.MIC_BUSY)
        }
    }

    fun mark(by: String = "watch") { if (core.mark(by)) buzz(60) }

    fun pause(on: Boolean) {
        core.pause(on)
        buzz(60)
    }

    /** Also from the phone, on another thread. */
    fun stop() { service?.let { Handler(Looper.getMainLooper()).post { it.finish(RecorderCore.STOPPED) } } }

    fun onDo(what: String) = when (what) {
        RecorderWire.MARK -> mark("phone")
        RecorderWire.PAUSE -> pause(true)
        RecorderWire.RESUME -> pause(false)
        RecorderWire.STOP -> stop()
        else -> {}
    }

    /** One after the other, each with what's true at its turn, so the last word is the newest. */
    private fun tellPhone() {
        scope.launch { telling.withLock {
            try {
                val waiting = withContext(Dispatchers.IO) { core.finished().size }
                val now = core.now.value?.let { it.copy(recording = it.recording.copy(places = emptyList(), events = emptyList()), elapsedMs = core.elapsed, since = System.currentTimeMillis()) }
                val json = Protocol.json.encodeToString(RecorderNow.serializer(), RecorderNow(now, waiting))
                val req = PutDataMapRequest.create(RecorderWire.PATH_NOW)
                req.dataMap.putString(RecorderWire.KEY, json)
                Wearable.getDataClient(context).putDataItem(req.asPutDataRequest().setUrgent()).await()
            } catch (e: Exception) {
                Log.w(TAG, "can't tell the phone", e)
            }
        } }
    }

    // ------------------------------------------------ to the phone

    private val sending = Mutex()
    private var triedAt = -RETRY_MS
    private val awake = StayAwake(context, "recording", 15 * 60_000L)

    /** The phone just showed that it's there. */
    internal fun phoneSeen() {
        if (now.value != null || SystemClock.elapsedRealtime() - triedAt < RETRY_MS) return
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
                val left = withContext(Dispatchers.IO) { core.finished() }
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
            tellPhone()
        }
    }

    private suspend fun sendOne(r: Recording) = withContext(Dispatchers.IO) {
        val phone = withTimeoutOrNull(OPEN_MS) { node() } ?: throw PhoneAway()
        val channels = Wearable.getChannelClient(context)
        val ch = withTimeoutOrNull(OPEN_MS) { channels.openChannel(phone, RecorderWire.PATH_AUDIO).await() } ?: throw PhoneAway()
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
                if (!AudioLane.watched(input, output, close = { channels.close(ch) }) { i, o -> AudioLane.send(r, core.files.sound(r.id), i, o) }) throw java.io.IOException("the phone didn't keep it")
                core.files.delete(r.id)
                Log.i(TAG, "a recording of ${r.durationMs} ms is on the phone")
            } finally {
                ping.cancel()
                watcher.cancel()
            }
        }
    }

    internal fun buzz(ms: Long) {
        try {
            context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
            Log.w(TAG, "vibrate failed", e)
        }
    }

    companion object {
        internal const val TAG = RecorderCore.TAG
        private const val ASKED = "asked_exact"
        private const val RETRY_MS = 60_000L
        private const val OPEN_MS = 30_000L
        private const val PING_MS = 5_000L
    }
}
