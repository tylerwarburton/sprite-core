package dev.opencoms.phone

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.AgentsListResultBody
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Emotions
import dev.opencoms.protocol.EmptyBody
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.MsgAgentBody
import dev.opencoms.protocol.MsgUserBody
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.StatusBody
import dev.opencoms.protocol.StatusStates
import dev.opencoms.protocol.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

data class ChatItem(
    val id: String,
    val agent: String,
    val fromUser: Boolean,
    val text: String,
    val origin: String,
    val ts: Long = System.currentTimeMillis(),
    val reply: MsgAgentBody? = null,
)

enum class WatchLink { UNKNOWN, NONE, WATCH_NO_APP, CONNECTED }

/**
 * Phone-side brain: receives envelopes from the watch (Data Layer) or the
 * phone UI, routes them to a backend, and sends status + replies back.
 */
class Hub(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefs = context.getSharedPreferences("opencoms", Context.MODE_PRIVATE)

    private val _items = MutableStateFlow<List<ChatItem>>(emptyList())
    val items: StateFlow<List<ChatItem>> = _items.asStateFlow()

    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    val busy: StateFlow<Set<String>> = _busy.asStateFlow()

    private val _watch = MutableStateFlow(WatchLink.UNKNOWN)
    val watch: StateFlow<WatchLink> = _watch.asStateFlow()

    private val _openRouterKey = MutableStateFlow(prefs.getString(KEY_OR, "").orEmpty())
    val openRouterKey: StateFlow<String> = _openRouterKey.asStateFlow()

    private val _model = MutableStateFlow(prefs.getString(KEY_MODEL, DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL })
    val model: StateFlow<String> = _model.asStateFlow()

    val tts = Speaker(context)

    /** Agents the paired bridge reported (agents.list.result). */
    private val _agents = MutableStateFlow<List<AgentInfo>>(emptyList())
    val agents: StateFlow<List<AgentInfo>> = _agents.asStateFlow()

    private data class Pending(val character: String, val sourceNode: String?, val fromWatch: Boolean)
    private val pending = java.util.concurrent.ConcurrentHashMap<String, Pending>()

    val relay = RelayLink(context, scope) { onRelayEnvelope(it) }

    init {
        relay.start()
        if (relay.state.value != RelayState.UNPAIRED) scope.launch { requestAgents() }
    }

    suspend fun pairWith(link: String): Result<Unit> {
        val parsed = runCatching { PairingLink.parse(link) }.getOrElse { return Result.failure(it) }
        return relay.claim(parsed).onSuccess { requestAgents() }
    }

    fun unpair() {
        relay.unpair()
        _agents.value = emptyList()
    }

    private suspend fun requestAgents() {
        val p = relay.pair ?: return
        relay.send(Envelope.make(Types.AGENTS_LIST, EmptyBody(), from = Senders.PHONE, pair = p))
    }

    /** The bridge agent wearing this character, if a computer is paired. */
    fun relayAgentFor(characterId: String): AgentInfo? {
        if (relay.state.value == RelayState.UNPAIRED) return null
        val list = _agents.value
        return list.firstOrNull { it.characterId == characterId && it.online }
            ?: list.firstOrNull { it.online && Cast.forKind(it.kind).id == characterId }
    }

    private fun characterForAgent(agentId: String?): String {
        val a = _agents.value.firstOrNull { it.id == agentId } ?: return Cast.byId(agentId).id
        return Cast.all.firstOrNull { it.id == a.characterId }?.id ?: Cast.forKind(a.kind).id
    }

    fun brainLabel(characterId: String): String =
        relayAgentFor(characterId)?.let { "computer: ${it.name}" } ?: backendFor(characterId).label

    private fun onRelayEnvelope(env: Envelope) {
        when (env.type) {
            Types.AGENTS_LIST_RESULT -> {
                _agents.value = env.bodyAs<AgentsListResultBody>().agents
                scope.launch { sendToWatch(agentsForWatch(), null) }
            }
            "pair.done", "pair.joined" -> scope.launch { requestAgents() }
            Types.STATUS -> {
                val s = env.bodyAs<StatusBody>()
                val p = s.about?.let { pending[it] } ?: return
                if (p.fromWatch) scope.launch { sendToWatch(env.copy(agent = p.character, from = Senders.PHONE), p.sourceNode) }
            }
            Types.MSG_AGENT -> {
                val body = env.bodyAs<MsgAgentBody>()
                val p = body.replyTo?.let { pending.remove(it) }
                val character = p?.character ?: characterForAgent(env.agent)
                if (p != null) _busy.update { it - character }
                addItem(ChatItem(env.id, character, false, body.text, "computer", reply = body))
                val out = env.copy(agent = character, from = Senders.PHONE)
                if (p == null || p.fromWatch) scope.launch { sendToWatch(out, p?.sourceNode) } else tts.speak(body, Cast.byId(character))
            }
            Types.ASK -> {
                val a = env.bodyAs<dev.opencoms.protocol.AskBody>()
                val character = characterForAgent(env.agent)
                val text = a.text + (a.options?.takeIf { it.isNotEmpty() }?.let { " Options: " + it.joinToString(", ") + "." } ?: "")
                val body = Emotions.reply("<<<surprised>>> $text")
                addItem(ChatItem(env.id, character, false, body.text, "computer", reply = body))
                scope.launch { sendToWatch(Envelope.make(Types.MSG_AGENT, body, from = Senders.PHONE, agent = character), null) }
            }
            Types.MOOD -> scope.launch { sendToWatch(env.copy(agent = characterForAgent(env.agent), from = Senders.PHONE), null) }
            else -> Log.i(TAG, "relay: ignoring ${env.type}")
        }
    }

    private fun agentsForWatch(): Envelope {
        val agents = Cast.all.map {
            val relayAgent = relayAgentFor(it.id)
            AgentInfo(id = it.id, name = it.name, kind = relayAgent?.kind ?: backendFor(it.id).kind, characterId = it.id, online = true)
        }
        return Envelope.make(Types.AGENTS_LIST_RESULT, AgentsListResultBody(agents), from = Senders.PHONE)
    }

    fun setOpenRouter(key: String, model: String) {
        prefs.edit().putString(KEY_OR, key.trim()).putString(KEY_MODEL, model.trim().ifBlank { DEFAULT_MODEL }).apply()
        _openRouterKey.value = key.trim()
        _model.value = model.trim().ifBlank { DEFAULT_MODEL }
    }

    /** The default character (Pip) always stays the offline demo; everyone else goes live once a key is set. */
    fun backendFor(agentId: String): AgentBackend {
        val key = _openRouterKey.value
        return if (agentId != Cast.default.id && key.isNotBlank()) OpenRouterBackend(key, _model.value) else MockBackend
    }

    fun refreshWatch() {
        scope.launch {
            _watch.value = try {
                val nodes = Wearable.getNodeClient(context).connectedNodes.await()
                if (nodes.isEmpty()) {
                    WatchLink.NONE
                } else {
                    val cap = Wearable.getCapabilityClient(context)
                        .getCapability(WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await()
                    if (cap.nodes.isNotEmpty()) WatchLink.CONNECTED else WatchLink.WATCH_NO_APP
                }
            } catch (e: Exception) {
                Log.w(TAG, "wearable api unavailable", e)
                WatchLink.NONE
            }
        }
    }

    /** Typed on the phone. */
    fun sendFromPhone(agentId: String, text: String) {
        val env = Envelope.make(Types.MSG_USER, MsgUserBody(text = text), from = Senders.PHONE, agent = agentId)
        handle(env, sourceNode = null)
    }

    /** Push a sample agent message to the watch, to test notifications without talking. */
    fun pingWatchAsAgent(agentId: String) {
        val c = Cast.byId(agentId)
        val body = Emotions.reply("<<<happy>>> Hey, it's ${c.name}! <<<talking>>> This is what it looks like when an agent reaches out to you.")
        val env = Envelope.make(Types.MSG_AGENT, body, from = Senders.PHONE, agent = agentId)
        addItem(ChatItem(env.id, agentId, false, body.text, "phone", reply = body))
        scope.launch { sendToWatch(env, null) }
    }

    fun handle(env: Envelope, sourceNode: String?) {
        when (env.type) {
            Types.MSG_USER -> onUserMessage(env, sourceNode)
            Types.AGENTS_LIST -> scope.launch {
                if (relay.state.value != RelayState.UNPAIRED) requestAgents()
                sendToWatch(agentsForWatch(), sourceNode)
            }
            Types.PING -> scope.launch {
                sendToWatch(Envelope.make(Types.PONG, EmptyBody(), from = Senders.PHONE), sourceNode)
            }
            else -> Log.i(TAG, "ignoring ${env.type}")
        }
    }

    private fun onUserMessage(env: Envelope, sourceNode: String?) {
        val agentId = Cast.byId(env.agent).id
        val text = env.bodyAs<MsgUserBody>().text.orEmpty()
        val fromWatch = env.from == Senders.WATCH
        val history = _items.value.filter { it.agent == agentId }.map { Turn(it.fromUser, it.text) }
        addItem(ChatItem(env.id, agentId, true, text, env.from))
        _busy.update { it + agentId }
        scope.launch {
            val relayAgent = relayAgentFor(agentId)
            val relayPair = relay.pair
            if (relayAgent != null && relayPair != null) {
                pending[env.id] = Pending(agentId, sourceNode, fromWatch)
                // Same id, so the bridge's replyTo/ref matches what the watch is waiting on.
                if (relay.send(env.copy(pair = relayPair, from = Senders.PHONE, agent = relayAgent.id))) return@launch
                pending.remove(env.id)
            }
            if (fromWatch) {
                sendToWatch(status(agentId, StatusStates.RECEIVED, env.id), sourceNode)
                sendToWatch(status(agentId, StatusStates.THINKING, env.id), sourceNode)
            }
            val raw = try {
                backendFor(agentId).reply(Cast.byId(agentId), history, text)
            } catch (e: Exception) {
                Log.w(TAG, "backend failed", e)
                "<<<sad>>> I couldn't reach my brain just now (${e.javaClass.simpleName}). <<<thinking>>> Check the phone's connection."
            }
            val body = Emotions.reply(raw, replyTo = env.id)
            val out = Envelope.make(Types.MSG_AGENT, body, from = Senders.PHONE, agent = agentId, thread = env.thread)
            addItem(ChatItem(out.id, agentId, false, body.text, "phone", reply = body))
            _busy.update { it - agentId }
            if (fromWatch) sendToWatch(out, sourceNode) else tts.speak(body, Cast.byId(agentId))
        }
    }

    private fun status(agent: String, state: String, ref: String) =
        Envelope.make(Types.STATUS, StatusBody(state = state, ref = ref), from = Senders.PHONE, agent = agent)

    private fun addItem(item: ChatItem) = _items.update { (it + item).takeLast(200) }

    private suspend fun sendToWatch(env: Envelope, preferredNode: String?) {
        try {
            val bytes = env.encode().toByteArray(Charsets.UTF_8)
            val targets = if (preferredNode != null) {
                listOf(preferredNode)
            } else {
                Wearable.getCapabilityClient(context)
                    .getCapability(WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await()
                    .nodes.map { it.id }
            }
            if (targets.isEmpty()) Log.i(TAG, "no watch reachable for ${env.type}")
            for (node in targets) {
                Wearable.getMessageClient(context).sendMessage(node, Protocol.WEAR_PATH, bytes).await()
            }
        } catch (e: Exception) {
            Log.w(TAG, "send to watch failed", e)
        }
    }

    companion object {
        const val TAG = "OpenComsHub"
        const val WATCH_CAPABILITY = "opencoms_watch"
        const val DEFAULT_MODEL = "openrouter/auto"
        private const val KEY_OR = "openrouter_key"
        private const val KEY_MODEL = "openrouter_model"
    }
}
