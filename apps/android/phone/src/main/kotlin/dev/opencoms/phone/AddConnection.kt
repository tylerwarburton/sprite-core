package dev.opencoms.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentConnections
import dev.opencoms.protocol.ConnectionChange
import dev.opencoms.protocol.DeviceDoBody
import dev.opencoms.protocol.NewConnection
import kotlinx.coroutines.delay

/** What was typed, as the computer takes it. Null while something is missing or can't be right. */
internal fun newConnection(name: String, address: String, key: String, header: String): NewConnection? {
    val url = address.trim().let { if ("://" in it) it else "https://$it" }
    val secret = key.trim().let { if (header.isBlank()) it.replace(Regex("^Bearer\\s+", RegexOption.IGNORE_CASE), "") else it }
    if (!Regex("[A-Za-z0-9]{1,32}").matches(name) || !Regex("https?://[^\\s/]+\\S*", RegexOption.IGNORE_CASE).matches(url) || url.length > 1990) return null
    if (secret.any { it !in ' '..'~' } || (header.isNotBlank() && !Regex("[A-Za-z0-9-]{1,64}").matches(header.trim()))) return null
    return NewConnection(name, url, secret.ifEmpty { null }, header.trim().ifEmpty { null }.takeIf { secret.isNotEmpty() })
}

/** Whether a key would cross the internet for anyone on the way to read. An address can hold one too. */
internal fun inTheOpen(s: NewConnection): Boolean {
    val (host, rest) = Regex("(?i)http://(\\[[^\\]]*]|[^/?:]+)(?::\\d+)?/?(.*)").matchEntire(s.url.orEmpty())?.destructured ?: return false
    if (s.key == null && '?' !in rest) return false
    val h = host.lowercase().trim('[', ']')
    val ip = h.split('.').map { it.toIntOrNull() ?: -1 }.takeIf { it.size == 4 && it.all { n -> n in 0..255 } }
    return when {
        ip != null -> !(ip[0] == 127 || ip[0] == 10 || (ip[0] == 192 && ip[1] == 168) || (ip[0] == 172 && ip[1] in 16..31) || (ip[0] == 169 && ip[1] == 254) || (ip[0] == 100 && ip[1] in 64..127))
        ':' in h -> !(h == "::1" || Regex("f[cd]..:.*|fe[89ab].:.*").matches(h))
        // One word, or a name only a home network knows.
        else -> '.' in h && listOf(".local", ".lan", ".internal", ".home.arpa", ".localhost").none(h::endsWith)
    }
}

/** How a change went, in words for the person. Null when it's done. */
internal fun changeLine(c: ConnectionChange, name: String): String? = when {
    c.state == "working" -> if (c.action == "remove") "Removing ${c.name}…" else if (c.action == "add") "Adding ${c.name}…" else "Changing ${c.name}…"
    c.state != "failed" -> null
    c.why == "exists" -> "$name already has one called ${c.name}"
    c.why == "address" -> "That address can't be used"
    c.action == "add" -> "$name didn't accept it"
    else -> "$name couldn't change ${c.name}"
}

/** It's there, and what is left to do before the agent uses it. [switches]: OpenComs has a switch for it, which starts off. */
internal fun addedLine(agent: String, name: String, switches: Boolean): String = when {
    switches -> "Added. Turn it on under Connected tools."
    agent == "hermes" -> "Added. If $name doesn't use it yet, restart $name."
    else -> "Added"
}

/** Under an agent's connections: how the last change is going, and the way to add one. */
@Composable
internal fun ChangeOf(hub: Hub, info: AgentConnections, name: String, onAdd: () -> Unit) {
    val changing by hub.approvals.changing.collectAsStateWithLifecycle()
    val now = changing[info.agent] ?: info.change
    // How one ended long ago is no news.
    var seen by rememberSaveable(info.agent) { mutableStateOf(false) }
    if (now?.state == "working") seen = true
    KeepLooking(hub, now)
    val line = now?.takeIf { seen }?.let { changeLine(it, name) }
    if (line != null) SideNote(line, warn = now?.state == "failed")
    if (info.add) SoftButton("Add a connection", Modifier.fillMaxWidth().padding(vertical = 8.dp), onClick = onAdd)
}

/** The answer can get lost on the way, so ask how it stands. */
@Composable
private fun KeepLooking(hub: Hub, change: ConnectionChange?) = LaunchedEffect(change) {
    while (change?.state == "working") {
        delay(15_000)
        hub.approvals.refresh()
    }
}

/** Asked once more: the key goes with it. */
@Composable
internal fun Remove(server: String, name: String, onRemove: () -> Unit) {
    var sure by rememberSaveable(server) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
        if (!sure) QuietButton("Remove $server", Bad) { sure = true }
        else {
            Text("$name loses it on your computer too, with its key.", color = Warn, fontSize = 15.sp, lineHeight = 21.sp)
            SoftButton("Remove", Modifier.fillMaxWidth().padding(top = 12.dp), color = Bg, fill = Warn) { sure = false; onRemove() }
            QuietButton("Cancel") { sure = false }
        }
    }
}

