package dev.opencoms.phone

import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.ReachTool
import dev.opencoms.protocol.SetupAwake
import dev.opencoms.protocol.SetupDoBody
import dev.opencoms.protocol.SetupJob
import dev.opencoms.protocol.SetupReach
import dev.opencoms.protocol.SetupStartup
import dev.opencoms.protocol.SetupStateBody
import dev.opencoms.protocol.SetupVendorInfo
import dev.opencoms.protocol.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputerLinkTest {
    private val sent = java.util.Collections.synchronizedList(mutableListOf<Pair<String, JsonObject>>())
    private fun link(waitMs: Long = 60_000) =
        ComputerLink(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), waitMs) { t, b -> sent.add(t to b) }

    private fun state(session: String) = SetupStateBody(session, "ok", vendors = listOf(SetupVendorInfo("claude", "off")))
    private fun asked(i: Int) = Protocol.json.decodeFromJsonElement(SetupDoBody.serializer(), sent[i].second)

    @Test fun asksForStateBeforeAnythingElse() {
        val c = link()
        c.link("claude")
        assertEquals(listOf(Types.SETUP_GET), sent.map { it.first })
    }

    @Test fun repeatsARequestOnceWhenTheComputerRestarted() {
        val c = link()
        c.onState(state("s_1"))
        c.link("claude")
        assertEquals("checking", c.state.value?.job?.step)
        c.onState(state("s_2"))
        c.onState(state("s_3"))
        assertEquals(listOf("s_1", "s_2"), listOf(asked(0).session, asked(1).session))
        assertEquals(2, sent.size)
    }

    @Test fun saysItIsAwayOnlyWhenTheRelaySaysSo() = runBlocking {
        suspend fun after(there: suspend () -> Boolean?): ComputerLink {
            val c = ComputerLink(CoroutineScope(SupervisorJob() + Dispatchers.Default), 100, there = there) { _, _ -> false }
            c.refresh()
            withTimeout(5_000) { c.reach.first { it == ComputerReach.SILENT } }
            kotlinx.coroutines.delay(400)
            return c
        }
        assertEquals("this phone slept or was offline", false, after { null }.away.value)
        assertEquals("the computer is there, its answer got lost", false, after { true }.away.value)
        var asked = 0
        assertEquals("it was only starting again", false, after { asked++ > 0 }.away.value)
        var there: Boolean? = false
        val gone = after { there }
        assertEquals(true, gone.away.value)
        there = null
        gone.checkAway()
        assertEquals("nobody could say, so it stays", true, gone.away.value)
        there = true
        gone.checkAway()
        assertEquals(false, gone.away.value)
        there = false
        gone.checkAway()
        gone.onHeard()
        assertEquals("it said something", false, gone.away.value)
    }

    @Test fun signsInAgainWithTheSameAccount() {
        val c = link()
        c.onState(state("s_1"))
        c.signInAgain("claude")
        assertEquals("checking", c.state.value?.job?.step)
        assertEquals(SetupDoBody("s_1", "link", "claude", again = true), asked(0))
    }

    @Test fun cancelStopsOnlyTheOneThatIsMeant() {
        val c = link()
        c.onState(state("s_1").copy(job = SetupJob("opencode", "testing")))
        c.cancel("kimi") // an older computer would stop OpenCode
        assertEquals(0, sent.size)
        assertEquals("opencode", c.state.value?.ahead("kimi")?.vendor)
        c.cancel("opencode")
        assertEquals(SetupDoBody("s_1", "cancel", "opencode"), asked(0))
    }

    @Test fun linksSideBySideWhereTheComputerCan() {
        val c = link()
        val other = SetupJob("opencode", "testing")
        c.onState(state("s_1").copy(job = other, jobs = listOf(other)))
        assertNull(c.state.value?.ahead("kimi"))
        c.link("kimi")
        assertEquals(listOf(other, SetupJob("kimi", "checking")), c.state.value?.jobs)
        c.unlink("kimi")
        assertEquals(listOf(other), c.state.value?.jobs)
    }

    @Test fun opensOnlyASecurePageForTheComputersScreen() {
        fun url(u: String?) = screenUrl(state("s").copy(screen = u))
        assertEquals("https://box.example:15446/", url("https://box.example:15446/"))
        for (bad in listOf("http://box.example/", "javascript:alert(1)", "https://", "not a page", null)) assertNull(bad, url(bad))
        assertNull(screenUrl(null))
    }

    @Test fun anAnsweredRequestIsNotRepeated() {
        val c = link()
        c.onState(state("s_1"))
        c.unlink("claude")
        c.onState(state("s_1"))
        c.onState(state("s_2"))
        assertEquals(1, sent.size)
        assertNull(asked(0).install)
    }

    @Test fun startsWithTheComputerOnlyWhenAsked() {
        val c = link()
        c.onState(state("s_1").copy(startup = SetupStartup(false)))
        assertTrue(c.stopAll().isEmpty())
        c.startWithComputer(true)
        assertEquals(SetupDoBody("s_1", "startup", on = true), asked(0))
        assertEquals(true, c.state.value?.startup?.on)
        // It says what is really set.
        c.onState(state("s_1").copy(startup = SetupStartup(false, "Windows didn't allow it.")))
        assertEquals(false, c.state.value?.startup?.on)
        c.onState(state("s_1").copy(startup = SetupStartup(true)))
        assertEquals(SetupDoBody("s_1", "startup", on = false), Protocol.json.decodeFromJsonElement(SetupDoBody.serializer(), c.stopAll().single()))
    }

    @Test fun keepsTheComputerAwakeOnlyWhenAsked() {
        val c = link()
        c.onState(state("s_1").copy(awake = SetupAwake(false)))
        assertTrue(c.stopAll().isEmpty())
        c.keepAwake(true)
        assertEquals(SetupDoBody("s_1", "awake", on = true), asked(0))
        assertEquals(true, c.state.value?.awake?.on)
        assertEquals(SetupDoBody("s_1", "awake", on = false), Protocol.json.decodeFromJsonElement(SetupDoBody.serializer(), c.stopAll().single()))
        c.onState(state("s_1").copy(awake = SetupAwake(false, "This computer didn't allow it.")))
        assertEquals(false, c.state.value?.awake?.on)
    }

    @Test fun anyPlanStaysThatWayThroughTheInstall() {
        val c = link()
        c.onState(state("s_1").copy(vendors = listOf(SetupVendorInfo("claude", "off"), SetupVendorInfo("chatgpt", "off", anyPlan = true))))
        assertEquals(listOf(false, true), listOf(c.takesAnyPlan("claude"), c.takesAnyPlan("chatgpt")))
        c.link("chatgpt", anyPlan = true)
        c.link("chatgpt", install = true)
        c.link("chatgpt")
        assertEquals(
            listOf(SetupDoBody("s_1", "link", "chatgpt", anyPlan = true), SetupDoBody("s_1", "link", "chatgpt", install = true, anyPlan = true), SetupDoBody("s_1", "link", "chatgpt")),
            List(3) { asked(it) },
        )
    }

    @Test fun theOtherChatsThereGetTheAddressAgainWhenItChanges() {
        val c = link()
        c.onState(state("s_1").copy(reach = SetupReach(false)))
        c.addressReplaced()
        assertEquals(0, sent.size)
        c.reachFromChats(true)
        assertEquals(SetupDoBody("s_1", "reach", on = true), asked(0))
        assertEquals(true, c.state.value?.reach?.on)
        c.onState(state("s_1").copy(reach = SetupReach(true, listOf("Claude Code"), "Codex: couldn't connect")))
        c.addressReplaced()
        assertEquals(SetupDoBody("s_1", "reach", on = true), asked(1))
        c.openPage("chatgpt")
        assertEquals(SetupDoBody("s_1", "page", "chatgpt"), asked(2))
        assertNull(c.state.value?.reach?.note)
        assertEquals(SetupDoBody("s_1", "reach", on = false), Protocol.json.decodeFromJsonElement(SetupDoBody.serializer(), c.stopAll().single()))
    }

    @Test fun oneAgentThereMayMessage() {
        val c = link()
        c.onState(state("s_1").copy(reach = SetupReach(false, tools = listOf(ReachTool("claude", false), ReachTool("hermes", true), ReachTool("grok", true)))))
        c.reachFromChats(true, "claude")
        assertEquals(SetupDoBody("s_1", "reach", "claude", on = true), asked(0))
        assertEquals(listOf(true, true, true), c.state.value?.reach?.tools?.map { it.on })
        c.reachFromChats(false, "hermes")
        assertEquals(true, c.state.value?.reach?.on)
        // Only the ones that have the old address get the new one.
        c.addressReplaced()
        assertEquals(SetupDoBody("s_1", "reach", "claude", on = true), asked(2))
        assertEquals(SetupDoBody("s_1", "reach", "grok", on = true), asked(3))
        assertEquals(4, sent.size)
    }

    @Test fun looksAgainUntilTheComputerIsDone() {
        val c = link()
        c.onState(state("s_1"))
        c.look()
        assertEquals(SetupDoBody("s_1", "look"), asked(0))
        assertEquals(true, c.state.value?.looking)
        c.onState(state("s_1").copy(looking = true))
        assertEquals(true, c.state.value?.looking)
        c.onState(state("s_1"))
        assertNull(c.state.value?.looking)
    }

    @Test fun stopsLookingWhenNothingAnswers() = runBlocking {
        val c = link(waitMs = 50)
        c.onState(state("s_1"))
        c.look()
        withTimeout(5_000) { c.state.first { it?.looking == null } }
        Unit
    }

    @Test fun tellsAnOldComputerFromOneThatIsOff() = runBlocking {
        val off = link(waitMs = 50)
        off.refresh()
        withTimeout(5_000) { off.reach.first { it == ComputerReach.SILENT } }
        val old = link(waitMs = 50)
        old.refresh()
        old.onHeard()
        withTimeout(5_000) { old.reach.first { it == ComputerReach.OLD } }
        old.onState(state("s_1"))
        assertEquals(ComputerReach.READY, old.reach.value)
    }

    @Test fun asksAgainBeforeSayingTheComputerIsSilent() = runBlocking {
        val c = link(waitMs = 600)
        c.refresh()
        withTimeout(5_000) { while (sent.size < 2) kotlinx.coroutines.delay(10) }
        assertEquals(listOf(Types.SETUP_GET, Types.SETUP_GET), sent.map { it.first })
        assertEquals(ComputerReach.WAITING, c.reach.value)
        c.onState(state("s_1"))
        kotlinx.coroutines.delay(500)
        assertEquals(ComputerReach.READY, c.reach.value)
    }

    @Test fun anythingFromTheComputerEndsTheSilence() = runBlocking {
        val c = link(waitMs = 50)
        c.onState(state("s_1"))
        c.refresh()
        withTimeout(5_000) { c.reach.first { it == ComputerReach.SILENT } }
        c.onHeard()
        assertEquals(ComputerReach.READY, c.reach.value)
        // Slow to answer, but known to understand the question.
        c.refresh()
        c.onHeard()
        kotlinx.coroutines.delay(300)
        assertEquals(ComputerReach.READY, c.reach.value)
    }

    @Test fun saysWhoTheComputerIsSignedInAs() {
        fun line(account: String?, plan: String?) = accountLine(SetupStateBody("s", "ok", vendors = listOf(SetupVendorInfo("grok", "unknown", account = account, plan = plan))), "grok")
        assertEquals("me@example.com, Free plan", line("me@example.com", "Free"))
        assertEquals("me@example.com", line("me@example.com", null))
        assertEquals("Team plan", line(null, "Team plan"))
        assertNull(line(null, null))
        assertNull(accountLine(SetupStateBody("s", "ok"), "grok"))
    }

    @Test fun offersCopilotsSettingsOnlyWhenGitHubBlocksTheAccount() {
        // what 0.1.5 sends, and what newer computers send
        for (note in listOf("Copilot failed (exit 1): Error: Access denied by policy settings", "GitHub doesn't let this account use Copilot CLI. Check the plan and Copilot CLI in your Copilot settings: https://github.com/settings/copilot"))
            assertEquals("https://github.com/settings/copilot", blockedPage("copilot", note))
        assertNull(blockedPage("copilot", "The code ran out. Try again for a new one."))
        assertNull(blockedPage("copilot", null))
        assertNull(blockedPage("grok", "Access denied by policy settings"))
    }

    @Test fun opensOnlyTheVendorsOwnSignInPage() {
        assertEquals("https://github.com/login/device", signInUrl("copilot", "https://github.com/login/device"))
        assertEquals("https://accounts.x.ai/d?user_code=A", signInUrl("grok", "https://accounts.x.ai/d?user_code=A"))
        assertEquals("https://cursor.com/api/auth/login?x=1", signInUrl("grok", "https://cursor.com/api/auth/login?x=1"))
        assertNull(signInUrl("copilot", "https://cursor.com/api/auth/login?x=1"))
        for (bad in listOf("http://github.com/login", "https://github.com.evil.io/", "https://github.com@evil.io/", "https://evilgithub.com/", "javascript:alert(1)", "", null))
            assertNull(bad, signInUrl("copilot", bad))
        assertNull(signInUrl("claude", "https://claude.ai/"))
        assertEquals("https://auth.openai.com/codex/device", signInUrl("chatgpt", "https://auth.openai.com/codex/device"))
    }
}
