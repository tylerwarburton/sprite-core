package dev.opencoms.phone

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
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
        Group("With your account", online, onSetup) { WayTags(it) }
        val s = setup?.takeIf { relay != RelayState.UNPAIRED }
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