/** One server for one agent or several: typed once, saved in each agent's own settings on the computer. */
@Composable
internal fun AddConnection(hub: Hub, first: String, filled: DeviceDoBody? = null, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val state by hub.approvals.state.collectAsStateWithLifecycle()
    // Opened from a notification, right after the app started, there may be no list yet.
    LaunchedEffect(Unit) { if (hub.approvals.state.value == null) hub.approvals.refresh() }
    val changing by hub.approvals.changing.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val open = state?.connections.orEmpty().filter { it.add }
    // Several agents of one program share its settings.
    val all = agents.filter { a -> open.any { it.agent == a.id } }.sortedBy { it.id != first }.distinctBy { it.vendor ?: it.id }
    fun nameOf(id: String) = agents.firstOrNull { it.id == id }.let { a -> Vendors.byId(a?.vendor.orEmpty())?.name ?: a?.name ?: id }

    var name by rememberSaveable { mutableStateOf(filled?.name.orEmpty()) }
    var address by rememberSaveable { mutableStateOf(filled?.url.orEmpty()) }
    // Not kept when the screen goes away: it's a key.
    var key by remember { mutableStateOf("") }
    var header by rememberSaveable { mutableStateOf(filled?.header.orEmpty()) }
    var ownHeader by rememberSaveable { mutableStateOf(filled?.header != null) }
    var chosen by rememberSaveable { mutableStateOf(listOf(first)) }
    var sent by rememberSaveable { mutableStateOf<List<String>?>(null) }

    val asked = sent
    if (asked != null) {
        val going = asked.map { id -> id to (changing[id] ?: open.firstOrNull { it.agent == id }?.change)?.takeIf { it.action == "add" && it.name == name } }
        KeepLooking(hub, going.firstOrNull { it.second?.state == "working" }?.second)
        val failed = going.any { it.second?.state == "failed" }
        Page(onBack, title = name, bottom = {
            BigButton("Done", enabled = going.none { it.second?.state == "working" }, onClick = onBack)
            if (failed) QuietButton("Change it") { sent = null }
        }) {
            CardGroup {
                going.forEachIndexed { i, (id, c) ->
                    if (i > 0) Line()
                    val line = if (c == null) "The computer didn't answer" else changeLine(c, nameOf(id)) ?: addedLine(id, nameOf(id), state?.tools.orEmpty().any { it.agent == id })
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(nameOf(id), color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text(line, color = if (c?.state == "done") Good else if (c?.state == "working") Muted else Warn, fontSize = 14.sp, lineHeight = 19.sp)
                    }
                }
            }
        }
        return
    }

    val server = newConnection(name, address, key, if (ownHeader) header else "")
    Page(onBack, title = "Add a connection", bottom = {
        BigButton("Add", enabled = server != null && chosen.isNotEmpty()) {
            if (server != null) {
                for (id in chosen) hub.approvals.connect(id, server)
                sent = chosen
                key = ""
            }
        }
    }) {
        Lead("Any MCP server with a web address")
        // The field shows only one line of it, and a wrong address would get the key.
        if (filled?.url != null && address == filled.url) SideNote("${nameOf(first)} filled this in. Check the address before you type a key:\n${filled.url}", warn = true)
        Field("Name", name) { name = it.trim() }
        if (name.isNotEmpty() && !Regex("[A-Za-z0-9]{1,32}").matches(name)) SideNote("Letters and numbers only", warn = true)
        Field("Web address", address, KeyboardType.Uri) { address = it.trim() }
        Field("Key, if it needs one", key, KeyboardType.Password, secret = true) { key = it }
        if (server != null && inTheOpen(server)) SideNote("This address starts with http, so the key travels unprotected. Use https if you can.", warn = true)
        if (ownHeader) Field("Header, like X-API-Key", header) { header = it.trim() }
        else QuietButton("The key has its own header") { ownHeader = true }
        if (all.size > 1) {
            Text("For", color = Muted, fontSize = 15.sp, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
            CardGroup {
                all.forEachIndexed { i, a ->
                    if (i > 0) Line()
                    val on = a.id in chosen
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { chosen = if (on) chosen - a.id else chosen + a.id }.semantics { contentDescription = "For ${nameOf(a.id)}" }.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(nameOf(a.id), color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Tick(on)
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        SideNote("The key goes straight to your computer, encrypted. It's kept in the agent's own settings there.")
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Field(label: String, value: String, type: KeyboardType = KeyboardType.Text, secret: Boolean = false, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth().padding(bottom = 10.dp).semantics { contentDescription = label },
    placeholder = { Text(label, color = Muted) }, singleLine = true, shape = RoundedCornerShape(16.dp),
    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
    keyboardOptions = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false),
)
