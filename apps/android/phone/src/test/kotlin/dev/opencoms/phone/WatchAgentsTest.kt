package dev.opencoms.phone

import dev.opencoms.protocol.AgentInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchAgentsTest {
    private fun agent(id: String, vendor: String, primary: Boolean? = null) =
        AgentInfo(id = id, name = id, kind = vendor, characterId = id, online = true, vendor = vendor, primary = primary)

    private fun contacts(vararg agents: AgentInfo) =
        agents.map { Hub.Contact(it.id, it.name, it.kind, "", WatchAgents.isHelper(it, agents.toList())) }

    private val all = contacts(
        agent("claude-code", "claude"),
        agent("ginger", "openclaw"),
        agent("boss", "openclaw", primary = true),
        agent("1337", "openclaw"),
        agent("openrouter", "openrouter"),
    )

    @Test
    fun `the watch gets a vendor's main agent, none of its others, and every other vendor`() {
        assertEquals(listOf("claude-code", "boss", "openrouter"), WatchAgents.pick(all).map { it.id })
    }

    @Test
    fun `an older computer that marks no main agent still gives the watch only that one`() {
        val old = contacts(agent("claude-code", "claude"), agent("claw", "openclaw"), agent("claw:ginger", "openclaw"), agent("claw:1337", "openclaw"))
        assertEquals(listOf("claude-code", "claw"), WatchAgents.pick(old).map { it.id })
    }

    @Test
    fun `agents stay when the computer marks none as the main one`() {
        assertEquals(2, WatchAgents.pick(contacts(agent("a", "claude"), agent("b", "claude"))).size)
    }

    @Test
    fun `the watch can be limited to one agent`() {
        assertEquals(listOf("boss"), WatchAgents.pick(all, only = "boss").map { it.id })
    }

    @Test
    fun `a missing choice never leaves the watch empty`() {
        assertEquals(3, WatchAgents.pick(all, only = "gone").size)
    }

    @Test
    fun `on the phone the others sit behind their vendor's main agent`() {
        fun c(id: String, kind: String, helper: Boolean = false) = Hub.Contact(id, id, kind, "", helper)
        val groups = pickerGroups(listOf(c("pc:claude", "claude"), c("pc:mail", "openclaw", true), c("pc:scout", "openclaw"), c("grok", "grok"), c("pc:lost", "other", true)))
        assertEquals(listOf(listOf("pc:claude"), listOf("pc:scout", "pc:mail"), listOf("grok"), listOf("pc:lost")), groups.map { g -> g.map { it.id } })
    }

    @Test
    fun `two Copilots share one place, each by its own name`() {
        fun c(id: String, kind: String, name: String) = Hub.Contact(id, name, kind, "")
        val github = c("pc:copilot", "copilot", "GitHub Copilot")
        val work = c("pc:microsoft365", "microsoft365", "Microsoft 365 Copilot")
        val both = pickerGroups(listOf(github, c("pc:claude", "claude", "Claude"), work))
        assertEquals(listOf(listOf("pc:copilot", "pc:microsoft365"), listOf("pc:claude")), both.map { g -> g.map { it.id } })
        assertEquals(listOf("GitHub", "365"), both.first().map { pickerName(it, both.first()) })
        assertEquals("Copilot", pickerName(github, listOf(github)))
    }
}
