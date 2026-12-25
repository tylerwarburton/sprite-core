package dev.opencoms.wear

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Holds the microphone while the screen is off or another app is open, then sends the recording to the phone.
 * The watch shows it all the time: a chip on the watch face, and Android's own microphone dot.
 */
class RecorderService : Service() {
    private val recorder get() = WatchApp.instance.hub.recorder
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val awake by lazy { StayAwake(this, "recorder", MAX_MS + 60_000) }
    private var mic: MediaRecorder? = null
    /** Recordings being sent. A new one may begin and even end meanwhile. */
    private var sending = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (mic != null) return START_NOT_STICKY
        try {
            show(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, "Recording")
            begin()
        } catch (e: Exception) {
            Log.w(Recorder.TAG, "can't record", e)
            recorder.failed(Recorder.MIC_BUSY)
            letGo()
            if (sending == 0) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        val r = recorder.newRecording()
        val file = recorder.files.sound(r.id).also { it.parentFile?.mkdirs() }
        val m = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        mic = m
        m.setAudioSource(MediaRecorder.AudioSource.MIC)
        // Plays up to its last frame even if the battery dies. About 14 MB an hour.
        m.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
        m.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        m.setAudioChannels(1)
        m.setAudioSamplingRate(16_000)
        m.setAudioEncodingBitRate(32_000)
        m.setOutputFile(file.path)
        m.setOnErrorListener { _, what, _ ->
            Log.w(Recorder.TAG, "microphone error $what")
            recorder.failed("The recording stopped early.")
            finish()
        }
        m.prepare()
        m.start()
        awake.set(true)
        recorder.service = this
        recorder.began(r)
        scope.launch { lookAfter(m, file) }
    }

    /** Ends a forgotten recording, and one that would fill the watch. Says so when there is no sound at all. */
    private suspend fun lookAfter(m: MediaRecorder, file: File) {
        var silent = 0
        m.maxAmplitude // the first reading is always 0
        while (mic === m) {
            delay(CHECK_MS)
            if (mic !== m) return
            // Android gives nothing but zeros while a call or the privacy switch has the microphone.
            silent = if (m.maxAmplitude == 0) silent + 1 else 0
            recorder.failedOrFine(if (silent >= 2) "No sound. Is the microphone blocked?" else null)
            if (recorder.elapsed > MAX_MS || (file.parentFile?.usableSpace ?: Long.MAX_VALUE) < MIN_FREE) {
                recorder.failed(if (recorder.elapsed > MAX_MS) "Stopped after 12 hours." else "The watch is full.")
                finish()
            }
        }
    }

    /** Stops recording and stays until the phone has it, or can't be reached. */
    fun finish() {
        if (mic == null) return
        letGo()
        recorder.ended()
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
                if (mic == null && sending == 0) stopSelf()
            }
        }
    }

    private fun letGo() {
        val m = mic ?: return
        mic = null
        recorder.service = null
        // stop() throws when nothing was recorded yet.
        runCatching { m.stop() }
        m.release()
        awake.set(false)
    }

    override fun onDestroy() {
        if (mic != null) {
            letGo()
            recorder.ended()
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun show(type: Int, text: String) {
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
        ServiceCompat.startForeground(this, ID, n.build(), type)
    }

    private companion object {
        const val CHANNEL = "recorder"
        const val ID = 2
        const val CHECK_MS = 5_000L
        const val MAX_MS = 12 * 3_600_000L
        const val MIN_FREE = 150L * 1024 * 1024
    }
}
