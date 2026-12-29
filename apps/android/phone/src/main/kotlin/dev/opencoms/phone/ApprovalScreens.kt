package dev.opencoms.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentModeInfo
import dev.opencoms.protocol.AgentModes
import dev.opencoms.protocol.AgentTools
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.ApprovalActions
import kotlinx.coroutines.delay

@Composable
private fun now(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

/** In the agent's chat: who asks, for whom, and what. A long one is cut short, with all of it a tap away. */
@Composable
internal fun ApprovalCard(a: Approval, sending: String?, onRead: () -> Unit, onLess: (() -> Unit)? = null, onAnswer: (Boolean) -> Unit) {
    if (!a.isOpen) {
        Text("${a.title}: ${outcome(a)}", color = Muted, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
        return
    }
    val whole = fitsOnCard(a)
    val shape = RoundedCornerShape(20.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(Card).border(1.dp, Warn.copy(alpha = 0.5f), shape).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${a.agentName} needs your OK", color = Warn, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text(timeLeft(a, now()), color = Muted, fontSize = 14.sp)
        }
        Spacer(Modifier.height(8.dp))
        Text(a.title, color = Ink, fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold)
        recipients(a)?.let { To(it, maxLines = if (whole) Int.MAX_VALUE else 2) }
        if (a.text?.contains(a.summary) == false) Text(a.summary, color = Muted, fontSize = 14.sp, lineHeight = 19.sp, maxLines = if (whole) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(8.dp))
        Text(a.text ?: a.summary, color = Ink, fontSize = 15.sp, lineHeight = 21.sp, maxLines = if (whole) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
        if (whole) Spacer(Modifier.height(14.dp))
        else Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onRead), contentAlignment = Alignment.CenterStart) {
            Text("Read all", color = Brand, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        Answers(a, sending, onAnswer)
        if (onLess != null) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QuietButton("Ask me less", onClick = onLess) }
    }
}

/** Shown above another chat, so a request isn't missed. */
@Composable
internal fun ApprovalBanner(open: List<Approval>, onRead: (Approval) -> Unit) {
    val a = open.firstOrNull() ?: return
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp)).background(Card)
            .clickable(onClickLabel = "Read the request") { onRead(a) }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("${a.agentName} needs your OK", color = Warn, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(if (open.size > 1) "${a.title}, and ${open.size - 1} more" else a.title, color = Ink, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        Text("Read", color = Brand, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Everything that will be sent, with the answers always in reach. */
@Composable
internal fun ApprovalPage(a: Approval, sending: String?, onBack: () -> Unit, onAnswer: (Boolean) -> Unit) {
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize()) {
        TopBar("${a.agentName} needs your OK", left = { BackButton(onBack) })
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
            Text(a.title, color = Ink, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
            recipients(a)?.let { To(it) }
            Spacer(Modifier.height(16.dp))
            if (a.text?.contains(a.summary) == false) {
                Text(a.summary, color = Muted, fontSize = 15.sp, lineHeight = 21.sp)
                Spacer(Modifier.height(12.dp))
            }
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).padding(16.dp)) {
                Text(a.text ?: a.summary, color = Ink, fontSize = 16.sp, lineHeight = 23.sp)
            }
        }
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                when {
                    !a.isOpen -> outcome(a)
                    !a.canAllow -> "Can't show all of it"
                    else -> timeLeft(a, now())
                },
                color = Muted, fontSize = 14.sp,
            )
            Spacer(Modifier.height(10.dp))
            if (a.isOpen) Answers(a, sending, onAnswer) else BigButton("Done", onClick = onBack)
        }
    }
}

