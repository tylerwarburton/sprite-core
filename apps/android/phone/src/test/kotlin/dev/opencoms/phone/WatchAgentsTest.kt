package dev.opencoms.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class WatchAgentsTest {
    private fun c(id: String) = Hub.Contact(id, id, "kind", "")
    private val all = listOf("grok", "pc:claude-code", "pc:openclaw", "pc:openclaw:ginger", "pc:openclaw:1337").map(::c)

    @Test
    fun `the watch gets OpenClaw's main agent and none of its others`() {
        assertEquals(listOf("grok", "pc:claude-code", "pc:openclaw"), WatchAgents.pick(all).map { it.id })
    }

    @Test
    fun `the watch can be limited to one agent`() {
        assertEquals(listOf("pc:openclaw"), WatchAgents.pick(all, only = "pc:openclaw").map { it.id })
    }

    @Test
    fun `a missing choice never leaves the watch empty`() {
        assertEquals(3, WatchAgents.pick(all, only = "pc:gone").size)
    }
}
