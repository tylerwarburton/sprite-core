package dev.opencoms.phone

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.opencoms.protocol.RecorderWire
import dev.opencoms.protocol.RecordingNow
import dev.opencoms.ui.PlaceLog
import dev.opencoms.ui.RecorderCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Android gives an ordinary app silence while a call runs on the same phone, on speaker too. The watch has its own microphone. */
internal const val NO_CALLS = "The phone can't hear its own calls. Put the call on speaker and record with your watch."

/**
 * Records with the phone's own microphone while the screen is off or another app is open. Its notification has
 * the buttons, so there's no need to come back to the app for them.
 */
class PhoneRecorderService : Service() {
    private val center get() = OpenComsApp.instance.hub.recorder
    private val core get() = center.core
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "opencoms:recorder").apply { setReferenceCounted(false) }
    }

    private val places by lazy { PlaceLog(this, core::place) }
    /** Fixed for one recording: Android wants the same reason each time the notification changes. */
    private var where = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            RecorderWire.MARK -> core.mark("phone")
            RecorderWire.PAUSE -> core.pause(true)
            RecorderWire.RESUME -> core.pause(false)
            RecorderWire.STOP -> finish(RecorderCore.STOPPED)
            else -> begin()
        }
        // A button of an old notification, with nothing running.
        if (core.now.value == null) stopSelf()
        return START_NOT_STICKY
    }

    private fun begin() {
        if (core.now.value != null) return
        try {
            where = center.places.value && PlaceLog.allowed(this)
            ServiceCompat.startForeground(this, ID, notification(null, null), types())
            core.begin(onBroken = { finish(RecorderCore.BROKEN) })
            if (where) {
                places.start()
                core.onPause = places::pause
            }
            val id = core.now.value?.recording?.id ?: return
            awake.acquire(RecorderCore.MAX_MS + 60_000)
            scope.launch { core.lookAfter(id, ::finish) }
            // Highlights, pauses and trouble show in the notification too.
            scope.launch {
                var deaf = false
                combine(core.now, core.problem) { n, problem -> n to problem }.collect { (n, problem) ->
                    if (n == null || core.now.value == null) return@collect // over by now
                    getSystemService(NotificationManager::class.java).notify(ID, notification(n, problem))
                    // Nobody looks at a phone that lies on the table with its screen off.
                    if (problem != null && !deaf) buzz()
                    deaf = problem != null
                }
            }
        } catch (e: Exception) {
            Log.w(RecorderCore.TAG, "can't record", e)
            core.say(RecorderCore.MIC_BUSY)
        }
    }

    private fun finish(why: String) {
        if (core.now.value == null) return
        places.stop()
        core.end(why)
        if (awake.isHeld) awake.release()
        center.collect()
        if (why != RecorderCore.STOPPED) endedEarly(this, core.problem.value ?: RecorderCore.ENDED_EARLY)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        finish(RecorderCore.CLOSED)
        scope.cancel()
        super.onDestroy()
    }

    private fun buzz() {
        // As a notification, or Android keeps quiet while the app isn't open.
        val use = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()
        @Suppress("DEPRECATION")
        runCatching { getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 200, 150, 200), -1), use) }
    }

    private fun types(): Int {
        val mic = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val location = if (where && Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        return mic or location
    }

    private fun notification(n: RecordingNow?, problem: String?): Notification {
        recorderChannel(this)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        fun button(what: String, label: String) =
            NotificationCompat.Action(0, label, PendingIntent.getService(this, what.hashCode(), Intent(this, javaClass).setAction(what), flags))
        val marks = n?.recording?.marks?.size ?: 0
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (n?.paused == true) "Paused" else "Recording")
            .setContentText(problem ?: if (marks > 0) "★ $marks" else null)
            .setContentIntent(PendingIntent.getActivity(this, ID, Intent(this, MainActivity::class.java).putExtra(EXTRA_OPEN, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags))
            .setOngoing(true)
            .setLocalOnly(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC) // it holds nothing that was said
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            // Counts along by itself.
            .setUsesChronometer(n?.paused != true).setShowWhen(n?.paused != true).setWhen(System.currentTimeMillis() - core.elapsed)
        if (n?.paused == true) b.addAction(button(RecorderWire.RESUME, "Go on")) else {
            b.addAction(button(RecorderWire.MARK, "Highlight"))
            b.addAction(button(RecorderWire.PAUSE, "Pause"))
        }
        b.addAction(button(RecorderWire.STOP, "Stop"))
        return b.build()
    }

    companion object {
        const val EXTRA_OPEN = "recorder"
        private const val ID = 7
    }
}

