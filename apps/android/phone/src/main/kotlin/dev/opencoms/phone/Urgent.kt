package dev.opencoms.phone

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Protocol
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** An agent's message that can't wait rings like a call, if the person allowed that agent to, and not often. */
class Urgent(private val context: Context, private val notifier: Notifier, private val stopWatch: () -> Unit = {}) {
    private val prefs = context.getSharedPreferences("opencoms_urgent", Context.MODE_PRIVATE)

    private val _allowed = MutableStateFlow(prefs.getStringSet(K_ALLOWED, emptySet())!!.toSet())
    /** contact ids of the agents that may ring */
    val allowed: StateFlow<Set<String>> = _allowed.asStateFlow()

    fun allow(contactId: String, on: Boolean) {
        val now = if (on) _allowed.value + contactId else _allowed.value - contactId
        prefs.edit().putStringSet(K_ALLOWED, now).apply()
        _allowed.value = now
    }

    /** Counts it when the answer is yes. */
    @Synchronized
    fun mayRing(contactId: String, now: Long = System.currentTimeMillis()): Boolean {
        if (contactId !in _allowed.value) return false
        val rang = prefs.getString(K_RANG, "")!!.split(",").mapNotNull { it.toLongOrNull() }.filter { now - it in 0 until DAY_MS }
        if (rang.size >= Protocol.URGENT_PER_DAY || rang.any { now - it < Protocol.URGENT_GAP_MS }) return false
        prefs.edit().putString(K_RANG, (rang + now).joinToString(",")).commit()
        return true
    }

    /** Without this the call shows as a small pop-up, also on a locked phone. */
    val fullScreen: Boolean
        get() = Build.VERSION.SDK_INT < 34 || context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    fun fullScreenSettings(): Intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))

    /** Rings until it is answered, put off, or [RING_MS] have passed. The message itself is already in the inbox. */
    @android.annotation.SuppressLint("MissingPermission") // notifier.allowed
    fun ring(contact: Hub.Contact, why: String) {
        if (!notifier.allowed) return
        val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Urgent", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), sound)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 800, 600, 800, 600)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val screen = PendingIntent.getActivity(context, 1, UrgentActivity.intent(context, contact.id, why, answer = false), flags)
        val answer = PendingIntent.getActivity(context, 2, UrgentActivity.intent(context, contact.id, why, answer = true), flags)
        val later = PendingIntent.getBroadcast(context, 3, Intent(context, UrgentLater::class.java), flags)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(contact.name)
            .setContentText(why)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setLocalOnly(true)
            .setTimeoutAfter(RING_MS)
            .setContentIntent(screen)
            .setFullScreenIntent(screen, true)
            .addAction(0, "Later", later)
            .addAction(0, "Answer", answer)
            .build()
        // Repeats the sound and the vibration until it goes away.
        n.flags = n.flags or Notification.FLAG_INSISTENT
        NotificationManagerCompat.from(context).notify(TAG, 0, n)
    }

    /** Answered or put off, here or on the watch. */
    fun stop(tellWatch: Boolean = true) {
        notifier.cancel(TAG)
        _stopped.value++
        if (tellWatch) stopWatch()
    }

    private val _stopped = MutableStateFlow(0)
    /** changes when a call ends, so that its screen closes */
    val stopped: StateFlow<Int> = _stopped.asStateFlow()

    companion object {
        internal const val TAG = "urgent"
        internal const val CHANNEL = "urgent"
        internal const val RING_MS = 60_000L
        private const val DAY_MS = 86_400_000L
        private const val K_ALLOWED = "allowed"
        private const val K_RANG = "rang"
    }
}

/** "Later" on the notification. */
class UrgentLater : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = OpenComsApp.instance.hub.urgent.stop()
}

