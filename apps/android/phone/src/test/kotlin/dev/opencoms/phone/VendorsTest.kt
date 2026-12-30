package dev.opencoms.phone

import dev.opencoms.protocol.Brands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VendorsTest {
    /** docs/subscriptions.md is where these are checked. */
    @Test fun saysHowEachAiConnects() {
        assertEquals(
            mapOf(
                "claude" to listOf(Way.PLAN, Way.KEY),
                "chatgpt" to listOf(Way.PLAN, Way.KEY),
                "gemini" to listOf(Way.PLAN, Way.FREE_KEY),
                "grok" to listOf(Way.PLAN, Way.KEY),
                "copilot" to listOf(Way.PLAN),
                "opencode" to listOf(Way.PLAN),
                "kimi" to listOf(Way.PLAN),
                "microsoft365" to listOf(Way.PLAN),
                "copilot-studio" to listOf(Way.PLAN),
                "openrouter" to listOf(Way.KEY),
                "openclaw" to listOf(Way.COMPUTER),
                "hermes" to listOf(Way.COMPUTER),
                "ollama" to listOf(Way.COMPUTER),
                "lmstudio" to listOf(Way.COMPUTER),
            ),
            Vendors.all.associate { it.id to it.ways },
        )
    }

    /** One Copilot to tap, and the separate products behind it. */
    @Test fun copilotIsOneChoice() {
        assertEquals(listOf("claude", "chatgpt", "gemini", "grok", "copilots", "opencode", "kimi", "openrouter", "openclaw", "hermes", "ollama", "lmstudio"), Vendors.choices.map { it.id })
        for (v in Vendors.choices + Vendors.copilots.members) assertNotNull("${v.id} shows letters: add its logo to characters/logos/logos.json", Brands.of(v.id).mark)
        assertEquals(listOf(Way.PLAN), Vendors.copilots.ways)
        assertEquals("copilots", Vendors.familyOf("copilot")?.id)
        assertEquals(null, Vendors.familyOf("claude"))
        for (m in Vendors.copilots.members) assertEquals(m, Vendors.byId(m.id))
    }

    @Test fun knowsTheCompanyBehindAnAgent() {
        assertEquals(
            listOf("claude", "chatgpt", "chatgpt", "gemini", "grok", "copilot", "hermes", null),
            listOf("claude-code", "codex", "openai", "google", "xai", "copilot", "hermes", "computer").map { Vendors.ofKind(it)?.id },
        )
    }

    /** Android hides apps the manifest doesn't name, so the watch's "open the app" button would quietly go missing. */
    @Test fun manifestNamesEveryAiApp() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        for (v in Vendors.all) v.app?.let { assertTrue("${v.name}: add $it to <queries>", "<package android:name=\"$it\" />" in manifest) }
    }

    private fun list(vararg ids: String) = ids.withIndex().joinToString(",", "{\"data\":[", "]}") { (i, id) -> "{\"id\":\"$id\",\"created\":${100 - i}}" }

    @Test fun offersOnlyModelsThatChat() {
        val gpt = DirectBackend.choices(Vendors.chatgpt, list("gpt-5.6-sol", "gpt-5.6-sol-2026-11-02", "gpt-5.6-pro", "gpt-5.6", "gpt-realtime", "gpt-5-mini", "text-embedding-3", "o3"))
        assertEquals(listOf("gpt-5.6-sol", "gpt-5.6", "gpt-5-mini"), gpt.map { it.id })
        assertEquals("gpt-5.6-sol", gpt.single { it.recommended == true }.id)
        val claude = DirectBackend.choices(Vendors.claude, """{"data":[{"id":"claude-opus-5-6","display_name":"Claude Opus 5.6"},{"id":"claude-sonnet-5-6","display_name":"Claude Sonnet 5.6"}]}""")
        assertEquals(listOf("Claude Sonnet 5.6" to true, "Claude Opus 5.6" to null), claude.map { it.name to it.recommended })
        assertTrue(DirectBackend.choices(Vendors.openrouter, list("some/model")).isEmpty())
    }

    /** Each vendor has its own name for it, and a key saved before there was a choice asks as before. */
    @Test fun asksForLessThinking() {
        val said = listOf("user" to "Hi")
        fun ask(v: Vendor, effort: String?) = DirectBackend.request(v, "m", effort, "Be brief", said).toString()
        assertTrue("\"output_config\":{\"effort\":\"low\"}" in ask(Vendors.claude, "low"))
        assertTrue("\"reasoning_effort\":\"low\"" in ask(Vendors.chatgpt, "low"))
        assertTrue("\"max_completion_tokens\"" in ask(Vendors.chatgpt, "low"))
        assertTrue("\"max_tokens\"" in ask(Vendors.grok, "low"))
        assertTrue("\"reasoning\":{\"effort\":\"low\"}" in ask(Vendors.openrouter, "low"))
        for (v in listOf(Vendors.claude, Vendors.chatgpt, Vendors.gemini, Vendors.openrouter)) assertTrue("effort" !in ask(v, null))
        assertEquals(null, ConnectionsCodec.decode("""[{"vendor":"claude","apiKey":"k","model":"m"}]""").single().effort)
        assertTrue(DirectBackend.refusesEffort(400, """{"error":{"message":"This model does not support the effort parameter."}}"""))
        assertTrue(!DirectBackend.refusesEffort(429, """{"error":{"message":"Lower your effort"}}"""))
    }

    @Test fun findsTheWordsAfterTheThinking() {
        assertEquals("Hello.", DirectBackend.answer(Vendors.claude, """{"content":[{"type":"thinking","thinking":""},{"type":"text","text":"Hello."}]}"""))
        assertEquals("Hello.", DirectBackend.answer(Vendors.chatgpt, """{"choices":[{"message":{"content":"Hello."}}]}"""))
        assertEquals(null, DirectBackend.lateError("""{"error":null,"choices":[{"message":{"content":"Hello."}}]}"""))
        assertEquals(502 to "Cut off", DirectBackend.lateError("""{"choices":[{"finish_reason":"error","error":{"code":502,"message":"Cut off"},"message":{"content":"Hel"}}]}"""))
    }

    /** Only these sites may be opened to sign a computer in. */
    @Test fun signInSites() {
        assertEquals(
            mapOf("chatgpt" to listOf("auth.openai.com"), "grok" to listOf("x.ai", "grok.com", "cursor.com"), "copilot" to listOf("github.com"), "kimi" to listOf("kimi.com", "kimi.ai")),
            Vendors.all.filter { it.signInHosts.isNotEmpty() }.associate { it.id to it.signInHosts },
        )
    }
}
