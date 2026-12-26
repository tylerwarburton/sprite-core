package dev.opencoms.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import dev.opencoms.ui.PlaceLog
import dev.opencoms.ui.RecorderCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/**
 * Holds the microphone while the screen is off or another app is open, then sends the recording to the phone.
 * The watch shows it all the time: a chip on the watch face, and Android's own microphone dot.
 */
class RecorderService : Service() {
    private val recorder get() = WatchApp.instance.hub.recorder
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val awake by lazy { StayAwake(this, "recorder", RecorderCore.MAX_MS + 60_000) }
    private val running get() = recorder.now.value != null
    private val places by lazy { PlaceLog(this, recorder.core::place) }
    /** Recordings being sent. A new one may begin and even end meanwhile. */
    private var sending = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_NOT_STICKY
        try {
            val where = recorder.places && PlaceLog.allowed(this)
            show(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or if (where) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0, RECORDING)
            recorder.core.begin(onBroken = { finish(RecorderCore.BROKEN) })
            if (where) {
                places.start()
                recorder.core.onPause = places::pause
            }
            awake.set(true)
            recorder.service = this
            recorder.buzz(120)
            val id = recorder.now.value?.recording?.id
            if (id != null) {
                scope.launch { recorder.core.lookAfter(id, ::finish) }
                scope.launch { tell(id) }
            }
        } catch (e: Exception) {
            Log.w(Recorder.TAG, "can't record", e)
            recorder.core.say(RecorderCore.MIC_BUSY)
            if (sending == 0) stopSelf()
        }
        return START_NOT_STICKY
    }

    /** On the watch face and in the notification, for as long as [id] runs. Trouble also buzzes: the screen is off most of the time. */
    private suspend fun tell(id: String) {
        var shown = RECORDING
        combine(recorder.now, recorder.problem) { n, problem -> n to problem }
            .takeWhile { (n, _) -> n?.recording?.id == id }
            .collect { (n, problem) ->
                val text = if (n?.paused == true) "Paused" else problem ?: RECORDING
                if (text == shown || recorder.now.value == null) return@collect
                if (problem != null) recorder.buzz(400)
                shown = text
                getSystemService(NotificationManager::class.java).notify(ID, notification(text))
            }
    }

    /** Stops recording and stays until the phone has it, or can't be reached. */
    fun finish(why: String) {
        if (!running) return
        end(why)
        try {
            show(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, "Sending to phone")
        } catch (e: Exception) {
            Log.w(Recorder.TAG, "can't stay to send", e)
        }
        sending++
        scope.launch {
            try {
                recorder.deliver()
            } finally {
                sending--
                if (!running && sending == 0) stopSelf()
            }
        }
    }

    private fun end(why: String) {
        places.stop()
        recorder.core.end(why)
        recorder.service = null
        recorder.buzz(300)
        awake.set(false)
    }

    override fun onDestroy() {
        if (running) end(RecorderCore.CLOSED)
        scope.cancel()
        super.onDestroy()
    }

    private fun show(type: Int, text: String) = ServiceCompat.startForeground(this, ID, notification(text), type)

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recorder", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, ID, Intent(this, RecordingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
        OngoingActivity.Builder(this, ID, n)
            .setStaticIcon(R.drawable.ic_notification)
            .setTouchIntent(open)
            .setStatus(Status.Builder().addTemplate(text).build())
            .build().apply(this)
        return n.build()
    }

    private companion object {
        const val CHANNEL = "recorder"
        const val ID = 2
        const val RECORDING = "Recording"
    }
}
