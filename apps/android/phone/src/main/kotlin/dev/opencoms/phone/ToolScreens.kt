package dev.opencoms.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentTool
import dev.opencoms.protocol.AgentTools
import kotlinx.coroutines.delay

/** "kb__kb_search" is kb_search of the server kb. A server's own name never has two underscores in a row. */
internal fun toolGroups(tools: List<AgentTool>): List<Pair<String, List<AgentTool>>> =
    tools.groupBy { it.name.substringBefore("__") }.toList().sortedBy { it.first.lowercase() }

internal fun toolLabel(t: AgentTool) = t.name.substringAfter("__")

/** Why nothing works although something is on, or how many are on. */
internal fun toolsLine(t: AgentTools, name: String): String = when (t.blocked) {
    "version" -> "Off until OpenComs supports this version of $name"
    "many" -> "Too many are on. Turn some off."
    else -> t.tools.count { it.on }.let { if (it == 0) "All blocked" else "$it on" }
}

/** On the page of an agent that can't ask first: the way to the switches for its connected tools. */
@Composable
internal fun ToolsCard(info: AgentTools, name: String, onOpen: () -> Unit) {
    Spacer(Modifier.height(24.dp))
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).clickable(onClick = onOpen).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Connected tools", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(toolsLine(info, name), color = if (info.blocked != null) Warn else Muted, fontSize = 14.sp, lineHeight = 19.sp)
        }
        Spacer(Modifier.width(12.dp))
        Icon(Glyph.NEXT, Muted, 18.dp)
    }
}

@Composable
internal fun ToolsScreen(hub: Hub, info: AgentTools, name: String, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val switching by hub.approvals.switching.collectAsStateWithLifecycle()
    // Looking them up starts the servers on the computer, so only once somebody is here to see them.
    LaunchedEffect(info.agent, info.state == "idle") { if (info.state == "idle") hub.approvals.lookUpTools(info.agent) }
    // The answer can get lost on the way, so ask how it stands.
    LaunchedEffect(info.state) {
        while (info.state == "looking") {
            delay(15_000)
            hub.approvals.refresh()
        }
    }
    var open by rememberSaveable(info.agent) { mutableStateOf<String?>(null) }
    Page(onBack, title = "Connected tools") {
        Spacer(Modifier.height(8.dp))
        Heading("What may $name use?", "$name uses them without asking you")
        Spacer(Modifier.height(24.dp))
        if (info.blocked != null) {
            Text(toolsLine(info, name), color = Warn, fontSize = 15.sp, lineHeight = 21.sp)
            Spacer(Modifier.height(16.dp))
        }
        val groups = toolGroups(info.tools)
        if (groups.isNotEmpty()) CardGroup {
            groups.forEachIndexed { i, (server, tools) ->
                if (i > 0) Line()
                val on = tools.count { switching[info.agent to it.name] ?: it.on }
                Row(
                    Modifier.fillMaxWidth().clickable { open = if (open == server) null else server }.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(server, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(12.dp))
                    Text("$on of ${tools.size} on", color = if (on > 0) Brand else Muted, fontSize = 14.sp)
                }
                if (open == server) for (t in tools) ToolRow(t, switching[info.agent to t.name] ?: t.on) { hub.approvals.switchTool(info.agent, t.name, it) }
            }
        }
        Spacer(Modifier.height(16.dp))
        when (info.state) {
            "idle", "looking" -> Text("Looking for tools…", color = Muted, fontSize = 14.sp)
            "failed" -> {
                Text("$name couldn't list its tools", color = Warn, fontSize = 14.sp)
                QuietButton("Try again", Brand) { hub.approvals.lookUpTools(info.agent) }
            }
            else -> {
                if (groups.isEmpty()) Text("No connected tools found", color = Muted, fontSize = 14.sp)
                // The computer can't name these, so there is no switch for them.
                Text("Tools from your $name account aren't listed and stay blocked.", color = Muted, fontSize = 14.sp, lineHeight = 19.sp)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Line() = Spacer(Modifier.fillMaxWidth().padding(start = 16.dp).height(1.dp).background(Hairline))

@Composable
private fun ToolRow(t: AgentTool, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 52.dp).padding(start = 32.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(toolLabel(t), color = Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(
            on, null,
            colors = SwitchDefaults.colors(checkedThumbColor = Bg, checkedTrackColor = Brand, uncheckedThumbColor = Muted, uncheckedTrackColor = Card, uncheckedBorderColor = Muted),
        )
    }
}
