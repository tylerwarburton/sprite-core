package dev.opencoms.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.Problem
import dev.opencoms.protocol.SetupStateBody

/** The page of an agent that runs on the computer by itself: OpenClaw, Hermes, Ollama, LM Studio. */
@Composable
internal fun LocalAgentScreen(hub: Hub, v: Vendor, onBack: () -> Unit, onReach: ((String) -> Unit)?, onDone: () -> Unit) {
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val reach by hub.computer.reach.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val mine = remember(agents, relay, setup) { if (hub.isConnected(v.id)) agents.filter { it.vendor == v.id || it.kind == v.id } else emptyList() }
    val s = setup
    when {
        mine.isNotEmpty() -> {
            KeepAsking(hub, relay)
            val problem = AgentNews.silent(s?.vendors?.firstOrNull { it.id == v.id }, s?.computer)
            when {
                relay != RelayState.ONLINE || computerHealth(relay, reach).first == Health.BAD -> ComputerAway(hub, v, onBack)
                problem != null -> NotAnswering(hub, v, problem, s?.looking == true, onBack)
                else -> Linked(hub, v, mine, s, onBack, onReach, onDone)
            }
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
private fun Linked(hub: Hub, v: Vendor, mine: List<AgentInfo>, setup: SetupStateBody?, onBack: () -> Unit, onReach: ((String) -> Unit)?, onDone: () -> Unit) {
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
    val approvals by hub.approvals.state.collectAsStateWithLifecycle()
    val mode = approvals?.modes?.firstOrNull { it.agent == agent }
    val links = approvals?.connections?.firstOrNull { it.agent == agent }
    var linksOpen by rememberSaveable(v.id) { mutableStateOf(false) }
    if (linksOpen && links != null) return ConnectionsScreen(hub, links, v.name, mode) { linksOpen = false }
    val open = tuning
    if (open != null && info != null) return TunePage(v.name, info, open, null, onBack = { tuning = null }) { model, effort ->
        hub.models.choose(agent, model, effort)
        tuning = null
    }
    Connected(v, Places.line(Places.of(setup, v.id), setup?.computer ?: "your computer"), if (one) "Remove ${v.name}" else "Unlink my computer", onBack, onDone, extra = {
        if (v.id == Vendors.openclaw.id) {
            ApprovalSwitch(hub)
            OpenClawAgents(hub)
        } else if (info != null) ModelCard(v.name, info, "") { tuning = it }
        if (mode != null) ModeCard(hub, agent, v.name) else if (v.id == Vendors.ollama.id || v.id == Vendors.lmStudio.id) NoModeCard(v.name, ONLY_CHATS)
        ScreensCard(hub, v.id)
        if (links != null) ConnectionsCard(links) { linksOpen = true }
        if (onReach != null) ReachCard(hub, v, onReach)
    }) {
        if (one) {
            hub.computer.unlink(v.id)
            onBack() // staying would link it again
        } else hub.unpair()
    }
}

/** Linked, but not running or not reachable: what to do about it, then look again. */
@Composable
private fun NotAnswering(hub: Hub, v: Vendor, problem: Problem, looking: Boolean, onBack: () -> Unit) {
    Step(v, Scene.TERMINAL, 2, 3, problem.title.removeSuffix("."), onBack = onBack, bottom = {
        BigButton(if (looking) "Checking…" else "Try again", enabled = !looking) { hub.computer.look() }
        QuietButton("Remove ${v.name}", Bad) {
            hub.computer.unlink(v.id)
            onBack()
        }
    }) {
        CardGroup {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                problem.steps.forEachIndexed { i, step -> Text(if (problem.steps.size > 1) "${i + 1}. $step" else step, color = Ink, fontSize = 16.sp, lineHeight = 22.sp) }
            }
        }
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
