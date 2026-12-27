package dev.opencoms.protocol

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
        for (k in listOf("ms-copilot", "microsoft365", "copilots", "copilot-studio", "opencode", "kimi", "ollama", "lmstudio", "computer", "mock", "unknown", null)) assertNull(Brands.of(k).mark, "$k")
    }

    @Test
    fun onlyPublishedRulesCountAsCleared() {
        val cleared = BrandMarks.byBrand.values.filter { it.cleared }.map { it.id }.toSet()
        assertEquals(setOf("openrouter"), cleared)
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
