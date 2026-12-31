package dev.opencoms.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.SetupReach
import dev.opencoms.ui.AiBadge

/** The pages behind Settings. What only helps to find a fault, or takes some knowing, belongs on [DEVELOPER]. */
internal enum class SettingsPage { AGENTS, VOICE, CALLS, DEVICES, RECORDER, PRIVACY, DEVELOPER, UPDATES, DETAILS, DEBUG, CHATS, ANSWERS, UNLOCK }

/** Short on purpose: each row says how things are, and everything to change is a page further. */
@Composable
internal fun SettingsScreen(hub: Hub, onBack: () -> Unit, onInbox: (() -> Unit)? = null, onOpen: (SettingsPage) -> Unit) {
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val watches by hub.watches.all.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val reach by hub.computer.reach.collectAsStateWithLifecycle()
    val fault by hub.relay.trouble.collectAsStateWithLifecycle()
    KeepAsking(hub, relay)
    val parts = rememberParts(hub)
    val agents = rememberAgentRows(hub)
    val (health, problem) = computerHealth(relay, reach, fault)
    Page(onBack, title = "Settings") {
        Spacer(Modifier.height(12.dp))
        // Only while there is something to do. Otherwise it's under Devices.
        if (parts.notable) {
            CardGroup { UpdatesRow(parts) { onOpen(SettingsPage.UPDATES) } }
            Spacer(Modifier.height(16.dp))
        }
        CardGroup {
            Go("Agents", agentsLine(agents), Glyph.GRID, agents.any { it.trouble != null }) { onOpen(SettingsPage.AGENTS) }
            RowDivider()
            Go("Voice", "How they talk and listen", Glyph.PLAY) { onOpen(SettingsPage.VOICE) }
            RowDivider()
            Go("Calls and messages", "Who may ring you", Glyph.INBOX) { onOpen(SettingsPage.CALLS) }
            if (onInbox != null) {
                RowDivider()
                Go("Inbox", "What your agents left you", Glyph.FILE, onClick = onInbox)
            }
            RowDivider()
            val lost = problem.takeIf { relay != RelayState.UNPAIRED && health == Health.BAD }
            Go("Devices", lost ?: devicesLine(watches.orEmpty(), (setup?.computer ?: Vendors.computer.name).takeIf { relay != RelayState.UNPAIRED }), Glyph.WATCH, lost != null) { onOpen(SettingsPage.DEVICES) }
        }
        Spacer(Modifier.height(16.dp))
        CardGroup {
            if (hub.recorder.offered) {
                Go("Recorder", "Experimental", Glyph.RECORD) { onOpen(SettingsPage.RECORDER) }
                RowDivider()
            }
            Go("Privacy", null, Glyph.FILE) { onOpen(SettingsPage.PRIVACY) }
            RowDivider()
            Go("Developer", null, Glyph.CODE) { onOpen(SettingsPage.DEVELOPER) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Go(title: String, detail: String?, glyph: Glyph, look: Boolean = false, onClick: () -> Unit) =
    ListRow(title, detail, onClick, leading = { Tile(glyph) }) { if (look) Dot(Warn) else RowStatus(false) }

@Composable
private fun Dot(color: Color) = Box(Modifier.size(10.dp).clip(CircleShape).background(color))

@Composable
private fun UpdatesRow(parts: Parts, onClick: () -> Unit) =
    ListRow("Updates", parts.summary, onClick, leading = { Tile(Glyph.AGAIN) }) { if (parts.notable) Dot(Brand) else RowStatus(false) }

/** An agent under Settings. [trouble]: why it can't answer now. [lost]: it's gone, and stays here until it's back or the person lets it go. */
internal data class AgentLine(val vendor: Vendor, val trouble: String?, val lost: Boolean = false)

@Composable
private fun rememberAgentRows(hub: Hub): List<AgentLine> {
    val conns by hub.connections.collectAsStateWithLifecycle()
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val reach by hub.computer.reach.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val fault by hub.relay.trouble.collectAsStateWithLifecycle()
    val news by hub.agentNews.news.collectAsStateWithLifecycle()
    val order by hub.agentOrder.vendors.collectAsStateWithLifecycle()
    val (on, off) = remember(conns, relay, agents, setup, order) { Vendors.all.sortedBy { hub.agentOrder.rank(it.id) }.partition { hub.isConnected(it.id) } }
    val (health, problem) = computerHealth(relay, reach, fault)
    return on.map { v ->
        AgentLine(
            v, problem.takeIf { health == Health.BAD && hub.runsOnComputer(v.id) }
                ?: AgentNews.silent(setup?.vendors?.firstOrNull { it.id == v.id }, setup?.computer)?.let { AgentNews.lost(v, setup) },
        )
    } + off.filter { news[it.id] == AgentChange.LOST && relay != RelayState.UNPAIRED }.map { AgentLine(it, AgentNews.lost(it, setup), lost = true) }
}

/** Without dragging, a screen reader offers the same as "Move up" and "Move down". */
@Composable
private fun MoveHandle(r: Reorder, v: Vendor, all: List<String>, onArrange: (List<String>) -> Unit) {
    val i = all.indexOf(v.id)
    fun swap(name: String, with: Int) = all.getOrNull(with)?.let { other ->
        CustomAccessibilityAction(name) {
            onArrange(all.map { if (it == v.id) other else if (it == other) v.id else it })
            true
        }
    }
    val steps = listOfNotNull(swap("Move up", i - 1), swap("Move down", i + 1))
    Box(
        Modifier.padding(start = 4.dp).size(48.dp).grip(r, v.id, all, hold = false, onArrange).semantics {
            contentDescription = "Move ${v.name}"
            customActions = steps
        },
        contentAlignment = Alignment.CenterEnd,
    ) { Icon(Glyph.DRAG, Muted, 22.dp) }
}

/** What is wrong if anything is, otherwise who is there. */
internal fun agentsLine(rows: List<AgentLine>): String {
    val bad = rows.filter { it.trouble != null }
    val names = rows.map { it.vendor.name }
    return when {
        rows.isEmpty() -> "Add your first"
        bad.size == 1 -> "${bad[0].vendor.name}: ${bad[0].trouble}"
        bad.isNotEmpty() -> bad.map { it.trouble!! }.distinct().singleOrNull() ?: "${bad.size} need a look"
        names.size <= 3 -> names.joinToString(", ")
        else -> "${names[0]}, ${names[1]} and ${names.size - 2} more"
    }
}

/** The connected ones by name. [computer]: null while none is paired. */
internal fun devicesLine(watches: List<Watch>, computer: String?): String =
    (watches.filter { it.link.connected }.map { watchName(it) } + listOfNotNull(computer)).joinToString(", ").ifEmpty { "Connect your watch and computer" }

@Composable
internal fun AgentsScreen(hub: Hub, onBack: () -> Unit, onAgent: (String) -> Unit, onOpen: (SettingsPage) -> Unit, onAdd: () -> Unit) {
    KeepAsking(hub, hub.relay.state.collectAsStateWithLifecycle().value)
    val rows = rememberAgentRows(hub)
    val reorder = rememberReorder(Orientation.Vertical)
    Page(onBack, title = "Agents") {
        Spacer(Modifier.height(12.dp))
        CardGroup {
            Column {
                reorder.of(rows) { it.vendor.id }.forEach { r ->
                    key(r.vendor.id) {
                        val held = reorder.held == r.vendor.id
                        Column(Modifier.moves(reorder, r.vendor.id).background(if (held) Raised else Color.Transparent)) {
                            ListRow(r.vendor.name, r.trouble, onClick = { onAgent(r.vendor.id) }, leading = { AiBadge(Brands.of(r.vendor.id), "idle", Modifier.size(52.dp)) }) {
                                RowStatus(r.trouble == null)
                                if (rows.size > 1) MoveHandle(reorder, r.vendor, rows.map { it.vendor.id }, hub::arrange)
                            }
                            RowDivider()
                        }
                    }
                }
            }
            ListRow("Add an agent", onClick = onAdd, leading = { Tile(Glyph.PLUS, Brand) }) { RowStatus(false) }
        }
        if (rows.size > 1) Text("Drag to change the order. Your watch follows.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(start = 4.dp, top = 10.dp))
        if (rows.isNotEmpty()) {
            val words by hub.wishes.words.collectAsStateWithLifecycle()
            Spacer(Modifier.height(16.dp))
            CardGroup { Go("How they answer", if (words == OwnWords()) "In your own words" else "Your words added", Glyph.PENCIL) { onOpen(SettingsPage.ANSWERS) } }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
internal fun DevicesScreen(hub: Hub, onBack: () -> Unit, onWatch: () -> Unit, onComputer: () -> Unit, onUpdates: () -> Unit) {
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val watches by hub.watches.all.collectAsStateWithLifecycle()
    val reach by hub.computer.reach.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val fault by hub.relay.trouble.collectAsStateWithLifecycle()
    KeepAsking(hub, relay)
    val (health, problem) = computerHealth(relay, reach, fault)
    Page(onBack, title = "Devices") {
        Spacer(Modifier.height(12.dp))
        CardGroup {
            val all = watches.orEmpty()
            if (all.size < 2) {
                ListRow(watchName(all.firstOrNull()), watchLabel(watches), onWatch, leading = { Tile(Glyph.WATCH) }) { RowStatus(all.any { it.link.connected }) }
            } else all.forEachIndexed { i, w ->
                if (i > 0) RowDivider()
                ListRow(w.name, watchLabel(w.link), onWatch, leading = { Tile(Glyph.WATCH) }) { RowStatus(w.link.connected) }
            }
            RowDivider()
            val paired = relay != RelayState.UNPAIRED
            ListRow(
                setup?.computer?.takeIf { paired } ?: Vendors.computer.name,
                if (!paired) "Not connected" else if (health == Health.GOOD) "Connected to this phone" else problem,
                onComputer, leading = { Tile(Glyph.COMPUTER) },
            ) { RowStatus(paired && health == Health.GOOD) }
        }
        Spacer(Modifier.height(16.dp))
        AssistRow()
        CardGroup { UpdatesRow(rememberParts(hub), onUpdates) }
        Spacer(Modifier.height(24.dp))
    }
}

/** Not there on a phone that can't do it. */
@Composable
private fun AssistRow() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(Assist.isOn(context)) }
    // They come back from the phone's settings.
    LifecycleResumeEffect(Unit) {
        on = Assist.isOn(context)
        onPauseOrDispose {}
    }
    val held = on ?: return
    CardGroup { ListRow("Assistant button", if (held) "Talks to your agents" else "Choose OpenComs, then hold it to talk", { Assist.choose(context) }, leading = { Tile(Glyph.MIC) }) { RowStatus(held) } }
    Spacer(Modifier.height(16.dp))
}

@Composable
internal fun DeveloperScreen(hub: Hub, onBack: () -> Unit, onOpen: (SettingsPage) -> Unit, onRestart: () -> Unit) {
    val logging by hub.debug.on.collectAsStateWithLifecycle()
    val buttons by hub.watchButtons.all.collectAsStateWithLifecycle()
    val middle = buttons.values.flatMap { it.developer() }
    Page(onBack, title = "Developer") {
        Spacer(Modifier.height(12.dp))
        CardGroup {
            Go("Debug log", if (logging) "On" else "Off", Glyph.PENCIL) { onOpen(SettingsPage.DEBUG) }
            RowDivider()
            Go("Connection details", "Where each agent runs, and usage", Glyph.BARS) { onOpen(SettingsPage.DETAILS) }
            RowDivider()
            Go("Other chats", "Let agents elsewhere message you", Glyph.LINK) { onOpen(SettingsPage.CHATS) }
            if (middle.isNotEmpty()) {
                RowDivider()
                Go("Watch's middle button", if (middle.none { it.locked }) "Unlocked" else "Locked by Samsung", Glyph.WATCH) { onOpen(SettingsPage.UNLOCK) }
            }
        }
        Spacer(Modifier.height(16.dp))
        CardGroup { Go("Run setup again", null, Glyph.AGAIN, onClick = onRestart) }
        Spacer(Modifier.height(24.dp))
    }
}

/** Agents in other windows and apps, which reach the phone through its address. */
@Composable
internal fun OtherChatsScreen(hub: Hub, onBack: () -> Unit, onReach: (String) -> Unit) {
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val heardAt by hub.connectors.heard.collectAsStateWithLifecycle()
    val signIns by hub.signIns.list.collectAsStateWithLifecycle()
    val signedIn = signIns?.connections.orEmpty()
    KeepAsking(hub, relay)
    Page(onBack, title = "Other chats") {
        Lead("They can message you too")
        setup?.takeIf { it.control == "ok" }?.let { s -> s.reach?.let { ChatsOnComputer(it, s.computer, hub.computer::reachFromChats) } }
        // They come in through the relay, so it has to be one they can reach.
        if (relay != RelayState.UNPAIRED && hub.relay.relayUrl?.startsWith("http://") != true) {
            SectionLabel("Also when your computer is off")
            CardGroup {
                Reach.all.forEachIndexed { i, r ->
                    if (i > 0) RowDivider()
                    val heard = r.brand in heardAt || signedIn.any { it.host in r.hosts }
                    ListRow(r.name, if (heard) "Connected" else null, onClick = { onReach(r.id) }, leading = { AiBadge(Brands.of(r.brand), "idle", Modifier.size(44.dp)) }) { RowStatus(heard) }
                }
            }
            if (signedIn.isNotEmpty()) {
                SectionLabel("Allowed by you")
                CardGroup {
                    signedIn.forEachIndexed { i, c ->
                        if (i > 0) RowDivider(16.dp)
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(c.name, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                                Text(c.host, color = Muted, fontSize = 14.sp)
                            }
                            QuietButton("Remove", Bad) { hub.signIns.remove(c.id) }
                        }
                    }
                }
            }
        } else if (relay == RelayState.UNPAIRED) Note("Connect your computer first")
        Spacer(Modifier.height(24.dp))
    }
}

/** One switch for every agent's other windows on the computer. */
@Composable
private fun ChatsOnComputer(r: SetupReach, computer: String?, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card)
            .toggleable(r.on, role = Role.Switch, onValueChange = onChange).padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Chats on ${computer ?: "your computer"}", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            val detail = r.note ?: when {
                !r.on -> "Claude Code, Codex and others there can message you"
                r.agents.isEmpty() -> "Connecting…"
                else -> r.agents.joinToString(" · ")
            }
            Text(detail, color = if (r.note != null) Warn else Muted, fontSize = 14.sp, lineHeight = 19.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            r.on, null,
            colors = SwitchDefaults.colors(checkedThumbColor = Bg, checkedTrackColor = Brand, uncheckedThumbColor = Muted, uncheckedTrackColor = Card, uncheckedBorderColor = Muted),
        )
    }
}

@Composable
internal fun SectionLabel(text: String) {
    Text(text, color = Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp))
}

@Composable
internal fun RowStatus(ok: Boolean) {
    if (ok) Icon(Glyph.CHECK, Good, 18.dp) else Icon(Glyph.NEXT, Muted, 18.dp)
}
