package dev.opencoms.phone

import org.junit.Assert.assertEquals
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
                "gemini" to listOf(Way.FREE_KEY),
                "grok" to listOf(Way.PLAN, Way.KEY),
                "copilot" to listOf(Way.PLAN),
                "openrouter" to listOf(Way.KEY),
                "openclaw" to listOf(Way.COMPUTER),
                "computer" to listOf(Way.COMPUTER),
            ),
            Vendors.all.associate { it.id to it.ways },
        )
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
        for (v in Vendors.ais) v.app?.let { assertTrue("${v.name}: add $it to <queries>", "<package android:name=\"$it\" />" in manifest) }
    }

    /** Only these sites may be opened to sign a computer in. */
    @Test fun signInSites() {
        assertEquals(
            mapOf("grok" to listOf("x.ai", "grok.com", "cursor.com"), "copilot" to listOf("github.com")),
            Vendors.ais.filter { it.signInHosts.isNotEmpty() }.associate { it.id to it.signInHosts },
        )
    }
}
