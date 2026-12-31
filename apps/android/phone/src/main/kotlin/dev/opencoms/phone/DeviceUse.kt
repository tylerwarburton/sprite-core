package dev.opencoms.phone

import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.opencoms.protocol.DeviceDidBody
import dev.opencoms.protocol.DeviceDoBody
import dev.opencoms.protocol.Envelope

/** Decides whether an agent may do this now. The doing itself is in DeviceHands.kt, the same on phone and watch. */
internal class DeviceGate(private val now: () -> Long = System::currentTimeMillis) {
    private val seen = LinkedHashSet<String>()

    /** Null: go ahead. [asked]: the person sent the message it belongs to to this agent, and it has no answer yet. [on]: they allowed it. */
    @Synchronized
    fun refusal(env: Envelope, d: DeviceDoBody, asked: Boolean, on: Boolean): String? = when {
        !on -> DeviceDidBody.OFF
        !asked || now() - env.ts > MOST_MS -> DeviceDidBody.LATE
        d.action !in DeviceDoBody.ACTIONS -> DeviceDidBody.CANT
        else -> null
    }

    /** False when this one came before: the relay may bring it twice. */
    @Synchronized
    fun first(id: String): Boolean {
        if (seen.size >= REMEMBERED) seen.remove(seen.first())
        return seen.add(id)
    }

    private val onWatch = HashMap<String, Envelope>()

    /** Remembers what the watch was asked to do, until it says what became of it. */
    @Synchronized
    fun toWatch(env: Envelope) {
        onWatch.values.removeAll { now() - it.ts > MOST_MS }
        onWatch[env.id] = env
    }

    /** What the watch's answer is about. Null when it's too late to matter: nothing may start then. */
    @Synchronized
    fun fromWatch(id: String): Envelope? = onWatch.remove(id)?.takeIf { now() - it.ts <= MOST_MS }

    companion object {
        /** A timer that starts long after it was asked for is worse than none. */
        const val MOST_MS = 60_000L
        private const val REMEMBERED = 200
    }
}

/** May this agent use the phone and watch? Only for one whose computer can offer it. */
@Composable
internal fun DeviceUseCard(hub: Hub, vendor: String) {
    val set by hub.deviceUse.set.collectAsState()
    val agents by hub.agents.collectAsState()
    val mine = agents.filter { it.usesDevice == true && (it.vendor ?: it.kind) == vendor }.map { Hub.PC + it.id }
    if (mine.isEmpty()) return
    val on = mine.all { set[it] ?: ScreenSwitch.AT_FIRST }
    Spacer(Modifier.height(16.dp))
    CardGroup {
        SwitchRow("Use this phone and watch", "Timers, alarms, music, directions, settings, drafts", on) { hub.deviceUse.turn(mine, it) }
        if (on) QuietRow()
    }
}

/** Android asks for this one on a page of its own. Without it the agent opens Do Not Disturb, and the person switches it. */
@Composable
private fun QuietRow() {
    val context = LocalContext.current
    fun allowed() = context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
    var ok by remember { mutableStateOf(allowed()) }
    LifecycleResumeEffect(Unit) {
        ok = allowed()
        onPauseOrDispose {}
    }
    if (ok) return
    RowDivider()
    ListRow("Do Not Disturb", "Allow it, so an agent can switch it when you ask", {
        runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
    }) { RowStatus(false) }
}
