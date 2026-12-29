package dev.opencoms.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentModel
import dev.opencoms.protocol.AgentModels
import dev.opencoms.protocol.AgentModes

/** The model and thinking of the agent whose chat is open. [usual] is the choice that goes back to the agent's own setting. */
internal class ChatModels(val info: AgentModels, val usual: (Tune) -> String?, val choose: (model: String?, effort: String?) -> Unit)

/** Null when nobody says what it answers with. [look]: get a key's list of models too. */
@Composable
internal fun chatModels(hub: Hub, contact: Hub.Contact, look: Boolean): ChatModels? {
    val state by hub.models.state.collectAsStateWithLifecycle()
    val choosing by hub.models.choosing.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    var found by remember(contact.id) { mutableStateOf<List<AgentModel>>(emptyList()) }
    val v = Vendors.byId(contact.kind)
    if (contact.id.startsWith(Hub.PC)) {
        val agent = contact.id.removePrefix(Hub.PC)
        val info = state?.agents?.firstOrNull { it.agent == agent } ?: return null
        val usual = USUAL.takeIf { v?.style != ApiStyle.COMPUTER }
        return ChatModels(choosing[agent]?.let { info.copy(model = it.model, effort = it.effort) } ?: info, { usual }) { model, effort -> hub.models.choose(agent, model, effort) }
    }
    val key = conns.firstOrNull { it.vendor == contact.id }
    LaunchedEffect(key?.apiKey, look) { if (look && key != null && v != null && found.isEmpty()) DirectBackend.models(v, key.apiKey).onSuccess { found = it } }
    if (key == null) return null
    return ChatModels(AgentModels(contact.id, key.model, key.effort, found.ifEmpty { listOf(DirectBackend.model(key.model)) }), { t -> "Standard".takeIf { t == Tune.THINKING } }) { model, effort -> hub.tune(contact.id, model ?: key.model, effort) }
}

/** The model that answers, by name. Null while only the computer knows. */
internal fun AgentModels.modelName(): String? = if (model != null) used()?.name ?: model else own()?.name ?: models.singleOrNull()?.name

/** "Low". Null when it has none, or only the computer knows. */
internal fun AgentModels.thinkingName(): String? = (effort ?: used()?.thinks)?.let(::effortName)

/** Under the agents: what the open one answers with. A tap opens its menu. */
@Composable
internal fun ModelLine(info: AgentModels, onClick: () -> Unit) {
    val thinking = info.thinkingName()?.let { if (it == "Off") "No thinking" else "$it thinking" }
    val words = listOfNotNull(info.modelName(), thinking).joinToString(" · ").ifEmpty { return }
    Row(
        Modifier.clip(CircleShape).clickable(onClickLabel = "Change it", onClick = onClick).heightIn(min = 40.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(words, color = Muted, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Icon(Glyph.NEXT, Muted, 12.dp, Modifier.padding(start = 6.dp).rotate(90f))
    }
}

private enum class Part { MODEL, THINKING, PERMISSION }

/** A second tap on an agent: the others behind it, and what can be changed about it. Only what it really offers. */
@Composable
internal fun AgentMenu(hub: Hub, group: List<Hub.Contact>, contact: Hub.Contact, tune: ChatModels?, unread: Set<String>, open: Boolean, onClose: () -> Unit, onPick: (String) -> Unit, onMore: (() -> Unit)?) {
    val models by hub.models.state.collectAsStateWithLifecycle()
    val approvals by hub.approvals.state.collectAsStateWithLifecycle()
    val choosing by hub.approvals.choosing.collectAsStateWithLifecycle()
    var part by remember(open, contact.id) { mutableStateOf<Part?>(null) }
    /** Full auto was tapped, and what that means is shown first. */
    var sure by remember(open, part) { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (open) {
            hub.models.refresh()
            hub.approvals.refresh()
        }
    }
    val agent = contact.id.removePrefix(Hub.PC)
    val modes = approvals?.modes?.firstOrNull { Hub.PC + it.agent == contact.id }
    val mode = modes?.let { choosing[agent] ?: it.mode }
    DropdownMenu(open, onClose, shape = RoundedCornerShape(20.dp), containerColor = Raised, border = BorderStroke(1.dp, Color.White.copy(alpha = 0.1f))) {
        Column(Modifier.width(MENU_WIDTH)) {
            val shown = part
            if (shown != null) {
                Row(
                    Modifier.fillMaxWidth().clickable { part = null }.heightIn(min = 48.dp).padding(horizontal = 12.dp).semantics { contentDescription = "Back to the menu" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Glyph.BACK, Muted, 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(if (shown == Part.MODEL) "Model" else if (shown == Part.THINKING) "Thinking" else "Permission", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            when (shown) {
                null -> {
                    if (group.size > 1) {
                        for (c in group) AgentChoice(c, models?.agents?.firstOrNull { Hub.PC + it.agent == c.id }?.modelName(), c.id == contact.id, c.id in unread) { onPick(c.id) }
                        RowDivider(16.dp)
                    }
                    if (tune != null) {
                        val info = tune.info
                        ValueRow("Model", info.modelName() ?: tune.usual(Tune.MODEL).orEmpty(), info.models.size > 1) { part = Part.MODEL }
                        val offers = info.used()?.efforts.orEmpty().isNotEmpty()
                        val thinking = info.thinkingName() ?: tune.usual(Tune.THINKING)?.takeIf { offers }
                        if (thinking != null) ValueRow("Thinking", thinking, offers) { part = Part.THINKING }
                    }
                    if (modes != null) ValueRow("Permission", modeLabels(modes).firstOrNull { it.first == mode }?.second.orEmpty(), modes.offers.size > 1) { part = Part.PERMISSION }
                    if (onMore != null) ValueRow("More", "", true, onMore)
                }
                Part.MODEL -> if (tune != null) ModelChoices(tune.info, tune.usual(Tune.MODEL)) { model, effort -> tune.choose(model, effort); part = null }
                Part.THINKING -> if (tune != null) ThinkingChoices(tune.info, tune.usual(Tune.THINKING)) { model, effort -> tune.choose(model, effort); part = null }
                Part.PERMISSION -> if (modes != null) {
                    if (sure) {
                        Text(modeLine(modes, contact.name, AgentModes.FULL), color = Warn, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            PlainButton("Cancel", Ink, Hairline, Modifier.weight(1f)) { sure = false }
                            PlainButton("Turn on", Bg, Warn, Modifier.weight(1f)) {
                                hub.approvals.choose(agent, AgentModes.FULL)
                                part = null
                            }
                        }
                    } else {
                        for ((id, label) in modeLabels(modes)) {
                            Choice(label, if (id == AgentModes.FULL) "Nothing is checked" else modeLine(modes, contact.name, id), id == mode) {
                                if (id == AgentModes.FULL && id != mode) sure = true
                                else {
                                    if (id != mode) hub.approvals.choose(agent, id)
                                    part = null
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal val MENU_WIDTH = 300.dp

@Composable
private fun AgentChoice(c: Hub.Contact, model: String?, on: Boolean, unread: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(c.name, color = Ink, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (model != null) Text(model, color = Muted, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (on) Icon(Glyph.CHECK, Brand, 18.dp)
        else if (unread) Box(Modifier.size(10.dp).clip(CircleShape).background(Brand))
    }
}

@Composable
private fun ValueRow(label: String, value: String, open: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = open, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.width(16.dp))
        Text(value, color = Muted, fontSize = 15.sp, lineHeight = 20.sp, textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (open) Icon(Glyph.NEXT, Muted, 16.dp, Modifier.padding(start = 8.dp))
    }
}
