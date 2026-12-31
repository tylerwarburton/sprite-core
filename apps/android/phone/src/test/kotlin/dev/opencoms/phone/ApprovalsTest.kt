package dev.opencoms.phone

import dev.opencoms.protocol.AgentModeInfo
import dev.opencoms.protocol.AgentModes
import dev.opencoms.protocol.AgentTool
import dev.opencoms.protocol.AgentTools
import dev.opencoms.protocol.AgentConnection
import dev.opencoms.protocol.AgentConnections
import dev.opencoms.protocol.ConnectionChange
import dev.opencoms.protocol.NewConnection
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
import org.junit.Assert.assertNull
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
        fun tools(get: Boolean, drop: Boolean) = state().copy(tools = listOf(AgentTools("grok-build", "ready", listOf(AgentTool("db__get", get), AgentTool("db__drop", drop)))))
        a.onState(tools(false, false))
        a.switchTool("grok-build", "db__other", true)
        a.switchTool("chatgpt", "db__get", true)
        a.lookUpTools("chatgpt")
        assertEquals(emptyList<ApprovalsDoBody>(), answers())
        a.lookUpTools("grok-build")
        a.switchTool("grok-build", "db__get", true)
        a.switchTool("grok-build", "db__drop", true)
        assertEquals(
            listOf(
                ApprovalsDoBody("a_1", "tools", agent = "grok-build"),
                ApprovalsDoBody("a_1", "tool", agent = "grok-build", tool = "db__get", to = "on"),
                ApprovalsDoBody("a_1", "tool", agent = "grok-build", tool = "db__drop", to = "on"),
            ),
            answers(),
        )
        // The answer to the first doesn't switch the second back.
        a.onState(tools(true, false))
        assertEquals(mapOf(("grok-build" to "db__drop") to true), a.switching.value)
        withTimeout(5_000) { a.switching.first { it.isEmpty() } }
        asksAgain()
        // The watch neither sees the list nor switches anything.
        assertTrue(Approvals.forWatch(tools(true, true)).tools.isEmpty())
        a.fromWatch(ApprovalsDoBody("a_1", "tool", agent = "grok-build", tool = "db__get", to = "on"))
        assertEquals(3, answers().size)
    }

    @Test fun switchesAWholeServer() = runBlocking {
        val a = link()
        fun db(on: Boolean, servers: Boolean = true) = AgentTools("grok-build", "ready", listOf(AgentTool("db__get", on), AgentTool("db__drop", false)), servers = if (servers) listOf(ToolServer("db", on)) else null)
        a.onState(state().copy(tools = listOf(db(false, servers = false))))
        a.switchTool("grok-build", "db__*", true)
        assertEquals("a computer that can't", emptyList<ApprovalsDoBody>(), answers())
        a.onState(state().copy(tools = listOf(db(false))))
        a.switchTool("grok-build", "app__*", true)
        a.switchTool("grok-build", "db__*", true)
        assertEquals(listOf(ApprovalsDoBody("a_1", "tool", agent = "grok-build", tool = "db__*", to = "on")), answers())
        a.onState(state().copy(tools = listOf(db(false))))
        assertEquals("not yet", mapOf(("grok-build" to "db__*") to true), a.switching.value)
        a.onState(state().copy(tools = listOf(db(true))))
        assertTrue(a.switching.value.isEmpty())
    }

    @Test fun saysWhereSomethingIsOn() {
        fun line(vararg servers: Pair<String, Boolean>, tools: List<AgentTool> = emptyList()) = toolsLine(AgentTools("grok-build", "idle", tools, servers = servers.map { ToolServer(it.first, it.second) }), "Grok")
        assertEquals("All off", line("db" to false))
        assertEquals("On: app, db", line("db" to true, "app" to false, tools = listOf(AgentTool("app__list", true), AgentTool("db__drop", false))))
        assertEquals("On: a, b and 2 more", line("a" to true, "b" to true, "c" to true, "d" to true))
        // One whose tool calls others opens more than its list says.
        assertTrue(passesOn(listOf(AgentTool("home-box__tools_search", false), AgentTool("home-box__tools_call", false))))
        assertFalse(passesOn(listOf(AgentTool("phone__call", false), AgentTool("phone__call_back", false), AgentTool("ci__list_runs", false))))
    }

    @Test fun looksUpWhatAnAgentIsConnectedTo() = runBlocking {
        val a = link()
        val s = state().copy(connections = listOf(AgentConnections("claude-code", "idle")))
        a.onState(s)
        a.lookUpTools("copilot")
        assertEquals(emptyList<ApprovalsDoBody>(), answers())
        a.lookUpTools("claude-code")
        assertEquals(listOf(ApprovalsDoBody("a_1", "tools", agent = "claude-code")), answers())
        assertNull("not for the watch", Approvals.forWatch(s).connections)
    }

    @Test fun changesOnlyWhatTheComputerOffers() = runBlocking {
        val a = link(waitMs = 50)
        val notes = NewConnection("notes", "https://example.com/mcp", "k-1")
        fun says(change: ConnectionChange? = null, add: Boolean = true) = state().copy(connections = listOf(AgentConnections("codex", "ready", listOf(AgentConnection("old", "ok", can = listOf("switch", "remove")), AgentConnection("account", "ok")), add, change)))
        a.onState(says(add = false))
        a.connect("codex", notes); a.connect("copilot", notes); a.switchConnection("codex", "account", false); a.disconnect("codex", "nobody")
        a.onState(says(ConnectionChange("add", "other", "working")))
        a.connect("codex", notes)
        assertEquals(emptyList<ApprovalsDoBody>(), answers())
        a.onState(says())
        a.connect("codex", notes); a.disconnect("codex", "old")
        assertEquals("one after the other", listOf(ApprovalsDoBody("a_1", "add", agent = "codex", server = notes)), answers())
        a.onState(says())
        assertEquals("not yet", setOf("codex"), a.changing.value.keys)
        a.onState(says(ConnectionChange("add", "notes", "done")))
        assertTrue(a.changing.value.isEmpty())
        a.switchConnection("codex", "old", false)
        assertEquals(ApprovalsDoBody("a_1", "switch", agent = "codex", to = "off", server = NewConnection("old")), answers().last())
        asksAgain()
        assertTrue("no answer came", a.changing.value.isEmpty())
    }

    @Test fun takesWhatWasTypedOnlyWhenItCanBeRight() {
        assertEquals(NewConnection("notes", "https://example.com/mcp", "k-1"), newConnection("notes", " example.com/mcp ", "Bearer k-1", ""))
        assertEquals(NewConnection("notes", "http://127.0.0.1:9/mcp"), newConnection("notes", "http://127.0.0.1:9/mcp", "", "X-Key"))
        assertEquals(NewConnection("notes", "https://example.com", "Bearer k", "X-Key"), newConnection("notes", "https://example.com", "Bearer k", "X-Key"))
        for ((n, u, k) in listOf(Triple("my notes", "example.com", ""), Triple("", "example.com", ""), Triple("notes", "", ""), Triple("notes", "file:///etc", ""), Triple("notes", "npx some thing", ""), Triple("notes", "example.com", "a\nb"))) assertNull("$n $u", newConnection(n, u, k, ""))
        assertNull(newConnection("notes", "example.com", "k", "X: y"))
    }

    @Test fun warnsWhenAKeyTravelsInTheOpen() {
        fun open(url: String, key: String? = "k") = inTheOpen(NewConnection("notes", url, key))
        for (u in listOf("http://example.com", "HTTP://example.com:80/mcp", "http://8.8.8.8/mcp", "http://172.32.0.1", "http://100.128.0.1", "http://10.example.com", "http://[2001:db8::1]:9/mcp")) assertTrue(u, open(u))
        for (u in listOf("https://example.com", "http://localhost:9/mcp", "http://127.0.0.1:9", "http://10.0.0.5/mcp", "http://192.168.1.5", "http://172.16.0.1", "http://100.64.0.1:9", "http://home-box:9", "http://home-box.local/mcp", "http://[::1]:9/mcp", "http://[fd00::1]/")) assertFalse(u, open(u))
        assertFalse(open("http://example.com/mcp", key = null))
        assertTrue("a key in the address", open("http://example.com/mcp?k=1", key = null))
    }

    @Test fun saysHowAChangeWent() {
        fun line(action: String, state: String, why: String? = null) = changeLine(ConnectionChange(action, "notes", state, why), "ChatGPT")
        assertEquals("Adding notes…", line("add", "working"))
        assertNull(line("add", "done"))
        assertEquals("ChatGPT already has one called notes", line("add", "failed", "exists"))
        assertEquals("That address can't be used", line("add", "failed", "address"))
        assertEquals("ChatGPT didn't accept it", line("add", "failed", "agent"))
        assertEquals("ChatGPT couldn't change notes", line("remove", "failed", "agent"))
        assertEquals("Added. Turn it on under Connected tools.", addedLine("grok-build", "Grok", true))
        assertEquals("Added", addedLine("codex", "ChatGPT", false))
    }

    @Test fun saysWhatIsConnectedAndWhenItAsks() {
        fun line(state: String, vararg status: String) = connectionsLine(AgentConnections("claude-code", state, status.map { AgentConnection("notes", it) }))
        assertEquals("0 connected", line("ready"))
        assertEquals("1 connected, 1 set up, 3 not working", line("ready", "ok", "set", "off", "failed", "signin", "name"))
        assertEquals("1 not working", line("ready", "failed"))
        assertEquals("It can't say what it's connected to", line("unknown"))
        assertEquals("Connected, 1 tool", connectionLine(AgentConnection("notes", "ok", 1), "Claude"))
        assertEquals("Connected", connectionLine(AgentConnection("notes", "ok"), "Claude"))
        assertEquals("Set up", connectionLine(AgentConnection("notes", "one it doesn't know yet"), "Claude"))

        fun mode(m: String, agent: String = "claude-code", cantAsk: Boolean = false) = AgentModeInfo(agent, m, listOf(m), cantAsk)
        assertEquals("Claude uses these without asking you", usesLine(mode("full"), "Claude"))
        assertEquals("What would need your OK is refused", usesLine(mode("ask", "codex", cantAsk = true), "ChatGPT"))
        assertEquals("OpenClaw's own settings decide when it asks you", usesLine(null, "OpenClaw"))
        assertFalse(runsCommands(mode("ask")))
        for (m in listOf(mode("auto"), mode("full"), mode("full", "codex", cantAsk = true), mode("ask", "hermes"), null)) assertTrue(runsCommands(m))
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
