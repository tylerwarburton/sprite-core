package dev.opencoms.phone

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.SetupStateBody
import dev.opencoms.ui.AiBadge

/** Every agent that isn't connected yet, each with what it takes. */
@Composable
internal fun AddAgentScreen(hub: Hub, onBack: () -> Unit, onReach: (String) -> Unit, onSetup: (String) -> Unit) {
    val conns by hub.connections.collectAsStateWithLifecycle()
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    KeepAsking(hub, relay)
    val (local, online) = remember(conns, relay, agents, setup) {
        // A family stays as long as there is something in it to add.
        Vendors.choices.filterNot { v -> v.members.ifEmpty { listOf(v) }.all { it.style == ApiStyle.SOON || hub.isConnected(it.id) } }.partition { it.style == ApiStyle.COMPUTER }
    }
    Page(onBack, title = "Add an agent") {
        if (online.isEmpty() && local.isEmpty()) {
            Spacer(Modifier.height(48.dp))
            Heading("You've added them all")
        }
        val s = setup?.takeIf { relay != RelayState.UNPAIRED }
        if (relay == RelayState.ONLINE && s?.control == "ok") CheckAgain(s) { hub.computer.look() }
        Group("With your account", online, onSetup) { v ->
            WayTags(v)
            val going = s?.linking().orEmpty().firstOrNull { j -> j.vendor == v.id || v.members.any { it.id == j.vendor } }
            if (going != null) Text(if (going.step == "sign_in") "Waiting for you to sign in" else "Linking…", color = Brand, fontSize = 14.sp, lineHeight = 20.sp)
            // Its own tool is installed there, and as far as anyone knows signed in.
            else if (s?.vendors?.any { it.id == v.id && it.state == "unknown" } == true) Text("Found on ${s.computer ?: "your computer"}", color = Good, fontSize = 14.sp, lineHeight = 20.sp)
        }
        Group("Agents you run yourself", local, onSetup) { v ->
            val state = s?.vendors?.firstOrNull { it.id == v.id }?.state
            Places.found(state, Places.of(s, v.id), s?.computer ?: "your computer")?.let {
                Text(it, color = if (state == "off") Good else Muted, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
        // They come in through the relay, so it has to be one they can reach.
        if (relay != RelayState.UNPAIRED && hub.relay.relayUrl?.startsWith("http://") != true) {
            SectionLabel("Let it message you first")
            CardGroup {
                Reach.all.forEachIndexed { i, r ->
                    if (i > 0) RowDivider()
                    ListRow(r.name, r.plan, onClick = { onReach(r.id) }, leading = { AiBadge(Brands.of(r.brand), "idle", Modifier.size(52.dp)) }) { RowStatus(false) }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Looks for agents that came to the computer after it was connected, and says what came of it. */
@Composable
private fun CheckAgain(s: SetupStateBody, onLook: () -> Unit) {
    // What could be used before the tap; null until then.
    var before by remember { mutableStateOf<Set<String>?>(null) }
    val here = s.vendors.filter { it.state == "unknown" || it.state == "linked" || (it.state == "off" && Vendors.byId(it.id)?.style == ApiStyle.COMPUTER) }.mapTo(HashSet()) { it.id }
    val looking = s.looking == true
    val computer = s.computer ?: "your computer"
    val then = before
    val more = then?.let { b -> (here - b).mapNotNull(Vendors::byId) }.orEmpty()
    CardGroup {
        ListRow(
            "Check again",
            when {
                looking -> "Looking on $computer…"
                then == null -> "Finds new ones on $computer"
                more.isEmpty() -> "Nothing new on $computer"
                else -> "Found ${names(more)}"
            },
            onClick = { if (!looking) { before = here; onLook() } }, leading = { Tile(Glyph.AGAIN, Brand) },
        ) { if (looking) CircularProgressIndicator(Modifier.size(20.dp), color = Muted, strokeWidth = 2.dp) }
    }
}

@Composable
private fun Group(label: String, list: List<Vendor>, onSetup: (String) -> Unit, tags: @Composable (Vendor) -> Unit) {
    if (list.isEmpty()) return
    SectionLabel(label)
    CardGroup {
        list.forEachIndexed { i, v ->
            if (i > 0) RowDivider()
            ListRow(v.name, onClick = { onSetup(v.id) }, leading = { AiBadge(Brands.of(v.id), "idle", Modifier.size(52.dp)) }, below = { tags(v) }) { RowStatus(false) }
        }
    }
}
