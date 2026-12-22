package dev.opencoms.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrandsTest {
    @Test
    fun copilotUsesGithubMark() {
        val b = Brands.of("copilot")
        assertEquals("github", assertNotNull(b.mark).id)
        assertEquals("github", Brands.of("copilot", "My Copilot").mark?.id, "a custom name keeps the mark")
    }

    @Test
    fun vendorsWithoutPermissionHaveNoMark() {
        for (k in listOf("claude", "claude-code", "chatgpt", "openai", "codex", "gemini", "openclaw", "hermes", "ms-copilot", "mock", "unknown")) {
            assertNull(Brands.of(k).mark, "$k must not show a vendor mark until its owner allows it")
        }
    }

    @Test
    fun marksAreWellFormed() {
        for ((kind, m) in BrandMarks.byBrand) {
            assertTrue(m.viewBox > 0f, kind)
            assertTrue(m.paths.isNotEmpty(), kind)
            for (p in m.paths) assertTrue(p.d.trimStart().first() in "Mm", "$kind path must start with a moveto")
        }
    }

    @Test
    fun monogramsTellBrandsApart() {
        val shown = listOf("claude", "chatgpt", "codex", "gemini", "grok", "openrouter", "openclaw", "hermes", "computer", "mock")
            .map { Brands.of(it) }.filter { it.mark == null }
        val byText = shown.groupBy { it.badgeText }
        for ((text, brands) in byText) assertEquals(1, brands.map { it.name }.distinct().size, "monogram $text is shared by ${brands.map { it.name }}")
        assertTrue(shown.all { it.badgeText.length in 1..3 })
    }
}
