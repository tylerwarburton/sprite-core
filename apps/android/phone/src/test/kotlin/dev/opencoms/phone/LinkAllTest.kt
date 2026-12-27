package dev.opencoms.phone

import dev.opencoms.protocol.AgentModeInfo
import dev.opencoms.protocol.SetupJob
import dev.opencoms.protocol.SetupStateBody
import dev.opencoms.protocol.SetupVendorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkAllTest {
    private fun state(job: SetupJob? = null, vararg vendors: Pair<String, String>) =
        SetupStateBody("s", "ok", "0.2.0", "PC", vendors.map { SetupVendorInfo(it.first, it.second) }, job)

    private fun step(v: Vendor, s: SetupStateBody?, vararg tried: String) = linkStep(v, false, s, tried.toSet())

    @Test fun `a finished job from before doesn't count as this one`() {
        assertEquals(LinkStep.NEXT, step(Vendors.claude, state(SetupJob("claude", "failed"), "claude" to "off")))
        assertEquals(LinkStep.STOPPED, step(Vendors.claude, state(SetupJob("claude", "failed"), "claude" to "off"), "claude"))
    }

    @Test fun `each state asks for the right thing`() {
        assertEquals(LinkStep.WORKING, step(Vendors.claude, state(SetupJob("claude", "testing"), "claude" to "off"), "claude"))
        // linked, but the list of agents isn't here yet
        assertEquals(LinkStep.WORKING, step(Vendors.claude, state(null, "claude" to "linked"), "claude"))
        assertEquals(LinkStep.INSTALL, step(Vendors.grok, state(null, "grok" to "not_installed"), "grok"))
        // OpenComs doesn't install these; their page says what to do
        assertEquals(LinkStep.STOPPED, step(Vendors.openclaw, state(null, "openclaw" to "not_installed"), "openclaw"))
        assertEquals(LinkStep.UPDATE, step(Vendors.kimi, state(null, "claude" to "off")))
        assertEquals(LinkStep.KEY, step(Vendors.openrouter, state()))
    }

    @Test fun `an agent with something to know first waits for a yes`() {
        val s = state(null, "gemini" to "off")
        assertEquals(LinkStep.AGREE, step(Vendors.gemini, s))
        assertNull(nextToLink(listOf(Vendors.gemini to LinkStep.AGREE), s))
        assertEquals(LinkStep.NEXT, linkStep(Vendors.gemini, false, s, emptySet(), setOf("gemini")))
        assertEquals(LinkStep.KEY, step(Vendors.gemini, null))
        assertEquals(LinkStep.UPDATE, step(Vendors.gemini, state(null, "claude" to "off")))
        assertNull(LinkRun().mode)
    }

    @Test fun `only the vendor's own page can be opened from a row`() {
        assertEquals(LinkStep.SIGN_IN, step(Vendors.githubCopilot, state(SetupJob("copilot", "sign_in", url = "https://github.com/login/device"), "copilot" to "off")))
        assertEquals(LinkStep.SIGN_IN_THERE, step(Vendors.githubCopilot, state(SetupJob("copilot", "sign_in", url = "https://evil.example"), "copilot" to "off")))
    }

    @Test fun `without a computer, what has a key can still be connected`() {
        assertEquals(LinkStep.KEY, step(Vendors.claude, null))
        assertEquals(LinkStep.COMPUTER, step(Vendors.ollama, null))
        assertEquals(LinkStep.COMPUTER, step(Vendors.kimi, null))
    }

    @Test fun `a family asks which one, until one of them is on its way`() {
        assertEquals(LinkStep.CHOOSE, step(Vendors.copilots, state(null, "copilot" to "off")))
        assertEquals(LinkStep.WORKING, step(Vendors.copilots, state(SetupJob("copilot", "checking"), "copilot" to "off")))
    }

    @Test fun `one at a time, and those already linked last`() {
        val s = state(null, "claude" to "linked", "chatgpt" to "off")
        val steps = listOf(Vendors.claude to LinkStep.NEXT, Vendors.chatgpt to LinkStep.NEXT)
        assertEquals("chatgpt", nextToLink(steps, s))
        assertNull(nextToLink(steps, s.copy(job = SetupJob("grok", "sign_in"))))
        assertNull(nextToLink(steps, s.copy(control = "rescan")))
    }

    @Test fun `a computer that restarted is asked again`() {
        val run = LinkRun()
        val s = state()
        run.trying(s, "claude")
        assertEquals(setOf("claude"), run.triedOn(s))
        assertEquals(emptySet<String>(), run.triedOn(s.copy(session = "s2")))
    }

    @Test fun `full auto and agents without a choice are left alone`() {
        val all = listOf("ask", "auto", "full")
        val modes = listOf(AgentModeInfo("a", "ask", all), AgentModeInfo("b", "full", all), AgentModeInfo("c", "ask", listOf("ask", "full")), AgentModeInfo("d", "ask", all))
        assertEquals(listOf("a"), askable(modes, setOf("a", "b", "c")).map { it.agent })
    }

    private fun item(id: String, agent: String, fromUser: Boolean, origin: String) = ChatItem(id, agent, fromUser, id, origin)

    @Test fun `the first hello is what the watch said, with that agent's answer`() {
        val typed = item("1", "a", true, "phone")
        val said = item("2", "a", true, "watch")
        val other = item("3", "b", false, "computer")
        val answer = item("4", "a", false, "computer")
        assertEquals(null to null, firstHello(listOf(typed, answer)))
        assertEquals(said to null, firstHello(listOf(typed, said, other)))
        assertEquals(said to answer, firstHello(listOf(typed, said, other, answer)))
    }
}
