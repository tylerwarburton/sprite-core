package dev.opencoms.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentConnection
import dev.opencoms.protocol.AgentConnections
import dev.opencoms.protocol.AgentModeInfo
import dev.opencoms.protocol.AgentModes
import kotlinx.coroutines.delay

/** What keeps the agent from using it, and what the person can do. Null when nothing does. */
internal fun trouble(c: AgentConnection, name: String): String? = when (c.status) {
    "failed" -> "Not answering"
    "signin" -> "Needs you to sign in"
    "name" -> "$name can't use this name. Rename it: letters and numbers only."
    else -> null
}

internal fun connectionLine(c: AgentConnection, name: String): String = trouble(c, name) ?: when (c.status) {
    "ok" -> "Connected" + when (val n = c.tools) { null -> ""; 1 -> ", 1 tool"; else -> ", $n tools" }
    "off" -> "Off"
    else -> "Set up"
}

internal fun connectionsLine(info: AgentConnections): String = when (info.state) {
    "looking" -> "Looking…"
    "failed" -> "Couldn't look them up"
    "unknown" -> "It can't say what it's connected to"
    "ready" -> {
        val bad = info.servers.count { trouble(it, "") != null }
        val good = info.servers.count { it.status == "ok" }
        val set = info.servers.count { it.status !in listOf("ok", "off") && trouble(it, "") == null }
        listOfNotNull("$good connected".takeIf { good > 0 || (set == 0 && bad == 0) }, "$set set up".takeIf { set > 0 }, "$bad not working".takeIf { bad > 0 }).joinToString(", ")
    }
    else -> "See what it can reach"
}

/** When it asks before it uses one. Null means this computer has no choice for it: its own settings decide. */
internal fun usesLine(mode: AgentModeInfo?, name: String): String = when {
    mode == null -> "$name's own settings decide when it asks you"
    mode.mode == AgentModes.FULL -> "$name uses these without asking you"
    mode.cantAsk -> "What would need your OK is refused"
    mode.mode == AgentModes.AUTO -> "$name's safety check decides when it may use these"
    mode.agent == "hermes" -> "You decide on what Hermes finds risky"
    else -> "$name asks you first, except for some lookups"
}

/** In Ask every command waits for the person. Otherwise a command can reach what no list shows. */
internal fun runsCommands(mode: AgentModeInfo?) = mode == null || mode.agent == "hermes" || (mode.mode != AgentModes.ASK && !mode.cantAsk) || mode.mode == AgentModes.FULL

@Composable
internal fun ConnectionsCard(info: AgentConnections, onOpen: () -> Unit) =
    LinkCard("Connected tools", connectionsLine(info), info.state == "ready" && info.servers.any { trouble(it, "") != null }, onOpen)

/** What an agent on the computer can reach, as its own program says. Changes go into that program's own settings. */
@Composable
internal fun ConnectionsScreen(hub: Hub, info: AgentConnections, name: String, mode: AgentModeInfo?, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    // Each time, because what answered an hour ago may not answer now.
    LaunchedEffect(info.agent) { hub.approvals.lookUpTools(info.agent) }
    LookingAgain(hub, info.state)
    val changing by hub.approvals.changing.collectAsStateWithLifecycle()
    val busy = (changing[info.agent] ?: info.change)?.takeIf { it.state == "working" }
    var open by rememberSaveable(info.agent) { mutableStateOf<String?>(null) }
    var adding by rememberSaveable(info.agent) { mutableStateOf(false) }
    if (adding) return AddConnection(hub, info.agent) { adding = false }
    Page(onBack, title = "Connected tools") {
        Lead(usesLine(mode, name))
        if (info.servers.isNotEmpty()) CardGroup {
            info.servers.forEachIndexed { i, c ->
                if (i > 0) Line()
                val mine = busy?.takeIf { it.name == c.name }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val opens = if ("remove" in c.can) Modifier.clickable(onClickLabel = "Remove it") { open = if (open == c.name) null else c.name } else Modifier
                    Box(Modifier.weight(1f).then(opens)) { ConnectionRow(c, name, quiet = mode?.mode == AgentModes.FULL) }
                    if ("switch" in c.can) OnOff((c.status != "off") != (mine?.action == "switch"), Modifier.semantics { contentDescription = c.name }.padding(end = 16.dp)) { hub.approvals.switchConnection(info.agent, c.name, it) }
                }
                if (open == c.name) Remove(c.name, name) { hub.approvals.disconnect(info.agent, c.name) }
            }
        }
        Spacer(Modifier.height(16.dp))
        when (info.state) {
            "idle", "looking" -> SideNote("Looking…")
            "failed" -> {
                SideNote("$name couldn't list them", warn = true)
                QuietButton("Try again", Brand) { hub.approvals.lookUpTools(info.agent) }
            }
            "unknown" -> SideNote("$name can't say what it's connected to.")
            else -> {
                if (info.servers.isEmpty()) SideNote("Nothing is connected yet.")
                if (info.servers.any { it.status == "set" }) SideNote("$name doesn't say whether these answer.")
                if (!info.add) SideNote("Add or remove them in $name on your computer.")
                if (runsCommands(mode)) SideNote("$name can also run commands, so it may reach more than this list.", warn = true)
            }
        }
        ChangeOf(hub, info, name) { adding = true }
        Spacer(Modifier.height(24.dp))
    }
}

/** The answer can get lost on the way, so ask how it stands. */
@Composable
internal fun LookingAgain(hub: Hub, state: String) = LaunchedEffect(state) {
    while (state == "looking") {
        delay(15_000)
        hub.approvals.refresh()
    }
}

@Composable
internal fun ConnectionRow(c: AgentConnection, name: String, quiet: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(c.name, color = if (c.status == "off") Muted else Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Text(connectionLine(c, name), color = if (trouble(c, name) != null) Warn else if (c.status == "ok") Good else Muted, fontSize = 14.sp, lineHeight = 19.sp)
        if (!quiet && c.status != "off" && c.unasked != null) {
            Text(if (c.unasked == "all") "Runs without asking you" else "Some of its tools run without asking you", color = Warn, fontSize = 14.sp, lineHeight = 19.sp)
        }
    }
}

@Composable
internal fun SideNote(text: String, warn: Boolean = false) =
    Text(text, color = if (warn) Warn else Muted, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.padding(bottom = 8.dp))
