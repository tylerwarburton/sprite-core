package dev.opencoms.protocol

import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrandsTest {
    @Test
    fun everyConnectableAiShowsItsOfficialMark() {
        val expected = mapOf(
            "claude" to "claude", "claude-code" to "claude", "chatgpt" to "chatgpt", "openai" to "chatgpt",
            "codex" to "codex", "gemini" to "gemini", "google" to "gemini", "grok" to "grok", "xai" to "grok",
            "openrouter" to "openrouter", "openclaw" to "openclaw", "hermes" to "hermes", "copilot" to "github", "elevenlabs" to "elevenlabs",
            "copilots" to "microsoft-copilot", "microsoft365" to "microsoft-copilot", "ms-copilot" to "microsoft-copilot", "copilot-studio" to "copilot-studio",
            "opencode" to "opencode", "kimi" to "kimi", "ollama" to "ollama", "lmstudio" to "lmstudio",
        )
        for ((kind, mark) in expected) assertEquals(mark, assertNotNull(Brands.of(kind).mark, kind).id, kind)
        assertEquals("claude", Brands.of("claude", "Work Claude").mark?.id, "a custom name keeps the mark")
    }

    @Test
    fun storePicturesCanLeaveTheMarksOut() {
        Brands.lettersOnly = true
        try {
            assertNull(Brands.of("claude").mark)
            assertEquals("GPT", Brands.of("chatgpt").badgeText)
        } finally {
            Brands.lettersOnly = false
        }
        assertNotNull(Brands.of("claude").mark)
    }

    @Test
    fun noMarkWithoutAVendor() {
        for (k in listOf("computer", "mock", "unknown", null)) assertNull(Brands.of(k).mark, "$k")
    }

    @Test
    fun onlyPublishedRulesCountAsCleared() {
        val cleared = BrandMarks.byBrand.values.filter { it.cleared }.map { it.id }.toSet()
        assertEquals(setOf("openrouter", "lmstudio"), cleared)
    }

    /** Two agents with the same logo, or one maker's logo in two colours, need a word to tell them apart. */
    @Test
    fun aTagTellsSharedLogosApart() {
        assertEquals("Copilot", Brands.of("copilot", "GitHub Copilot").shownTag)
        assertEquals("Codex", Brands.of("codex").shownTag)
        assertEquals("365", Brands.of("microsoft365").shownTag)
        for (k in listOf("claude", "chatgpt", "copilots", "copilot-studio", "kimi")) assertNull(Brands.of(k).shownTag, k)
        Brands.lettersOnly = true
        try { assertNull(Brands.of("copilot").shownTag) } finally { Brands.lettersOnly = false }
    }

    /** 4.5:1 is what text needs to be read by almost everyone (WCAG). */
    private fun contrast(a: Long, b: Long): Double {
        fun light(c: Long): Double {
            val (r, g, b) = listOf(16, 8, 0).map { shift ->
                val v = (c shr shift and 0xFF) / 255.0
                if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * r + 0.7152 * g + 0.0722 * b
        }
        return (maxOf(light(a), light(b)) + 0.05) / (minOf(light(a), light(b)) + 0.05)
    }

    /** Buttons and values in chats and on the screens agents build: dark words on the colour, and the colour on the dark card. */
    @Test
    fun everyAccentCanBeReadInTheApps() {
        for (kind in BrandMarks.byBrand.keys + listOf("hermes", "ollama", "lmstudio", "opencode", "kimi", "someone")) {
            val accent = Brands.of(kind).accent
            for ((what, other) in listOf("button" to 0xFF0E1116, "value" to 0xFF181D25)) {
                val c = contrast(accent, other)
                assertTrue(c >= 4.5, "$what of $kind: $c")
            }
        }
    }

    @Test
    fun everyCardInAnAisOwnColoursCanBeRead() {
        for (kind in BrandMarks.byBrand.keys + "someone") {
            val look = Brands.of(kind).look
            for ((what, pair) in listOf("text" to (look.ink to look.back), "small text" to (look.muted to look.back), "button" to (look.onAccent to look.accent))) {
                val c = contrast(pair.first, pair.second)
                assertTrue(c >= 4.5, "$what of $kind: $c")
            }
        }
    }

    @Test
    fun monogramsTellBrandsApart() {
        val shown = listOf("claude", "chatgpt", "codex", "gemini", "grok", "openrouter", "openclaw", "hermes", "copilots", "microsoft365", "copilot-studio", "ms-copilot", "opencode", "kimi", "ollama", "lmstudio", "elevenlabs", "computer", "mock")
            .map { Brands.of(it) }
        val byText = shown.groupBy { it.badgeText }
        for ((text, brands) in byText) assertEquals(1, brands.map { it.name }.distinct().size, "monogram $text is shared by ${brands.map { it.name }}")
        assertTrue(shown.all { it.badgeText.length in 1..3 })
    }
}
