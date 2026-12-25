package dev.opencoms.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentModel

/** Each OpenClaw agent with the model and thinking it has in OpenClaw now. Nothing until the computer says. */
@Composable
internal fun OpenClawAgents(hub: Hub) {
    val agents by hub.agents.collectAsStateWithLifecycle()
    val state by hub.models.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        hub.models.refresh()
        onPauseOrDispose {}
    }
    val rows = agents.filter { it.vendor == Vendors.openclaw.id }.sortedByDescending { it.primary == true }
        .mapNotNull { a -> state?.agents?.firstOrNull { it.agent == a.id }?.used()?.let { a.name to it } }
    if (rows.isEmpty()) return
    Spacer(Modifier.height(24.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).padding(vertical = 6.dp)) {
        for ((name, model) in rows) AgentRow(name, model)
    }
}

@Composable
private fun AgentRow(name: String, model: AgentModel) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1.6f), horizontalAlignment = Alignment.End) {
            Text(model.name, color = Ink, fontSize = 15.sp, lineHeight = 20.sp, textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis)
            model.thinks?.let { Text("Thinking: ${effortName(it).lowercase()}", color = Muted, fontSize = 13.sp, lineHeight = 18.sp) }
        }
    }
}
