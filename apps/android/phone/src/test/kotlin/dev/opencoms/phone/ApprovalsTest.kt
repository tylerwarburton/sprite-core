package dev.opencoms.phone

import dev.opencoms.protocol.AgentModeInfo
import dev.opencoms.protocol.AgentModes
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.ApprovalsDoBody
import dev.opencoms.protocol.ApprovalsStateBody
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
        assertEquals(Types.APPROVALS_GET, sent.last().first)
        // The watch can answer requests, never change the mode.
        a.fromWatch(ApprovalsDoBody("a_1", "mode", agent = "claude-code", mode = "auto"))
        assertEquals(2, answers().size)
    }

    @Test fun offersTheButtonsAgainWhenTheComputerStaysSilent() = runBlocking {
        val a = link(waitMs = 50)
        a.onState(state(ask()))
        a.answer(ask(), allow = true)
        withTimeout(5_000) { a.sending.first { it.isEmpty() } }
        assertEquals(Types.APPROVALS_GET, sent.last().first)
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
}
