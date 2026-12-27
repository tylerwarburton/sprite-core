package dev.opencoms.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.SetupStateBody

/** The page of an agent that runs on the computer by itself: OpenClaw, Hermes, Ollama, LM Studio. */
@Composable
internal fun LocalAgentScreen(hub: Hub, v: Vendor, onBack: () -> Unit, onDone: () -> Unit) {
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val reach by hub.computer.reach.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val mine = remember(agents, relay, setup) { if (hub.isConnected(v.id)) agents.filter { it.vendor == v.id || it.kind == v.id } else emptyList() }
    val s = setup
    when {
        mine.isNotEmpty() -> {
            KeepAsking(hub, relay)
            if (relay != RelayState.ONLINE || computerHealth(relay, reach).first == Health.BAD) ComputerAway(hub, v, onBack)
            else Linked(hub, v, mine, s, onBack, onDone)
        }
        // It answers, but was made before this agent could be linked.
        relay != RelayState.UNPAIRED && reach == ComputerReach.READY && s != null && s.control == "ok" && s.vendors.none { it.id == v.id } -> {
            KeepAsking(hub, relay)
            UpdateFirst(hub, v, s, onBack)
        }
        else -> ComputerFlow(hub, v, onBack = onBack)
    }
}

@Composable
private fun Linked(hub: Hub, v: Vendor, mine: List<AgentInfo>, setup: SetupStateBody?, onBack: () -> Unit, onDone: () -> Unit) {
    // Older computers can't unlink one agent, only the whole computer.
    val one = setup?.vendors?.any { it.id == v.id } == true
    val models by hub.models.state.collectAsStateWithLifecycle()
    val choosing by hub.models.choosing.collectAsStateWithLifecycle()
    var tuning by remember(v.id) { mutableStateOf<Tune?>(null) }
    val agent = mine.first().id
    LaunchedEffect(agent) {
        hub.models.refresh()
        hub.approvals.refresh()
    }
    val info = models?.agents?.firstOrNull { it.agent == agent }?.let { m -> choosing[agent]?.let { m.copy(model = it.model, effort = it.effort) } ?: m }
    val open = tuning
    if (open != null && info != null) return TunePage(v.name, info, open, null, onBack = { tuning = null }) { model, effort ->
        hub.models.choose(agent, model, effort)
        tuning = null
    }
    Connected(v, Places.line(Places.of(setup, v.id), setup?.computer ?: "your computer"), if (one) "Unlink ${v.name}" else "Unlink my computer", onBack, onDone, extra = {
        if (v.id == Vendors.openclaw.id) {
            ApprovalSwitch(hub)
            OpenClawAgents(hub)
        } else if (info != null) ModelCard(v.name, info, "") { tuning = it }
    }) {
        if (one) {
            hub.computer.unlink(v.id)
            onBack() // staying would link it again
        } else hub.unpair()
    }
}

@Composable
internal fun UpdateFirst(hub: Hub, v: Vendor, setup: SetupStateBody, onBack: () -> Unit) {
    val update = setup.update
    val updating = update?.state == "updating"
    Step(v, Scene.TERMINAL, 1, 3, "Update your computer", if (update == null) "Close the running command, then run this." else "${v.name} needs a newer OpenComs there.", onBack, bottom = {
        if (update != null) BigButton(if (updating) "Updating…" else "Update now", enabled = !updating) { hub.computer.update() }
    }) { if (update == null) BridgeCommand("@latest") else if (updating) Spinner(v) }
}
