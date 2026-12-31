package dev.opencoms.phone

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.delay

/** Who may ring and what the watch does with a message. */
@Composable
internal fun CallsScreen(hub: Hub, onBack: () -> Unit) {
    val allowed by hub.urgent.allowed.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val chats by hub.inbox.chats.collectAsStateWithLifecycle()
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val contacts = remember(agents, conns, chats, relay) { hub.contacts().filter { it.id != Hub.DEMO } }
    val watches by hub.watches.all.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var full by remember { mutableStateOf(hub.urgent.fullScreen) }
    var mayNotify by remember { mutableStateOf(hub.notifier.allowed) }
    LifecycleResumeEffect(Unit) {
        full = hub.urgent.fullScreen
        mayNotify = hub.notifier.allowed
        onPauseOrDispose {}
    }
    LaunchedEffect(Unit) { hub.urgent.questionSeen() }
    val callers = contacts.filter { it.id in allowed }
    Page(onBack, title = "Calls and messages") {
        Lead("All your agents can leave messages. Who may also ring you?")
        CardGroup {
            contacts.forEachIndexed { i, c ->
                if (i > 0) RowDivider()
                ListRow(c.name, onClick = { hub.urgent.allow(c.id, c.id !in allowed) }, leading = { AiBadge(Brands.of(c.kind), "idle", Modifier.size(44.dp)) }) { Tick(c.id in allowed) }
            }
        }
        Note("Only when it's urgent")
        if (!watches.isNullOrEmpty()) WatchAlertChoices(hub.watchAlerts)
        if (callers.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            when {
                !mayNotify -> BigButton("Allow notifications") {
                    runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
                }
                !full -> BigButton("Show calls on the lock screen") { runCatching { context.startActivity(hub.urgent.fullScreenSettings()) } }
                else -> {
                    var trying by remember { mutableStateOf(false) }
                    LaunchedEffect(trying) {
                        if (trying) {
                            delay(Hub.TRY_CALL_MS + 2_000)
                            trying = false
                        }
                    }
                    BigButton(if (trying) "Lock your phone now" else "Try a call", enabled = !trying) {
                        trying = true
                        hub.tryCall(callers.first())
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
internal fun Note(text: String) {
    Text(text, color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
}

/** Asked once, after the first answer from an agent: may they ring? */
@Composable
internal fun CallsQuestion(hub: Hub, onChoose: () -> Unit) {
    val seen by hub.urgent.asked.collectAsStateWithLifecycle()
    val allowed by hub.urgent.allowed.collectAsStateWithLifecycle()
    val items by hub.items.collectAsStateWithLifecycle()
    if (seen || allowed.isNotEmpty() || items.none { !it.fromUser && !it.isPart && it.problem == null && it.agent != Hub.DEMO }) return
    Notice("May your agents ring you?", "When something is urgent", Brand, "Choose", onChoose) { hub.urgent.questionSeen() }
}
