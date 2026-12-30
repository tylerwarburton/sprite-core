package dev.opencoms.phone

import dev.opencoms.protocol.AgentModeInfo
import dev.opencoms.protocol.AgentModes
import dev.opencoms.protocol.AgentTool
import dev.opencoms.protocol.AgentTools
import dev.opencoms.protocol.ToolServer
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.ApprovalsDoBody
import dev.opencoms.protocol.ApprovalsStateBody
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalsTest {
    private val sent = java.util.Collections.synchronizedList(mutableListOf<Pair<String, JsonObject>>())
    private fun link(waitMs: Long = 60_000) = Approvals(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), waitMs) { t, b -> sent.add(t to b) }
    private fun ask(id: String = "1", text: String? = "Hi Sam", canAllow: Boolean = true, state: String = "open") =
        Approval(id, "seen-$id", "openclaw:ronnie", "Ronnie", "Send an email", "An email", listOf("sam@example.com"), 1, text, 60_000, canAllow, state)
    private fun state(vararg items: Approval) = ApprovalsStateBody("a_1", "on", items = items.toList())
    private fun answers() = sent.filter { it.first == Types.APPROVALS_DO }.map { Protocol.json.decodeFromJsonElement(ApprovalsDoBody.serializer(), it.second) }

    /** The question goes out just after the switch is back, on another thread, so wait for it. */
    private suspend fun asksAgain() = withTimeout(5_000) { while (sent.last().first != Types.APPROVALS_GET) delay(5) }

    @Test fun answersOnceWithExactlyWhatWasShown() {
        val a = link()
        a.onState(state(ask()))
        a.answer(ask(), allow = false)
        a.answer(ask(), allow = true)
        assertEquals(listOf(ApprovalsDoBody("a_1", "deny", "1", "seen-1")), answers())
        assertEquals(mapOf("1" to "deny"), a.sending.value)
        a.onState(state(ask(state = "denied")))
        assertTrue(a.sending.value.isEmpty())
        // A second watch that still showed it changes nothing.
        a.fromWatch(ApprovalsDoBody("a_1", "allow", "1", "seen-1"))
        assertEquals(1, answers().size)
    }

    @Test fun ignoresAnswersToAnythingElse() {
        val a = link()
        a.onState(state(ask("1"), ask("2", canAllow = false), ask("3", state = "expired")))
        a.fromWatch(ApprovalsDoBody("a_old", "allow", "1", "other text"))
        a.fromWatch(ApprovalsDoBody("a_old", "allow", "2", "seen-2"))
        a.fromWatch(ApprovalsDoBody("a_old", "allow", "3", "seen-3"))
        a.fromWatch(ApprovalsDoBody("a_1", "on"))
        assertEquals(emptyList<ApprovalsDoBody>(), answers())
        a.fromWatch(ApprovalsDoBody("a_old", "allow", "1", "seen-1"))
        assertEquals(listOf(ApprovalsDoBody("a_1", "allow", "1", "seen-1")), answers())
    }

    @Test fun choosesOnlyAModeTheComputerOffers() = runBlocking {
        val a = link(waitMs = 50)
        val s = state().copy(modes = listOf(AgentModeInfo("claude-code", AgentModes.ASK, listOf(AgentModes.ASK, AgentModes.AUTO))))
        a.onState(s)
        a.choose("claude-code", AgentModes.FULL)
        a.choose("chatgpt", AgentModes.AUTO)
        assertEquals(emptyList<ApprovalsDoBody>(), answers())
        a.choose("claude-code", AgentModes.AUTO)
        assertEquals(listOf(ApprovalsDoBody("a_1", "mode", agent = "claude-code", mode = "auto")), answers())
        assertEquals("auto", a.choosing.value["claude-code"])
        // The computer has the last word, and silence doesn't count as a yes.
        a.onState(s)
        assertTrue(a.choosing.value.isEmpty())
        a.choose("claude-code", AgentModes.AUTO)
        withTimeout(5_000) { a.choosing.first { it.isEmpty() } }
        asksAgain()
        // The watch can answer requests, never change the mode.
        a.fromWatch(ApprovalsDoBody("a_1", "mode", agent = "claude-code", mode = "auto"))
        assertEquals(2, answers().size)
    }

    @Test fun switchesOnlyListedToolsAndWaitsForEach() = runBlocking {
        val a = link(waitMs = 50)
        fun tools(get: Boolean, drop: Boolean) = state().copy(tools = listOf(AgentTools("grok-build", "ready", listOf(AgentTool("kb__get", get), AgentTool("kb__drop", drop)))))
        a.onState(tools(false, false))
        a.switchTool("grok-build", "kb__other", true)
        a.switchTool("chatgpt", "kb__get", true)
        a.lookUpTools("chatgpt")
        assertEquals(emptyList<ApprovalsDoBody>(), answers())
        a.lookUpTools("grok-build")
        a.switchTool("grok-build", "kb__get", true)
        a.switchTool("grok-build", "kb__drop", true)
        assertEquals(
            listOf(
                ApprovalsDoBody("a_1", "tools", agent = "grok-build"),
                ApprovalsDoBody("a_1", "tool", agent = "grok-build", tool = "kb__get", to = "on"),
                ApprovalsDoBody("a_1", "tool", agent = "grok-build", tool = "kb__drop", to = "on"),
            ),
            answers(),
        )
        // The answer to the first doesn't switch the second back.
        a.onState(tools(true, false))
        assertEquals(mapOf(("grok-build" to "kb__drop") to true), a.switching.value)
        withTimeout(5_000) { a.switching.first { it.isEmpty() } }
        asksAgain()
        // The watch neither sees the list nor switches anything.
        assertTrue(Approvals.forWatch(tools(true, true)).tools.isEmpty())
        a.fromWatch(ApprovalsDoBody("a_1", "tool", agent = "grok-build", tool = "kb__get", to = "on"))
        assertEquals(3, answers().size)
    }

    @Test fun switchesAWholeServer() = runBlocking {
        val a = link()
        fun kb(on: Boolean, servers: Boolean = true) = AgentTools("grok-build", "ready", listOf(AgentTool("kb__get", on), AgentTool("kb__drop", false)), servers = if (servers) listOf(ToolServer("kb", on)) else null)
        a.onState(state().copy(tools = listOf(kb(false, servers = false))))
        a.switchTool("grok-build", "kb__*", true)
        assertEquals("a computer that can't", emptyList<ApprovalsDoBody>(), answers())
        a.onState(state().copy(tools = listOf(kb(false))))
        a.switchTool("grok-build", "crm__*", true)
        a.switchTool("grok-build", "kb__*", true)
        assertEquals(listOf(ApprovalsDoBody("a_1", "tool", agent = "grok-build", tool = "kb__*", to = "on")), answers())
        a.onState(state().copy(tools = listOf(kb(false))))
        assertEquals("not yet", mapOf(("grok-build" to "kb__*") to true), a.switching.value)
        a.onState(state().copy(tools = listOf(kb(true))))
        assertTrue(a.switching.value.isEmpty())
    }

    @Test fun saysWhereSomethingIsOn() {
        fun line(vararg servers: Pair<String, Boolean>, tools: List<AgentTool> = emptyList()) = toolsLine(AgentTools("grok-build", "idle", tools, servers = servers.map { ToolServer(it.first, it.second) }), "Grok")
        assertEquals("All off", line("kb" to false))
        assertEquals("On: crm, kb", line("kb" to true, "crm" to false, tools = listOf(AgentTool("crm__list", true), AgentTool("kb__drop", false))))
        assertEquals("On: a, b and 2 more", line("a" to true, "b" to true, "c" to true, "d" to true))
        // One whose tool calls others opens more than its list says.
        assertTrue(passesOn(listOf(AgentTool("mobile-ai__hub_search", false), AgentTool("mobile-ai__hub_call", false))))
        assertFalse(passesOn(listOf(AgentTool("phone__call", false), AgentTool("phone__call_back", false), AgentTool("ci__list_runs", false))))
    }

    @Test fun letsAnAgentActOnlyWhereTheComputerHasTheSwitch() = runBlocking {
        val a = link(waitMs = 50)
        fun acts(on: Boolean?) = state().copy(tools = listOf(AgentTools("grok-build", "idle", acts = on)))
        a.onState(acts(null))
        a.letAct("grok-build", true)
        a.onState(acts(false))
        a.letAct("chatgpt", true)
        assertEquals(emptyList<ApprovalsDoBody>(), answers())
        a.letAct("grok-build", true)
        assertEquals(listOf(ApprovalsDoBody("a_1", "acts", agent = "grok-build", to = "on")), answers())
        // Something else changed meanwhile: the switch stays where the person put it until its own answer.
        a.onState(acts(false))
        assertEquals(mapOf("grok-build" to true), a.acting.value)
        a.onState(acts(true))
        assertTrue(a.acting.value.isEmpty())
        // No answer: back to what the computer said.
        a.letAct("grok-build", false)
        withTimeout(5_000) { a.acting.first { it.isEmpty() } }
        asksAgain()
        a.fromWatch(ApprovalsDoBody("a_1", "acts", agent = "grok-build", to = "on"))
        assertEquals(2, answers().size)
    }

    @Test fun offersTheButtonsAgainWhenTheComputerStaysSilent() = runBlocking {
        val a = link(waitMs = 50)
        a.onState(state(ask()))
        a.answer(ask(), allow = true)
        withTimeout(5_000) { a.sending.first { it.isEmpty() } }
        asksAgain()
    }

    @Test fun theWatchGetsOpenRequestsThatFitInOneMessage() {
        val long = "é".repeat(20_000)
        val s = Approvals.forWatch(state(ask("0", state = "denied"), ask("1", long), ask("2", long), ask("3")))
        assertEquals(listOf("1"), s.items.map { it.id })
    }

    @Test fun onlyShortRequestsAreAllowedOnTheCard() {
        assertTrue(fitsOnCard(ask()))
        assertFalse(fitsOnCard(ask(text = "x".repeat(181))))
        assertFalse(fitsOnCard(ask(text = "a\nb\nc\nd\ne")))
        assertFalse(fitsOnCard(ask().copy(toCount = 30)))
        assertFalse(fitsOnCard(ask().copy(summary = "x".repeat(181))))
        assertEquals("sam@example.com and 29 more", recipients(ask().copy(toCount = 30)))
    }

    @Test fun saysHowMuchTimeIsLeft() {
        assertEquals(listOf("1 min", "59 s", "0 s"), listOf(0L, 1_000L, 90_000L).map { timeLeft(ask(), it) })
    }

    @Test fun `says that Hermes asks only about risky things`() {
        fun ask(agent: String) = modeLine(AgentModeInfo(agent, AgentModes.ASK, listOf(AgentModes.ASK, AgentModes.FULL)), agent, AgentModes.ASK)
        assertTrue(ask("hermes").contains("risky"))
        assertEquals("You decide each time", ask("copilot"))
    }
}
