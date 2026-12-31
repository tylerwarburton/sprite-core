package dev.opencoms.phone

import dev.opencoms.protocol.AgentConnections
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.ApprovalActions
import dev.opencoms.protocol.ApprovalsDoBody
import dev.opencoms.protocol.ApprovalsStateBody
import dev.opencoms.protocol.ConnectionChange
import dev.opencoms.protocol.NewConnection
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * What agents want to do that needs the person's OK (SPEC §3, `approvals.*`).
 * The computer holds the requests and the clock; this shows them and passes answers on.
 */
class Approvals(
    private val scope: CoroutineScope,
    private val waitMs: Long = 12_000,
    private val send: suspend (type: String, body: JsonObject) -> Boolean,
) {
    /** null until the computer has said */
    private val _state = MutableStateFlow<ApprovalsStateBody?>(null)
    val state: StateFlow<ApprovalsStateBody?> = _state.asStateFlow()

    /** Answers on their way, request id to action. A request stays here until the computer says how it ended. */
    private val _sending = MutableStateFlow<Map<String, String>>(emptyMap())
    val sending: StateFlow<Map<String, String>> = _sending.asStateFlow()

    /** Agent id to the mode just chosen, until the computer confirms it or shows another one. */
    private val _choosing = MutableStateFlow<Map<String, String>>(emptyMap())
    val choosing: StateFlow<Map<String, String>> = _choosing.asStateFlow()

    /** Agent id and tool to the switch just made, until the computer shows the same. */
    private val _switching = MutableStateFlow<Map<Pair<String, String>, Boolean>>(emptyMap())
    val switching: StateFlow<Map<Pair<String, String>, Boolean>> = _switching.asStateFlow()

    /** Have the computer ask [agent]'s own app what it's connected to. */
    fun lookUpTools(agent: String) {
        val s = _state.value ?: return refresh()
        if (s.tools.none { it.agent == agent } && s.connections.orEmpty().none { it.agent == agent }) return
        submit(ApprovalsDoBody(s.session, ApprovalActions.TOOLS, agent = agent))
    }

    /** Agent id to the change of its connections that is on its way, until the computer says how it goes. */
    private val _changing = MutableStateFlow<Map<String, ConnectionChange>>(emptyMap())
    val changing: StateFlow<Map<String, ConnectionChange>> = _changing.asStateFlow()

    /** Give [agent] one more. The key goes to the computer and stays nowhere on the phone. */
    fun connect(agent: String, server: NewConnection) = change(agent, "add", server) { it.add }

    fun switchConnection(agent: String, name: String, on: Boolean) = change(agent, "switch", NewConnection(name), if (on) "on" else "off") { it.may("switch", name) }

    fun disconnect(agent: String, name: String) = change(agent, "remove", NewConnection(name)) { it.may("remove", name) }

    private fun AgentConnections.may(action: String, name: String) = servers.any { it.name == name && action in it.can }

    private fun change(agent: String, action: String, server: NewConnection, to: String? = null, allowed: (AgentConnections) -> Boolean) {
        val s = _state.value ?: return refresh()
        val now = s.connections?.firstOrNull { it.agent == agent } ?: return
        if (!allowed(now) || now.change?.state == "working" || agent in _changing.value) return
        val mine = ConnectionChange(action, server.name, "working")
        _changing.update { it + (agent to mine) }
        submit(ApprovalsDoBody(s.session, action, agent = agent, to = to, server = server))
        scope.launch {
            delay(waitMs)
            if (_changing.value[agent] !== mine) return@launch
            // Nothing came back: show what the computer last said, and ask it again.
            _changing.update { it - agent }
            refresh()
        }
    }

    /** May [agent] use this connected tool, or all of a server ([wholeServer])? It won't ask before it does. */
    fun switchTool(agent: String, tool: String, on: Boolean) {
        val s = _state.value ?: return refresh()
        if (s.tools.firstOrNull { it.agent == agent }?.isOn(tool) == null) return
        val key = agent to tool
        _switching.update { it + (key to on) }
        submit(ApprovalsDoBody(s.session, ApprovalActions.TOOL, agent = agent, tool = tool, to = if (on) "on" else "off"))
        scope.launch {
            delay(waitMs)
            if (_switching.value[key] != on) return@launch
            // Nothing came back: show what the computer last said, and ask it again.
            _switching.update { it - key }
            refresh()
        }
    }

    /** Agent id to the switch just made for acting at all, until the computer shows the same. */
    private val _acting = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val acting: StateFlow<Map<String, Boolean>> = _acting.asStateFlow()

    /** May [agent], which can't ask first, run commands and change files? */
    fun letAct(agent: String, on: Boolean) {
        val s = _state.value ?: return refresh()
        if (s.tools.firstOrNull { it.agent == agent }?.acts == null) return
        _acting.update { it + (agent to on) }
        submit(ApprovalsDoBody(s.session, ApprovalActions.ACTS, agent = agent, to = if (on) "on" else "off"))
        scope.launch {
            delay(waitMs)
            if (_acting.value[agent] != on) return@launch
            // Nothing came back: show what the computer last said, and ask it again.
            _acting.update { it - agent }
            refresh()
        }
    }

    /** How much [agent] may do on the computer by itself. The computer keeps it and applies it. */
    fun choose(agent: String, mode: String) {
        val s = _state.value ?: return refresh()
        if (s.modes.firstOrNull { it.agent == agent }?.offers?.contains(mode) != true) return
        val mine = mapOf(agent to mode)
        _choosing.update { it + mine }
        submit(ApprovalsDoBody(s.session, ApprovalActions.MODE, agent = agent, mode = mode))
        scope.launch {
            delay(waitMs)
            if (_choosing.value[agent] != mode) return@launch
            // Nothing came back: show what the computer last said, and ask it again.
            _choosing.update { it - agent }
            refresh()
        }
    }

    fun refresh() {
        scope.launch { send(Types.APPROVALS_GET, JsonObject(emptyMap())) }
    }

    fun turn(on: Boolean) {
        val s = _state.value ?: return refresh()
        submit(ApprovalsDoBody(s.session, if (on) ApprovalActions.ON else ApprovalActions.OFF))
        _state.value = s.copy(access = if (on) "connecting" else "off", request = null, items = if (on) s.items else emptyList())
    }

    fun answer(item: Approval, allow: Boolean) = answer(item.id, item.seen, if (allow) ApprovalActions.ALLOW else ApprovalActions.DENY)

    /** From the watch: its session may be old, so only what was shown there counts. */
    fun fromWatch(body: ApprovalsDoBody) {
        if (body.action != ApprovalActions.ALLOW && body.action != ApprovalActions.DENY) return
        answer(body.id ?: return, body.seen ?: return, body.action)
    }

    private fun answer(id: String, seen: String, action: String) {
        val s = _state.value ?: return refresh()
        val item = s.open.firstOrNull { it.id == id && it.seen == seen } ?: return
        if (action == ApprovalActions.ALLOW && !item.canAllow) return
        // One answer at a time: a second tap never turns a Deny into an Allow.
        if (id in _sending.value) return
        _sending.update { it + (id to action) }
        submit(ApprovalsDoBody(s.session, action, id, seen))
        scope.launch {
            delay(waitMs)
            if (id !in _sending.value) return@launch
            // Nothing came back: offer the buttons again and look at how it stands.
            _sending.update { it - id }
            refresh()
        }
    }

    private fun submit(body: ApprovalsDoBody) {
        scope.launch { send(Types.APPROVALS_DO, Protocol.json.encodeToJsonElement(ApprovalsDoBody.serializer(), body).jsonObject) }
    }

    fun onState(s: ApprovalsStateBody) {
        _state.value = s
        _changing.update { m -> m.filterKeys { agent -> s.connections?.firstOrNull { it.agent == agent }?.change?.let { it.action == m[agent]?.action && it.name == m[agent]?.name } != true } }
        val open = s.open.map { it.id }.toSet()
        _sending.update { m -> m.filterKeys { it in open } }
        _choosing.value = emptyMap()
        // Several switches can be on their way at once, so each one waits for its own answer.
        _switching.update { m -> m.filter { (k, on) -> s.tools.firstOrNull { it.agent == k.first }?.isOn(k.second) == !on } }
        _acting.update { m -> m.filter { (agent, on) -> s.tools.firstOrNull { it.agent == agent }?.acts == !on } }
    }

    fun clear() {
        _changing.value = emptyMap()
        _switching.value = emptyMap()
        _acting.value = emptyMap()
        _choosing.value = emptyMap()
        _state.value = null
        _sending.value = emptyMap()
    }

    companion object {
        /** The watch gets open requests only, no list of tools, and no more than fits in one message to it (100 KB). */
        fun forWatch(s: ApprovalsStateBody): ApprovalsStateBody {
            var left = 80_000
            return s.copy(tools = emptyList(), connections = null, items = s.open.takeWhile {
                left -= Protocol.json.encodeToString(Approval.serializer(), it).toByteArray().size
                left >= 0
            })
        }
    }
}

/** Short enough to read whole on a card, so it can be allowed right there. */
internal fun fitsOnCard(a: Approval): Boolean {
    val text = a.text ?: a.summary
    return text.length <= 180 && a.summary.length <= 180 && text.lines().size <= 4 && a.to.sumOf { it.length } <= 80 && (a.toCount ?: a.to.size) <= a.to.size
}

internal fun recipients(a: Approval): String? {
    if (a.to.isEmpty()) return null
    val more = (a.toCount ?: 0) - a.to.size
    return a.to.joinToString(", ") + if (more > 0) " and $more more" else ""
}

internal fun outcome(a: Approval): String = when (a.state) {
    "allowed" -> "Allowed"
    "denied" -> "Denied"
    "expired" -> "Timed out"
    "cancelled" -> "Cancelled"
    else -> ""
}

/** "4 min", then seconds in the last minute. */
internal fun timeLeft(a: Approval, now: Long): String {
    val s = ((a.expiresAt - now) / 1000).coerceAtLeast(0)
    return if (s >= 60) "${(s + 59) / 60} min" else "$s s"
}
