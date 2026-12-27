package dev.opencoms.phone

import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.AgentModel
import dev.opencoms.protocol.AgentModels
import dev.opencoms.protocol.AgentPlace
import dev.opencoms.protocol.SetupStateBody
import dev.opencoms.protocol.SetupVendorInfo
import dev.opencoms.protocol.UsageLimit
import dev.opencoms.protocol.VendorUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class ConnectionDetailsTest {
    private val now = Instant.parse("2026-12-22T15:00:00Z").toEpochMilli()
    private val hour = 3_600_000L
    private fun plan(id: String) = AgentInfo("$id-agent", id, id, id, true, id, "subscription")
    private fun all(
        keys: List<Connection> = emptyList(), checks: Map<String, KeyCheck> = emptyMap(), agents: List<AgentInfo> = emptyList(),
        relay: RelayState = RelayState.ONLINE, reach: ComputerReach = ComputerReach.READY, setup: SetupStateBody? = null,
        models: List<AgentModels> = emptyList(),
    ) = ConnectionDetails.all(keys, checks, agents, relay, reach, setup, models, now, ZoneOffset.UTC)

    @Test fun saysWhereEachAiRuns() {
        val setup = SetupStateBody("s", "ok", computer = "DESKTOP-1", vendors = listOf(SetupVendorInfo("claude", "linked", "signed in with your Claude account (max)"), SetupVendorInfo("grok", "off")))
        val list = all(
            listOf(Connection("openrouter", "k", "openrouter/auto")), mapOf("openrouter" to KeyCheck()),
            listOf(plan("claude"), plan("grok"), AgentInfo("echo", "Echo", "mock", "agent", true)), setup = setup,
        )
        assertEquals(listOf("OpenRouter" to "This phone", "Claude" to "DESKTOP-1"), list.map { it.name to it.where })
        assertEquals("Signed in with your Claude account (max)", list[1].signIn)
        assertEquals("openrouter/auto", list[0].model)
    }

    @Test fun oneBlockForAllOfOpenClaw() {
        val claws = listOf(AgentInfo("openclaw:mail", "Mail", "openclaw", "openclaw", true, "openclaw", "local"), AgentInfo("openclaw", "Scout", "openclaw", "openclaw", true, "openclaw", "local", primary = true))
        val models = listOf(AgentModels("openclaw", models = listOf(AgentModel("a/big", "big", isDefault = true))))
        val d = all(agents = claws, models = models).single()
        assertEquals("OpenClaw", d.name)
        assertEquals(listOf("Scout" to "big", "Mail" to null), d.agents)
        assertNull(d.model)
        val one = all(agents = claws.drop(1), models = models).single()
        assertEquals("big", one.model)
        assertEquals(emptyList<Pair<String, String?>>(), one.agents)
    }

    @Test fun saysWhenALocalAgentIsntRunning() {
        fun ollama(detail: String) = all(
            agents = listOf(AgentInfo("ollama", "Ollama", "ollama", "agent", true, "ollama", "local")),
            setup = SetupStateBody("s", "ok", vendors = listOf(SetupVendorInfo("ollama", "linked", detail))),
        ).single()
        assertEquals(Health.GOOD to "Ready", ollama("running on this computer").let { it.health to it.status })
        assertEquals(Health.BAD to "Ollama isn't running on your computer.", ollama("Ollama isn't running on this computer. Open Ollama.").let { it.health to it.status })
    }

    @Test fun saysWhereALocalAgentReallyRuns() {
        fun ollama(runs: AgentPlace?) = all(
            agents = listOf(AgentInfo("ollama", "Ollama", "ollama", "agent", true, "ollama", "local")),
            setup = SetupStateBody("s", "ok", computer = "DESKTOP-1", vendors = listOf(SetupVendorInfo("ollama", "linked", runs = runs))),
        ).single().let { it.runsOn to it.where }
        assertEquals("DESKTOP-1" to "DESKTOP-1", ollama(AgentPlace("here")))
        assertEquals("home-server" to "DESKTOP-1", ollama(AgentPlace("elsewhere", "home-server")))
        assertEquals("Another computer" to "DESKTOP-1", ollama(AgentPlace("elsewhere")))
        assertEquals(null to "DESKTOP-1", ollama(null))
    }

    @Test fun placesInWords() {
        val away = AgentPlace("elsewhere", "home-server")
        assertEquals("Runs on D", Places.line(AgentPlace("here"), "D"))
        assertEquals("Runs on home-server, through D", Places.line(away, "D"))
        assertEquals("Runs on another computer, through D", Places.line(AgentPlace("elsewhere"), "D"))
        assertEquals("Through D.\nWhere it runs isn't known.", Places.line(null, "D"))
        assertEquals("Found on D", Places.found("off", AgentPlace("here"), "D"))
        assertEquals("Found on home-server", Places.found("off", away, "D"))
        assertEquals("Found through D", Places.found("off", null, "D"))
        assertEquals("Not found on D", Places.found("not_installed", null, "D"))
        assertEquals("Not answering on home-server", Places.found("not_installed", away, "D"))
        assertNull(Places.found(null, null, "D"))
    }

    @Test fun neverMakesUpUsage() {
        val d = all(agents = listOf(plan("claude"), plan("chatgpt"), plan("grok"), plan("copilot")))
        assertEquals(4, d.size)
        d.forEach { assertEquals(emptyList<UsageRow>(), it.usage); assert(it.usageNote != null) }
    }

    @Test fun showsWhatTheVendorReported() {
        fun row(l: UsageLimit) = ConnectionDetails.row(l, now, ZoneOffset.UTC)
        assertEquals(UsageRow("5-hour limit", "82% used", 0.815f, "Resets at 5:00 PM"), row(UsageLimit("5-hour limit", "near", 81.5, resetsAt = now + 2 * hour)))
        assertEquals("Resets at 17:00", ConnectionDetails.row(UsageLimit("5-hour limit", resetsAt = now + 2 * hour), now, ZoneOffset.UTC, clock24 = true).hint)
        assertEquals("Resets Thursday at 15:00", ConnectionDetails.row(UsageLimit("Weekly limit", resetsAt = now + 48 * hour), now, ZoneOffset.UTC, clock24 = true).hint)
        assertEquals(UsageRow("Weekly limit", "Within the limit", null, "Resets Thursday at 3:00 PM"), row(UsageLimit("Weekly limit", "ok", resetsAt = now + 48 * hour)))
        assertEquals(UsageRow("Premium requests", "42 of 300", 0.14f, "Resets Jan 1"), row(UsageLimit("Premium requests", null, 14.0, 42.0, 300.0, now + 10 * 24 * hour)))
        val s = SetupStateBody("s", "ok", vendors = listOf(SetupVendorInfo("copilot", "linked", usage = VendorUsage(now, listOf(UsageLimit("Premium requests", used = 3.0, total = 50.0))))))
        val d = all(agents = listOf(plan("copilot")), setup = s).single()
        assertEquals("3 of 50", d.usage.single().value)
        assertNull(d.usageNote)
    }

    @Test fun saysWhenSomethingIsWrong() {
        assertEquals(Health.BAD, all(agents = listOf(plan("claude")), reach = ComputerReach.SILENT).single().health)
        assertEquals(Health.BAD, all(agents = listOf(plan("claude")), relay = RelayState.OFFLINE).single().health)
        assertEquals(emptyList<ConnectionDetail>(), all(agents = listOf(plan("claude")), relay = RelayState.UNPAIRED))
        val key = listOf(Connection("claude", "k"))
        assertEquals("Checking…", all(key).single().status)
        assertEquals("That key was rejected.", all(key, mapOf("claude" to KeyCheck("That key was rejected."))).single().status)
    }

    @Test fun readsOpenRoutersOwnNumbers() {
        val body = """{"data":{"label":"x","limit":100,"limit_remaining":74.5,"limit_reset":"monthly","usage":25.5,"usage_daily":0.004,"usage_monthly":25.5,"free_model_daily_requests":{"used":12,"limit":50,"remaining":38}}}"""
        assertEquals(
            listOf(
                UsageRow("Key limit", "$25.50 of $100.00", 0.255f, "Resets monthly"), UsageRow("Today", "under $0.01"),
                UsageRow("This month", "$25.50"), UsageRow("Free-model messages today", "12 of 50", 0.24f),
            ),
            ConnectionDetails.openRouterUsage(body),
        )
        assertEquals(listOf("Today"), ConnectionDetails.openRouterUsage("""{"data":{"limit":null,"limit_remaining":null,"usage_daily":0}}""").map { it.label })
        assertEquals(emptyList<UsageRow>(), ConnectionDetails.openRouterUsage("[]"))
    }
}