@Composable
private fun To(names: String, maxLines: Int = Int.MAX_VALUE) {
    Text("To: $names", color = Ink, fontSize = 15.sp, lineHeight = 21.sp, maxLines = maxLines, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun Answers(a: Approval, sending: String?, onAnswer: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PlainButton(if (sending == ApprovalActions.DENY) "Denying…" else "Deny", Ink, Hairline, Modifier.weight(1f), sending == null) { onAnswer(false) }
        if (a.canAllow) {
            PlainButton(if (sending == ApprovalActions.ALLOW) "Allowing…" else "Allow", Bg, Good, Modifier.weight(1f), sending == null) { onAnswer(true) }
        }
    }
}

@Composable
internal fun PlainButton(text: String, ink: Color, fill: Color, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.heightIn(min = 50.dp).clip(CircleShape).background(if (enabled) fill else fill.copy(alpha = 0.3f))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (enabled) ink else Muted, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
}

/** The same place and title on every agent's page, whatever that agent can do. */
@Composable
private fun BeforeCard(name: String, content: @Composable ColumnScope.() -> Unit) {
    Spacer(Modifier.height(24.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).padding(16.dp)) {
        Text("Before $name acts", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        content()
    }
}

/** For an agent without a choice: why there is none. */
@Composable
internal fun NoModeCard(name: String, line: String, warn: Boolean = false) = BeforeCard(name) {
    Text(line, color = if (warn) Warn else Muted, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 4.dp))
}

/** An agent that only answers never does anything that needs an OK. */
internal const val ONLY_CHATS = "It only chats, so there's nothing to approve"

/** Why this agent on the computer has no modes: it can't stop to ask, it only chats, or OpenComs there is too old. */
internal fun noModeLine(agent: String, cantAsk: Boolean) = when {
    cantAsk -> "It can't ask you first"
    agent in listOf("chatgpt", "microsoft365") -> ONLY_CHATS
    agent == "copilot-studio" -> "Its maker decides what it may do"
    else -> "Update OpenComs on your computer to choose"
}

/** On an agent's page: how much it may do on the computer by itself. */
@Composable
internal fun ModeCard(hub: Hub, agent: String, name: String) {
    val state by hub.approvals.state.collectAsStateWithLifecycle()
    val choosing by hub.approvals.choosing.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { hub.approvals.refresh() }
    val info = state?.modes?.firstOrNull { it.agent == agent } ?: return
    val mode = choosing[agent] ?: info.mode
    var confirm by rememberSaveable(agent) { mutableStateOf(false) }
    BeforeCard(name) {
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().clip(CircleShape).background(Hairline).padding(4.dp).selectableGroup()) {
            for ((id, label) in modeLabels(info)) {
                val on = id == mode
                Box(
                    Modifier.weight(1f).heightIn(min = 44.dp).clip(CircleShape).background(if (on) Brand else Color.Transparent)
                        .selectable(on, role = Role.RadioButton) {
                            confirm = id == AgentModes.FULL && !on
                            if (!on && !confirm) hub.approvals.choose(agent, id)
                        }.padding(horizontal = 4.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(label, color = if (on) Bg else Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (!confirm) {
            Text(
                if (mode == AgentModes.FULL) "Nothing is checked" else modeLine(info, name, mode),
                color = if (mode == AgentModes.FULL) Warn else Muted, fontSize = 14.sp, lineHeight = 19.sp,
            )
            if (info.cantAsk) Text(CANT_ASK, color = Muted, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 8.dp))
        } else {
            Text(modeLine(info, name, AgentModes.FULL), color = Warn, fontSize = 14.sp, lineHeight = 19.sp)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PlainButton("Cancel", Ink, Hairline, Modifier.weight(1f)) { confirm = false }
                PlainButton("Turn on", Bg, Warn, Modifier.weight(1f)) {
                    confirm = false
                    hub.approvals.choose(agent, AgentModes.FULL)
                }
            }
        }
    }
}

/** For an agent that can't ask first: may it run commands and change files at all? */
@Composable
internal fun ActsCard(hub: Hub, info: AgentTools, name: String) {
    val acting by hub.approvals.acting.collectAsStateWithLifecycle()
    val on = acting[info.agent] ?: (info.acts == true)
    var confirm by rememberSaveable(info.agent) { mutableStateOf(false) }
    BeforeCard(name) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(ACTS, color = Ink, fontSize = 15.sp)
                Text(if (on) "It does this without asking you" else "Off: no commands, no file changes", color = if (on) Warn else Muted, fontSize = 14.sp, lineHeight = 20.sp)
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                on, {
                    confirm = it
                    if (!it) hub.approvals.letAct(info.agent, false)
                },
                modifier = Modifier.semantics { contentDescription = ACTS },
                colors = SwitchDefaults.colors(checkedThumbColor = Bg, checkedTrackColor = Brand, uncheckedThumbColor = Muted, uncheckedTrackColor = Card, uncheckedBorderColor = Muted),
            )
        }
        if (confirm && !on) {
            Spacer(Modifier.height(12.dp))
            Text("$name can't ask you first. A bad email or web page could make it delete or send your files.", color = Warn, fontSize = 14.sp, lineHeight = 19.sp)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PlainButton("Cancel", Ink, Hairline, Modifier.weight(1f)) { confirm = false }
                PlainButton("Turn on", Bg, Warn, Modifier.weight(1f)) {
                    confirm = false
                    hub.approvals.letAct(info.agent, true)
                }
            }
        }
    }
}

