package dev.opencoms.phone

import dev.opencoms.protocol.AgentModel
import dev.opencoms.protocol.AgentModels
import dev.opencoms.protocol.ModelsSetBody
import dev.opencoms.protocol.ModelsStateBody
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
 * Which model each agent on the computer uses and how long it thinks (SPEC §3, `models.*`).
 * The computer has the lists and keeps the choice; this shows them and passes a choice on.
 */
class Models(
    private val scope: CoroutineScope,
    private val waitMs: Long = 12_000,
    private val send: suspend (type: String, body: JsonObject) -> Boolean,
) {
    /** null until the computer has said; an older one never does */
    private val _state = MutableStateFlow<ModelsStateBody?>(null)
    val state: StateFlow<ModelsStateBody?> = _state.asStateFlow()

    /** Agent id to what was just chosen, until the computer confirms it or shows something else. */
    private val _choosing = MutableStateFlow<Map<String, ModelsSetBody>>(emptyMap())
    val choosing: StateFlow<Map<String, ModelsSetBody>> = _choosing.asStateFlow()

    fun refresh() {
        scope.launch { send(Types.MODELS_GET, JsonObject(emptyMap())) }
    }

    /** Null goes back to the computer's own setting. */
    fun choose(agent: String, model: String?, effort: String?) {
        val s = _state.value ?: return refresh()
        val info = s.agents.firstOrNull { it.agent == agent } ?: return
        if (model != null && info.models.none { it.id == model }) return
        val body = ModelsSetBody(s.session, agent, model, effort)
        _choosing.update { it + (agent to body) }
        scope.launch { send(Types.MODELS_SET, Protocol.json.encodeToJsonElement(ModelsSetBody.serializer(), body).jsonObject) }
        scope.launch {
            delay(waitMs)
            if (_choosing.value[agent] !== body) return@launch
            // Nothing came back: show what the computer last said, and ask it again.
            _choosing.update { it - agent }
            refresh()
        }
    }

    fun onState(s: ModelsStateBody) {
        _state.value = s
        _choosing.value = emptyMap()
    }

    fun clear() {
        _state.value = null
        _choosing.value = emptyMap()
    }
}

internal fun AgentModels.own(): AgentModel? = models.firstOrNull { it.isDefault == true }

/** The model whose thinking can be set. Which one counts while none is chosen follows the computer (models.ts, `usedModel`). */
internal fun AgentModels.used(): AgentModel? = if (model != null) models.firstOrNull { it.id == model } else own() ?: models.firstOrNull()

/** How long to think after switching to [next]: as before if it can, else little. */
internal fun AgentModels.effortFor(next: AgentModel?): String? {
    val offers = next?.efforts.orEmpty()
    return effort?.let { e -> e.takeIf { it in offers } ?: "low".takeIf { it in offers } ?: offers.firstOrNull() }
}

internal fun effortName(id: String) = when (id) {
    "none" -> "Off"
    "xhigh" -> "Extra high"
    else -> id.replaceFirstChar(Char::uppercase)
}
