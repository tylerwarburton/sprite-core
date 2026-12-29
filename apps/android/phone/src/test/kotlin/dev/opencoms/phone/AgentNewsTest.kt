package dev.opencoms.phone

import dev.opencoms.phone.AgentChange.CONNECTED
import dev.opencoms.phone.AgentChange.ENDING
import dev.opencoms.phone.AgentChange.FOUND
import dev.opencoms.phone.AgentChange.LOST
import dev.opencoms.protocol.AgentPlace
import dev.opencoms.protocol.SetupJob
import dev.opencoms.protocol.SetupStateBody
import dev.opencoms.protocol.SetupVendorInfo
import dev.opencoms.protocol.SignInInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AgentNewsTest {
    private var saved: String? = null
    private val news = AgentNews { saved = it }
    private fun hear(vararg v: Pair<String, String>, job: SetupJob? = null, looking: Boolean? = null) =
        news.onState(SetupStateBody("s", "ok", computer = "DESKTOP-1", vendors = v.map { SetupVendorInfo(it.first, it.second) }, job = job, looking = looking))

    @Test fun theFirstAnswerIsNoNews() {
        hear("claude" to "linked", "grok" to "unknown", "kimi" to "not_installed")
        assertEquals(emptyMap<String, AgentChange>(), news.news.value)
    }

    @Test fun saysWhenOneCameLater() {
        hear("grok" to "not_installed")
        hear("grok" to "unknown", looking = true)
        assertEquals(emptyMap<String, AgentChange>(), news.news.value) // not done looking
        hear("grok" to "unknown")
        assertEquals(mapOf("grok" to FOUND), news.news.value)
        // Adding it here answers that, and is no news by itself.
        hear("grok" to "unknown", job = SetupJob("grok", "testing"))
        hear("grok" to "linked", job = SetupJob("grok", "done"))
        assertEquals(emptyMap<String, AgentChange>(), news.news.value)
    }

    @Test fun saysWhenOneIsLostAndWhenItIsBack() {
        hear("claude" to "linked", "grok" to "linked")
        hear("claude" to "off", "grok" to "unknown") // grok: nobody could tell just now
        assertEquals(mapOf("claude" to LOST), news.news.value)
        hear("claude" to "off", "grok" to "linked")
        assertEquals(mapOf("claude" to LOST), news.news.value)
        hear("claude" to "linked", "grok" to "linked")
        assertEquals(mapOf("claude" to CONNECTED), news.news.value)
        news.dismiss(listOf("claude"))
        hear("claude" to "linked", "grok" to "linked")
        assertEquals(emptyMap<String, AgentChange>(), news.news.value)
    }

    @Test fun oneUnlinkedHereIsNotLost() {
        hear("grok" to "linked")
        news.unlinked("grok")
        hear("grok" to "off")
        assertEquals(emptyMap<String, AgentChange>(), news.news.value)
    }

    @Test fun aLocalAgentCanBeLinkedAndSilent() {
        fun ollama(detail: String) = SetupStateBody("s", "ok", computer = "DESKTOP-1", vendors = listOf(SetupVendorInfo("ollama", "linked", detail, runs = AgentPlace("elsewhere", "home-server"))))
        val off = ollama("Ollama isn't running on this computer. Open Ollama.")
        news.onState(ollama("running on this computer"))
        news.onState(off)
        assertEquals(mapOf("ollama" to LOST), news.news.value)
        assertEquals("Not answering on home-server", AgentNews.lost(Vendors.byId("ollama")!!, off))
        assertNotNull(AgentNews.silent(off.vendors[0], "DESKTOP-1"))
        assertNull(AgentNews.silent(ollama("running on this computer").vendors[0], null))
        news.onState(ollama("running on this computer"))
        assertEquals(mapOf("ollama" to CONNECTED), news.news.value)
    }

    @Test fun startingALocalAgentAgainIsNoNews() {
        hear("ollama" to "not_installed")
        hear("ollama" to "off")
        assertEquals(mapOf("ollama" to FOUND), news.news.value)
        hear("ollama" to "not_installed")
        hear("ollama" to "off")
        assertEquals(emptyMap<String, AgentChange>(), news.news.value)
    }

    @Test fun remembersWhileTheAppIsClosed() {
        hear("claude" to "linked", "grok" to "not_installed")
        hear("claude" to "not_installed", "grok" to "not_installed")
        val later = AgentNews(saved)
        assertEquals(mapOf("claude" to LOST), later.news.value)
        later.onState(SetupStateBody("s", "ok", vendors = listOf(SetupVendorInfo("claude", "not_installed"), SetupVendorInfo("grok", "unknown"))))
        assertEquals(mapOf("claude" to LOST, "grok" to FOUND), later.news.value)
        later.clear()
        assertEquals(emptyMap<String, AgentChange>(), later.news.value)
        assertEquals(emptyMap<String, AgentChange>(), AgentNews("not json").news.value)
    }

    @Test fun saysOnceThatASignInEndsSoon() {
        fun claude(state: String, signIn: SignInInfo?) = news.onState(SetupStateBody("s", "ok", vendors = listOf(SetupVendorInfo("claude", state, signIn = signIn))))
        claude("linked", SignInInfo("ok", 9_000))
        assertEquals(emptyMap<String, AgentChange>(), news.news.value)
        claude("linked", SignInInfo(SignInInfo.ENDING, 9_000))
        claude("linked", SignInInfo(SignInInfo.ENDING, 9_000))
        assertEquals(mapOf("claude" to ENDING), news.news.value)
        news.dismiss(listOf("claude"))
        claude("linked", SignInInfo(SignInInfo.ENDING, 9_000))
        assertEquals(emptyMap<String, AgentChange>(), news.news.value)
        // The next sign-in has its own end.
        claude("linked", SignInInfo("ok", 99_000))
        claude("linked", SignInInfo(SignInInfo.ENDING, 99_000))
        assertEquals(mapOf("claude" to ENDING), news.news.value)
        claude("linked", SignInInfo("ok", 999_000))
        assertEquals(emptyMap<String, AgentChange>(), news.news.value)
        claude("off", SignInInfo(SignInInfo.ENDED))
        assertEquals(mapOf("claude" to LOST), news.news.value)
    }

    @Test fun wordsForWhereItWent() {
        fun lost(state: String) = AgentNews.lost(Vendors.byId("grok")!!, SetupStateBody("s", "ok", computer = "DESKTOP-1", vendors = listOf(SetupVendorInfo("grok", state))))
        assertEquals("Signed out on DESKTOP-1", lost("off"))
        assertEquals("Removed from DESKTOP-1", lost("not_installed"))
        assertEquals("Grok and Kimi Code", names(listOf("grok", "kimi").map { Vendors.byId(it)!! }))
    }
}
