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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentConnections
import dev.opencoms.protocol.AgentTool
import dev.opencoms.protocol.AgentTools

/** "db__db_search" is db_search of the server db. A server's own name never has two underscores in a row. */
internal fun toolGroups(tools: List<AgentTool>): List<Pair<String, List<AgentTool>>> =
    tools.groupBy { it.name.substringBefore("__") }.toList().sortedBy { it.first.lowercase() }

internal fun toolLabel(t: AgentTool) = t.name.substringAfter("__")

/** How the computer calls all of a server, also what it adds later. */
internal fun wholeServer(name: String) = "${name}__*"

/** Null for one the computer didn't list. */
internal fun AgentTools.isOn(what: String): Boolean? =
    if (what.endsWith("__*")) servers?.firstOrNull { wholeServer(it.name) == what }?.on else tools.firstOrNull { it.name == what }?.on

private val PASSES_ON = Regex("(^|_)(call|execute|invoke|run)_tool$", RegexOption.IGNORE_CASE)
private val CALL = Regex("_call$", RegexOption.IGNORE_CASE)

/**
 * It has a tool that calls other tools by name, so the ones behind it are in no list. Either its name says so
 * ("call_tool"), or it comes with one to find them ("tools_call" next to "tools_search").
 */
internal fun passesOn(tools: List<AgentTool>): Boolean {
    val names = tools.map { toolLabel(it).lowercase() }
    return names.any { n -> PASSES_ON.containsMatchIn(n) || (CALL.containsMatchIn(n) && listOf("search", "find", "list", "describe").any { n.removeSuffix("call") + it in names }) }
}

/** Why nothing works although something is on, or where something is on. */
internal fun toolsLine(t: AgentTools, name: String): String = when (t.blocked) {
    "version" -> "Off until OpenComs supports this version of $name"
    "many" -> "Too many are on. Turn some off."
    else -> {
        val on = (t.servers.orEmpty().filter { it.on }.map { it.name } + t.tools.filter { it.on }.map { it.name.substringBefore("__") }).distinct().sortedBy { it.lowercase() }
        when {
            on.isEmpty() -> "All off"
            on.size <= 3 -> "On: ${on.joinToString()}"
            else -> "On: ${on.take(2).joinToString()} and ${on.size - 2} more"
        }
    }
}

/** On the page of an agent that can't ask first: the way to the switches for its connected tools. */
@Composable
internal fun ToolsCard(info: AgentTools, name: String, onOpen: () -> Unit) = LinkCard("Connected tools", toolsLine(info, name), info.blocked != null, onOpen)

/** A card that leads to a page of its own. */
@Composable
internal fun LinkCard(title: String, line: String, warn: Boolean, onOpen: () -> Unit) {
    Spacer(Modifier.height(24.dp))
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).clickable(onClick = onOpen).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(line, color = if (warn) Warn else Muted, fontSize = 14.sp, lineHeight = 19.sp)
        }
        Spacer(Modifier.width(12.dp))
        Icon(Glyph.NEXT, Muted, 18.dp)
    }
}

