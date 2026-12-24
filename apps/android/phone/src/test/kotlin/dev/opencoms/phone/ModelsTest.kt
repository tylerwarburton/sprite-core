package dev.opencoms.phone

import dev.opencoms.protocol.AgentModel
import dev.opencoms.protocol.AgentModels
import dev.opencoms.protocol.ModelsSetBody
import dev.opencoms.protocol.ModelsStateBody
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {
    private val sent = java.util.Collections.synchronizedList(mutableListOf<Pair<String, JsonObject>>())
    private fun link(waitMs: Long = 60_000) = Models(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), waitMs) { t, b -> sent.add(t to b) }
    private val opus = AgentModel("opus", "Opus", efforts = listOf("low", "high", "max"), isDefault = true)
    private val haiku = AgentModel("haiku", "Haiku")
    private val claude = AgentModels("claude-code", models = listOf(opus, haiku))
    private fun choices() = sent.filter { it.first == Types.MODELS_SET }.map { Protocol.json.decodeFromJsonElement(ModelsSetBody.serializer(), it.second) }

    @Test fun choosesOnlyWhatTheComputerOffers() {
        val m = link()
        m.choose("claude-code", "opus", "low")
        assertEquals(listOf(Types.MODELS_GET), sent.map { it.first }) // not known yet: ask first
        m.onState(ModelsStateBody("m_1", listOf(claude)))
        m.choose("claude-code", "gone", null)
        m.choose("copilot", "opus", null)
        assertTrue(choices().isEmpty())
        m.choose("claude-code", "opus", "low")
        assertEquals(listOf(ModelsSetBody("m_1", "claude-code", "opus", "low")), choices())
        assertEquals("opus", m.choosing.value["claude-code"]?.model)
        // The computer has the last word.
        m.onState(ModelsStateBody("m_1", listOf(claude)))
        assertTrue(m.choosing.value.isEmpty())
    }

    @Test fun silenceIsNotAYes() = runBlocking {
        val m = link(waitMs = 50)
        m.onState(ModelsStateBody("m_1", listOf(claude)))
        m.choose("claude-code", "haiku", null)
        withTimeout(5_000) { m.choosing.first { it.isEmpty() } }
        withTimeout(5_000) { while (sent.last().first != Types.MODELS_GET) delay(5) } // asked again right after
    }

    @Test fun keepsTheThinkingWhereItCan() {
        assertEquals("high", claude.copy(effort = "high").effortFor(opus))
        assertEquals("low", claude.copy(effort = "medium").effortFor(opus))
        assertEquals(null, claude.copy(effort = "high").effortFor(haiku))
        assertEquals(null, claude.effortFor(opus))
        assertEquals("Extra high", effortName("xhigh"))
        assertEquals("Low", effortName("low"))
    }

    @Test fun knowsWhichModelAnswers() {
        assertEquals(opus, claude.used())
        assertEquals(haiku, claude.copy(model = "haiku").used())
        assertEquals(null, claude.copy(model = "gone").used())
    }
}