private const val CHANNEL = "recorder"
private const val ENDED_ID = 8

private fun recorderChannel(context: Context) = context.getSystemService(NotificationManager::class.java)
    .createNotificationChannel(NotificationChannel(CHANNEL, "Recorder", NotificationManager.IMPORTANCE_LOW))

/** Nobody pressed Stop, so say so outside the app too: the notification that was there while it ran is gone. */
internal fun endedEarly(context: Context, why: String) {
    recorderChannel(context)
    val open = PendingIntent.getActivity(
        context, ENDED_ID, Intent(context, MainActivity::class.java).putExtra(PhoneRecorderService.EXTRA_OPEN, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val note = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("The recording ended").setContentText(why).setStyle(NotificationCompat.BigTextStyle().bigText(why))
        .setContentIntent(open).setAutoCancel(true).build()
    runCatching { context.getSystemService(NotificationManager::class.java).notify(ENDED_ID, note) }
}

private fun allowed(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/** Everything recording needs, asked for once, with the reason next to it. Goes on by itself when it has what it must have. */
@Composable
internal fun RecorderSetup(onReady: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var mic by remember { mutableStateOf(allowed(context, Manifest.permission.RECORD_AUDIO)) }
    var notes by remember { mutableStateOf(Build.VERSION.SDK_INT < 33 || allowed(context, Manifest.permission.POST_NOTIFICATIONS)) }
    /** refused for good: Android doesn't ask again, only its settings help */
    var blocked by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        mic = allowed(context, Manifest.permission.RECORD_AUDIO)
        if (mic) blocked = false
        onPauseOrDispose {}
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        mic = allowed(context, Manifest.permission.RECORD_AUDIO)
        got[Manifest.permission.POST_NOTIFICATIONS]?.let { notes = it }
        blocked = !mic && (context as? Activity)?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false
        // Without notifications it still records, only without buttons outside the app.
        if (mic) onReady()
    }
    Page(onBack, title = "Recorder", bottom = {
        BigButton(if (blocked) "Open Android settings" else if (mic) "Got it" else "Allow") {
            val missing = listOfNotNull(
                Manifest.permission.RECORD_AUDIO.takeIf { !mic }, Manifest.permission.POST_NOTIFICATIONS.takeIf { !notes && Build.VERSION.SDK_INT >= 33 },
            )
            when {
                blocked -> runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
                missing.isEmpty() -> onReady()
                else -> ask.launch(missing.toTypedArray())
            }
        }
    }) {
        Spacer(Modifier.height(32.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Icon(Glyph.RECORD, Bad, 72.dp) }
        Spacer(Modifier.height(20.dp))
        Heading("Before you record")
        Spacer(Modifier.height(24.dp))
        CardGroup {
            ListRow("Microphone", if (blocked) "Turned off in Android's settings" else "To hear the room", onClick = {}, leading = { Icon(Glyph.MIC, Ink, 26.dp) }) { if (mic) RowStatus(true) }
            RowDivider()
            ListRow("Notifications", "Highlight and stop from any screen", onClick = {}, leading = { Icon(Glyph.INBOX, Ink, 26.dp) }) { if (notes) RowStatus(true) }
            RowDivider()
            ListRow("Tell people first", "Some places need everyone's OK", onClick = {}, leading = { Icon(Glyph.PHONE, Ink, 26.dp) }) {}
        }
        Spacer(Modifier.height(24.dp))
    }
}