@Composable
internal fun ToolsScreen(hub: Hub, info: AgentTools, name: String, links: AgentConnections? = null, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val switching by hub.approvals.switching.collectAsStateWithLifecycle()
    // Looking them up starts the servers on the computer, so only once somebody is here to see them.
    LaunchedEffect(info.agent, info.state == "idle") { if (info.state == "idle") hub.approvals.lookUpTools(info.agent) }
    LookingAgain(hub, info.state)
    var open by rememberSaveable(info.agent) { mutableStateOf<String?>(null) }
    var adding by rememberSaveable(info.agent) { mutableStateOf(false) }
    if (adding && links != null) return AddConnection(hub, info.agent) { adding = false }
    Page(onBack, title = "Connected tools") {
        Lead("$name uses what is on without asking you first")
        if (info.blocked != null) {
            Text(toolsLine(info, name), color = Warn, fontSize = 15.sp, lineHeight = 21.sp)
            Spacer(Modifier.height(16.dp))
        }
        val servers = info.servers
        fun isOn(what: String) = switching[info.agent to what] ?: (info.isOn(what) == true)
        // A server's switch takes its tools along before the computer has answered.
        fun toolOn(t: AgentTool, server: String) = switching[info.agent to t.name] ?: switching[info.agent to wholeServer(server)] ?: t.on
        val listed = toolGroups(info.tools)
        // One that is on may not be looked up yet, and must still be there to switch off.
        val groups = (listed + servers.orEmpty().filter { s -> s.on && listed.none { it.first == s.name } }.map { it.name to emptyList<AgentTool>() }).sortedBy { it.first.lowercase() }
        // What keeps a server from working, switched on or not. Those without tools have no switch to show it next to.
        val troubles = links?.servers.orEmpty().mapNotNull { c -> trouble(c, name)?.let { c.name to it } }.toMap()
        val noSwitch = links?.servers.orEmpty().filter { c -> (c.name in troubles || c.status == "off") && groups.none { it.first == c.name } }
        if (servers != null && info.state == "ready" && servers.size > 1) {
            AllRow(name, servers.size, servers.all { isOn(wholeServer(it.name)) }) { on ->
                for (s in servers) if (isOn(wholeServer(s.name)) != on) hub.approvals.switchTool(info.agent, wholeServer(s.name), on)
            }
            Spacer(Modifier.height(16.dp))
        }
        if (groups.isNotEmpty()) CardGroup {
            groups.forEachIndexed { i, (server, tools) ->
                if (i > 0) Line()
                val on = tools.count { toolOn(it, server) }
                val whole = isOn(wholeServer(server))
                // Before they are looked up, only the ones switched off are here.
                val unknown = tools.isEmpty() || (whole && info.state != "ready")
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable(onClickLabel = if (open == server) "Hide its tools" else "Show its tools") { open = if (open == server) null else server }.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 12.dp)) {
                        Text(server, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text(if (unknown) "On" else if (on == tools.size) "All ${tools.size} on" else "$on of ${tools.size} on", color = if (on > 0 || unknown) Brand else Muted, fontSize = 14.sp)
                        troubles[server]?.let { Text(it, color = Warn, fontSize = 14.sp, lineHeight = 19.sp) }
                        if (passesOn(tools)) Text("Also opens the servers behind it", color = Warn, fontSize = 14.sp, lineHeight = 19.sp)
                    }
                    if (servers != null) OnOff(whole, Modifier.semantics { contentDescription = server }.padding(end = 16.dp)) { hub.approvals.switchTool(info.agent, wholeServer(server), it) }
                }
                if (open == server) {
                    for (t in tools) ToolRow(t, toolOn(t, server)) { hub.approvals.switchTool(info.agent, t.name, it) }
                    links?.servers?.firstOrNull { it.name == server && "remove" in it.can }?.let { Remove(it.name, name) { hub.approvals.disconnect(info.agent, server) } }
                }
            }
        }
        if (noSwitch.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            CardGroup {
                noSwitch.forEachIndexed { i, c ->
                    if (i > 0) Line()
                    ConnectionRow(c, name)
                }
            }
        }
        if (servers != null && groups.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text("A server that is on includes tools it adds later. Tap its name for single tools.", color = Muted, fontSize = 14.sp, lineHeight = 19.sp)
        }
        Spacer(Modifier.height(16.dp))
        when (info.state) {
            "idle", "looking" -> Text("Looking for tools…", color = Muted, fontSize = 14.sp)
            "failed" -> {
                Text("$name couldn't list its tools", color = Warn, fontSize = 14.sp)
                QuietButton("Try again", Brand) { hub.approvals.lookUpTools(info.agent) }
            }
            else -> {
                if (groups.isEmpty() && noSwitch.isEmpty()) Text("No connected tools found", color = Muted, fontSize = 14.sp)
                // The computer can't name these, so there is no switch for them.
                Text("Tools from your $name account aren't listed and stay blocked.", color = Muted, fontSize = 14.sp, lineHeight = 19.sp)
            }
        }
        if (links != null) ChangeOf(hub, links, name) { adding = true }
        if (info.acts == true) {
            Spacer(Modifier.height(8.dp))
            SideNote("$name can also run commands, so it may get around these switches.", warn = true)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
internal fun Line() = Spacer(Modifier.fillMaxWidth().padding(start = 16.dp).height(1.dp).background(Hairline))

/** All at once, asked again first: it can't be told from here what they all can do. */
@Composable
private fun AllRow(name: String, count: Int, on: Boolean, onChange: (Boolean) -> Unit) {
    var sure by rememberSaveable { mutableStateOf(false) }
    CardGroup {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("All $count servers", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            OnOff(on, Modifier.semantics { contentDescription = "All servers" }) { if (it) sure = true else onChange(false) }
        }
        if (sure && !on) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            Text("$name could then send, change and delete things in all of them without asking you.", color = Warn, fontSize = 15.sp, lineHeight = 21.sp)
            SoftButton("Turn all on", Modifier.fillMaxWidth().padding(top = 12.dp), color = Bg, fill = Warn) { sure = false; onChange(true) }
            QuietButton("Cancel") { sure = false }
        }
    }
}

@Composable
internal fun OnOff(on: Boolean, modifier: Modifier = Modifier, onChange: ((Boolean) -> Unit)?) = Switch(
    on, onChange, modifier,
    colors = SwitchDefaults.colors(checkedThumbColor = Bg, checkedTrackColor = Brand, uncheckedThumbColor = Muted, uncheckedTrackColor = Card, uncheckedBorderColor = Muted),
)

@Composable
private fun ToolRow(t: AgentTool, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 52.dp).padding(start = 32.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(toolLabel(t), color = Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        OnOff(on, onChange = null)
    }
}