/** The call, also over a locked phone. It shows who and why; the message itself comes after unlocking. */
class UrgentActivity : ComponentActivity() {
    private val hub get() = (application as OpenComsApp).hub
    private val contactId = mutableStateOf("")
    private val why = mutableStateOf("")
    private var answering = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        open(intent)
        setContent {
            OpenComsTheme {
                val contact = hub.contacts().firstOrNull { it.id == contactId.value }
                UrgentScreen(contact?.kind, contact?.name ?: "Agent", why.value, onLater = ::later, onAnswer = ::answer)
            }
        }
        lifecycleScope.launch {
            // Answer closes it by itself, after unlocking.
            withTimeoutOrNull(Urgent.RING_MS) { hub.urgent.stopped.drop(1).first { !answering } }
            if (!answering) finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    private fun open(intent: Intent) {
        contactId.value = intent.getStringExtra(EXTRA_CONTACT).orEmpty()
        why.value = intent.getStringExtra(EXTRA_WHY).orEmpty()
        if (intent.getBooleanExtra(EXTRA_ANSWER, false)) answer()
    }

    private fun later() {
        hub.urgent.stop()
        finish()
    }

    private fun answer() {
        answering = true
        hub.urgent.stop()
        val lock = getSystemService(KeyguardManager::class.java)
        if (!lock.isKeyguardLocked) return talk()
        lock.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = talk()
        })
    }

    private fun talk() {
        startActivity(Intent(this, TalkActivity::class.java).putExtra(TalkActivity.EXTRA_CONTACT, contactId.value).putExtra(TalkActivity.EXTRA_SHOW_REPLY, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    companion object {
        private const val EXTRA_CONTACT = "contact"
        private const val EXTRA_WHY = "why"
        private const val EXTRA_ANSWER = "answer"

        fun intent(context: Context, contactId: String, why: String, answer: Boolean): Intent =
            Intent(context, UrgentActivity::class.java).putExtra(EXTRA_CONTACT, contactId).putExtra(EXTRA_WHY, why).putExtra(EXTRA_ANSWER, answer)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

@Composable
internal fun UrgentScreen(kind: String?, name: String, why: String, onLater: () -> Unit, onAnswer: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        AiBadge(Brands.of(kind, name), "surprised", Modifier.size(160.dp))
        Spacer(Modifier.height(24.dp))
        Text(name, color = Ink, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(why, color = Ink, fontSize = 20.sp, lineHeight = 27.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.weight(1.4f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            CallButton("Later", Card, Ink, Modifier.weight(1f), onLater)
            CallButton("Answer", Good, Bg, Modifier.weight(1f), onAnswer)
        }
    }
}

@Composable
private fun CallButton(text: String, color: Color, ink: Color, modifier: Modifier, onClick: () -> Unit) {
    Button(onClick, modifier.heightIn(min = 68.dp), shape = CircleShape, colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = ink)) {
        Text(text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Which agents may ring. */
@Composable
internal fun UrgentSettingsScreen(hub: Hub, onBack: () -> Unit) {
    val allowed by hub.urgent.allowed.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val contacts = remember(agents) { hub.contacts().filter { it.id != Hub.DEMO } }
    val context = LocalContext.current
    val full = remember { mutableStateOf(hub.urgent.fullScreen) }
    LifecycleResumeEffect(Unit) {
        full.value = hub.urgent.fullScreen
        onPauseOrDispose {}
    }
    Page(onBack, title = "Urgent calls") {
        Spacer(Modifier.height(12.dp))
        Heading("Who may ring you?", "At most 3 times a day")
        Spacer(Modifier.height(20.dp))
        CardGroup {
            contacts.forEachIndexed { i, c ->
                if (i > 0) RowDivider()
                ListRow(c.name, onClick = { hub.urgent.allow(c.id, c.id !in allowed) }, leading = { AiBadge(Brands.of(c.kind), "idle", Modifier.size(44.dp)) }) { Tick(c.id in allowed) }
            }
        }
        if (!full.value && allowed.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            BigButton("Show calls on the lock screen") { runCatching { context.startActivity(hub.urgent.fullScreenSettings()) } }
        }
        Spacer(Modifier.height(24.dp))
    }
}
