package dev.opencoms.phone

import org.junit.Assert.assertEquals
import org.junit.Test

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
}
