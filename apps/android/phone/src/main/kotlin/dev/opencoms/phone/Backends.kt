package dev.opencoms.phone

import dev.opencoms.protocol.Character
import dev.opencoms.protocol.MockAgent

/** One turn of history passed to a backend. */
data class Turn(val fromUser: Boolean, val text: String)

/**
 * Where a character's messages go. Today: the offline mock, or OpenRouter
 * straight from the phone. The relay/bridge backend (W1/W2) slots in here.
 */
interface AgentBackend {
    /** short label shown in the UI, e.g. "demo", "OpenRouter" */
    val label: String
    val kind: String
    suspend fun reply(character: Character, history: List<Turn>, text: String): String
}

object MockBackend : AgentBackend {
    override val label = "demo"
    override val kind = "mock"
    override suspend fun reply(character: Character, history: List<Turn>, text: String): String {
        kotlinx.coroutines.delay(600) // feel like an agent, show the thinking face
        return MockAgent.reply(character, text)
    }
}

