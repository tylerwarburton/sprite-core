package dev.opencoms.phone

import dev.opencoms.protocol.Character
import dev.opencoms.protocol.MockAgent

/** One turn of history passed to a backend. */
data class Turn(val fromUser: Boolean, val text: String)

/**
 * An AI the phone answers for by itself: the offline demo, or a service reached
 * with the person's own key. Agents on the computer go through the relay instead (Hub.kt).
 */
interface AgentBackend {
    /** short label shown in the UI, e.g. "demo", "OpenRouter" */
    val label: String
    val kind: String

    /** [wishes]: the person's own words on how to answer, empty when there are none. [screens]: it may answer with a page to fill in. */
    suspend fun reply(character: Character, history: List<Turn>, text: String, fromWatch: Boolean, wishes: String, screens: Boolean = false): String
}

object MockBackend : AgentBackend {
    override val label = "demo"
    override val kind = "mock"
    override suspend fun reply(character: Character, history: List<Turn>, text: String, fromWatch: Boolean, wishes: String, screens: Boolean): String {
        kotlinx.coroutines.delay(600) // feel like an agent, show the thinking face
        return MockAgent.reply(character, text)
    }
}
