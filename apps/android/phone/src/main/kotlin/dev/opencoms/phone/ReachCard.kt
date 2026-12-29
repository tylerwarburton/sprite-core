package dev.opencoms.phone

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** On an agent's own page: may it write first, from where, and may it ring? */
@Composable
internal fun ReachCard(hub: Hub, v: Vendor, onReach: (String) -> Unit) {
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    // They come in through the relay, so it has to be one they can reach.
    if (relay == RelayState.UNPAIRED || hub.relay.relayUrl?.startsWith("http://") == true) return
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val heard by hub.connectors.heard.collectAsStateWithLifecycle()
    val signIns by hub.signIns.list.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val allowed by hub.urgent.allowed.collectAsStateWithLifecycle()
    val reach = setup?.takeIf { it.control == "ok" }?.reach
    val tool = reach?.tools?.firstOrNull { it.vendor == v.id }
    // The computer runs the command by itself, so there is nothing left to do by hand.
    val elsewhere = Reach.all.filter { it.brand == v.id && (tool == null || it.command == null) }
    if (tool == null && elsewhere.isEmpty()) return
    val computer = setup?.computer ?: "your computer"
    val context = LocalContext.current
    // The note speaks of the last try, which may have been for another agent.
    var switched by remember { mutableStateOf(false) }
    SectionLabel("Let it message you first")
    CardGroup {
        if (tool != null) {
            val failed = reach.note?.takeIf { switched && !tool.on }
            SwitchRow("From $computer", failed ?: if (tool.on) "Works in new chats there" else "When it's done or needs you", tool.on, warn = failed != null) {
                switched = true
                hub.computer.reachFromChats(it, v.id)
            }
        }
        elsewhere.forEachIndexed { i, r ->
            if (tool != null || i > 0) RowDivider(16.dp)
            val on = heard[r.brand] != null || signIns?.connections.orEmpty().any { it.host in r.hosts }
            ListRow(if (r.command != null) r.name else "From ${r.name}", if (on) "Connected" else r.notWith(setup?.vendors?.firstOrNull { it.id == v.id }?.plan) ?: r.plan, onClick = { onReach(r.id) }) { RowStatus(on) }
        }
        val mine = remember(agents, conns, setup, relay) { hub.contacts().filter { it.kind == v.id }.map { it.id } }
        if (mine.isNotEmpty()) {
            RowDivider(16.dp)
            SwitchRow("Let it ring you", "Only when it's urgent, at most 3 times a day", mine.all { it in allowed }) { on ->
                mine.forEach { hub.urgent.allow(it, on) }
                if (on) allowCalls(context, hub)
            }
        }
    }
}

/** A call needs these from Android. The page Calls and messages asks for them too. */
private fun allowCalls(context: Context, hub: Hub) {
    val page = when {
        !hub.notifier.allowed -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        !hub.urgent.fullScreen -> hub.urgent.fullScreenSettings()
        else -> return
    }
    runCatching { context.startActivity(page) }
}

/** A switch as one row of a card. */
@Composable
internal fun SwitchRow(title: String, line: String, on: Boolean, warn: Boolean = false, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
            Text(line, color = if (warn) Warn else Muted, fontSize = 14.sp, lineHeight = 20.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            on, null,
            colors = SwitchDefaults.colors(checkedThumbColor = Bg, checkedTrackColor = Brand, uncheckedThumbColor = Muted, uncheckedTrackColor = Card, uncheckedBorderColor = Muted),
        )
    }
}