private const val ACTS = "Change things on my computer"

/** Who decides. Codex's own check has the last word; Claude's leaves what it stops to the person. */
internal fun modeLine(info: AgentModeInfo, name: String, mode: String) = when (mode) {
    AgentModes.AUTO -> if (info.cantAsk) "It changes files in its own folder. Anything more is refused" else if (info.agent == "codex") "Its safety check decides risky steps" else "You decide only what its safety check stops"
    AgentModes.FULL -> "Nothing is checked. A bad email or web page could make $name delete or send your files."
    else -> if (info.cantAsk) "It looks around and answers. Changes are refused" else if (info.agent == "hermes") "You decide on what Hermes finds risky. The rest it just does" else "You decide each time"
}

/** Why there is no question in any mode. */
private const val CANT_ASK = "A rule on your computer keeps it from asking you"

/** Those it offers, by name. Where it can't ask, "Ask" would promise a question that never comes. */
internal fun modeLabels(info: AgentModeInfo) =
    MODES.filter { it.first in info.offers }.map { (id, label) -> id to if (id == AgentModes.ASK && info.cantAsk) "Look only" else label }

/** The last step of linking an agent. Nothing changes until the person continues. */
@Composable
internal fun ModeStep(hub: Hub, v: Vendor, info: AgentModeInfo, name: String, onBack: () -> Unit, onDone: () -> Unit) {
    BackHandler(onBack = onBack)
    val offers = listOf(AgentModes.AUTO, AgentModes.ASK, AgentModes.FULL).mapNotNull { id -> modeLabels(info).firstOrNull { it.first == id } }
    var pick by rememberSaveable(info.agent) { mutableStateOf(if (info.mode == AgentModes.ASK) offers.first().first else info.mode) }
    Page(onBack, bottom = {
        BigButton("Use ${offers.first { it.first == pick }.second}") {
            if (pick != info.mode) hub.approvals.choose(info.agent, pick)
            onDone()
        }
    }) {
        VendorHeader(v, 64.dp)
        Heading("What may $name do by itself?", if (info.cantAsk) CANT_ASK else "You can change this any time")
        Spacer(Modifier.height(24.dp))
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((id, label) in offers) {
                val on = id == pick
                val shape = RoundedCornerShape(20.dp)
                Row(
                    Modifier.fillMaxWidth().clip(shape).background(Card).border(1.dp, if (on) Brand else Color.Transparent, shape)
                        .selectable(on, role = Role.RadioButton) { pick = id }.padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (id == AgentModes.AUTO) Pill("Recommended", Brand)
                        Text(label, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        Text(modeLine(info, name, id), color = if (id == AgentModes.FULL) Warn else Muted, fontSize = 14.sp, lineHeight = 19.sp)
                    }
                    Spacer(Modifier.width(12.dp))
                    Tick(on)
                }
            }
        }
    }
}

private val MODES = listOf(AgentModes.ASK to "Ask", AgentModes.AUTO to "Auto", AgentModes.FULL to "Full auto")

/**
 * On OpenClaw's page. When it asks is set in OpenClaw; this only brings its
 * requests here. Nothing to show when the computer has no OpenClaw, or is too old for this.
 */
@Composable
internal fun ApprovalSwitch(hub: Hub) {
    val state by hub.approvals.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { hub.approvals.refresh() }
    val s = state ?: return
    if (s.access == "unavailable") return
    val on = s.access != "off"
    BeforeCard("OpenClaw") {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Ask me on this phone", color = Ink, fontSize = 15.sp)
                // What it covers stays in view: it's more than one agent's messages.
                Text(
                    when (s.access) {
                        "waiting" -> "Run this where OpenClaw runs"
                        "connecting" -> "Connecting…"
                        else -> "Every request from every OpenClaw agent"
                    },
                    color = Muted, fontSize = 14.sp, lineHeight = 20.sp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                on, { hub.approvals.turn(it) }, modifier = Modifier.semantics { contentDescription = "Ask me on this phone" },
                colors = SwitchDefaults.colors(checkedThumbColor = Bg, checkedTrackColor = Brand, uncheckedThumbColor = Muted, uncheckedTrackColor = Card, uncheckedBorderColor = Muted),
            )
        }
        if (s.access == "waiting") {
            Spacer(Modifier.height(12.dp))
            CommandBox("openclaw devices approve ${s.request.orEmpty()}".trim())
        }
        Spacer(Modifier.height(12.dp))
        Text("OpenClaw's own settings decide when it asks", color = Muted, fontSize = 14.sp, lineHeight = 19.sp)
    }
}
