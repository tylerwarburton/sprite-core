package dev.opencoms.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opencoms.protocol.AgentModels

/** The two things to choose. */
internal enum class Tune { MODEL, THINKING }

/** On an AI's page: its model and how long it thinks. [usual] says what counts while nothing is chosen. */
@Composable
internal fun ModelCard(name: String, info: AgentModels, usual: String, onPick: (Tune) -> Unit) {
    val used = info.used()
    Spacer(Modifier.height(24.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).padding(vertical = 8.dp)) {
        Text("How $name answers", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        TuneRow("Model", info.model?.let { used?.name ?: it } ?: info.own()?.name ?: usual, info.models.size > 1) { onPick(Tune.MODEL) }
        if (used == null || used.efforts.isNotEmpty()) {
            TuneRow("Thinking", info.effort?.let(::effortName) ?: usual, used != null) { onPick(Tune.THINKING) }
        }
    }
}

@Composable
private fun TuneRow(label: String, value: String, open: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = open, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Muted, fontSize = 15.sp)
        Spacer(Modifier.width(16.dp))
        Text(value, color = Ink, fontSize = 15.sp, lineHeight = 20.sp, textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (open) {
            Spacer(Modifier.width(8.dp))
            Icon(Glyph.NEXT, Muted, 16.dp)
        }
    }
}

/** For an AI whose model can't be chosen from here. */
@Composable
internal fun ModelNote(text: String) {
    Text(text, color = Muted, fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
}

/** One list, one tap: the choice counts from the next message. [usual] null: there is nothing to go back to. */
@Composable
internal fun TunePage(name: String, info: AgentModels, tune: Tune, usual: String?, onBack: () -> Unit, onChoose: (model: String?, effort: String?) -> Unit) {
    BackHandler(onBack = onBack)
    Page(onBack, title = if (tune == Tune.MODEL) "Model" else "Thinking") {
        Lead(if (tune == Tune.THINKING) "$name answers faster with less" else "What $name answers with")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).selectableGroup()) {
            if (tune == Tune.MODEL) ModelChoices(info, usual, onChoose) else ThinkingChoices(info, usual, onChoose)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
internal fun ModelChoices(info: AgentModels, usual: String?, onChoose: (model: String?, effort: String?) -> Unit) {
    val own = info.own()
    if (usual != null) Choice(usual, own?.name, info.model == null) { onChoose(null, info.effortFor(own)) }
    for (m in info.models) Choice(m.name, m.about, m.id == info.model, m.recommended == true) { onChoose(m.id, info.effortFor(m)) }
}

@Composable
internal fun ThinkingChoices(info: AgentModels, usual: String?, onChoose: (model: String?, effort: String?) -> Unit) {
    if (usual != null) Choice(usual, null, info.effort == null) { onChoose(info.model, null) }
    for (e in info.used()?.efforts.orEmpty()) Choice(effortName(e), null, e == info.effort, e == "low") { onChoose(info.model, e) }
}

@Composable
internal fun Choice(title: String, about: String?, on: Boolean, recommended: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton, onClick = onClick).heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
            if (about != null) Text(about, color = Muted, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (recommended) Pill("Recommended", Brand)
        Tick(on)
    }
}
