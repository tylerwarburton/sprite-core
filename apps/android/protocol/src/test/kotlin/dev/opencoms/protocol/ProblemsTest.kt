package dev.opencoms.protocol

import dev.opencoms.protocol.Problems.Way
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProblemsTest {
    private fun title(raw: String, vendor: String = "claude", name: String = "Claude", way: Way = Way.PLAN) = Problems.of(vendor, name, raw, way).title

    /** What Tyler's watch showed on Dec 24, from a computer on 0.1.6. */
    private val grok = "Grok failed (exit 1): Hooks loaded with 6 errors. See /hooks or grok inspect.\nError: You've hit your usage limit: Premium gives you more Agent usage, plus Grok Bot, Grok, and X."

    @Test fun grokRefusal() {
        val p = Problems.of("grok", "Grok", grok)
        assertEquals("Grok says you've hit your usage limit.", p.title)
        assertContains(p.steps[0], "account that has your plan")
        assertEquals("You've hit your usage limit: Premium gives you more Agent usage, plus Grok Bot, Grok, and X.", Problems.tidy(grok))
        // newer computers send it without the lines before it
        assertEquals(p, Problems.of("grok", "Grok", "Grok says: You've hit your usage limit: Premium gives you more Agent usage"))
    }

    @Test fun causes() {
        assertEquals("Claude says you've hit your usage limit.", title("Claude Code failed: You've hit your limit · resets 3pm (America/New_York)"))
        assertEquals("Claude isn't signed in any more.", title("Claude Code failed: Not logged in · Please run /login"))
        assertEquals("Claude isn't signed in any more.", title("Claude Code failed: Failed to authenticate. API Error: 401 {\"type\":\"error\""))
        assertEquals("Claude is having trouble right now.", title("Claude Code failed: API Error: 529 {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\"}}"))
        assertEquals("Claude took too long.", title("Claude Code took longer than 60 minutes"))
        assertEquals("Claude's app is missing on your computer.", title("spawn claude ENOENT"))
        assertEquals("Claude isn't linked on your computer.", title("agent \"claude-code\" isn't set up on this bridge"))
        assertEquals("Claude can't take that.", title("Claude can't take that."))
        assertEquals("ChatGPT's limit for OpenComs is used up.", title("You've hit your ChatGPT plan's limit for OpenComs. Raise it in ChatGPT Settings > Usage, or wait for it to reset.", "chatgpt", "ChatGPT"))
        assertEquals("ChatGPT isn't signed in any more.", title("ChatGPT link expired (invalid_grant). Link ChatGPT again in the phone app.", "chatgpt", "ChatGPT"))
        assertEquals("ChatGPT is getting too many messages.", title("ChatGPT returned 429: {\"error\":{\"message\":\"Rate limit reached\"}}", "chatgpt", "ChatGPT"))
        assertEquals("Your computer can't reach OpenClaw.", title("fetch failed", "openclaw", "OpenClaw", Way.ON_COMPUTER))
        assertEquals("OpenRouter didn't accept the key.", title("OpenRouter returned 401: No auth credentials found", "openrouter", "OpenRouter", Way.ON_COMPUTER))
        assertEquals("Your Claude account is out of credit.", title("Claude returned 400: Your credit balance is too low to access the Anthropic API.", way = Way.KEY_ON_PHONE))
        assertEquals("Your phone can't reach Claude.", title("UnknownHostException: Unable to resolve host \"api.anthropic.com\"", way = Way.KEY_ON_PHONE))
        assertEquals("Claude can't use the chosen model.", title("Claude returned 404: model: claude-old-1 not found", way = Way.KEY_ON_PHONE))
    }

    @Test fun resetTimeIsKept() =
        assertContains(Problems.of("claude", "Claude", "You've hit your limit · resets 3pm (America/New_York)").steps[0], "resets (3pm")

    @Test fun copilotHasItsPage() {
        for (raw in listOf("Copilot failed (exit 1): Error: Access denied by policy settings", "GitHub doesn't let this account use Copilot CLI. Check the plan and Copilot CLI in your Copilot settings: https://github.com/settings/copilot")) {
            val p = Problems.of("copilot", "Copilot", raw)
            assertEquals("https://github.com/settings/copilot", p.page?.url)
            assertContains(p.reply().text, "[Open Copilot settings](https://github.com/settings/copilot)")
        }
    }

    @Test fun unknownStaysHonest() {
        val p = Problems.of("claude", "Claude", "Claude Code failed: something nobody has seen")
        assertFalse(p.known)
        assertEquals("Claude couldn't answer.", p.title)
        // numbers alone are not a status
        assertFalse(Problems.of("claude", "Claude", "Claude Code failed: read 401 files and 500 lines").known)
    }

    @Test fun replyReadsAndSounds() {
        val r = Problems.of("grok", "Grok", grok).reply("q1")
        assertEquals("q1", r.replyTo)
        assertEquals("Grok says you've hit your usage limit.", r.summary)
        assertTrue(r.text.startsWith("**Grok says you've hit your usage limit.**\n\n1. Check"))
        // the watch says all of it, so it needs no "More"
        assertFalse(r.short().hasMore)
        assertFalse("exit" in r.text || "Hooks" in r.text)
    }

    @Test fun tidyFindsTheReason() {
        assertEquals("Rate limit reached", Problems.tidy("ChatGPT returned 429: {\"error\":{\"message\":\"Rate limit reached\",\"type\":\"x\"}}"))
        assertEquals("The \"big\" one was cut", Problems.tidy("ChatGPT returned 400: {\"error\":{\"message\":\"The \\\"big\\\" one was cut"))
        assertEquals("Boom", Problems.tidy("Grok failed (exit 1): \u001b[31mBoom\u001b[0m"))
    }

    @Test fun voices() {
        assertContains(Problems.voice("error 401"), "key was refused")
        assertContains(Problems.voice("429: slow down"), "Wait a minute")
        assertContains(Problems.voice("OpenAI speech: 503"), "having trouble")
        assertContains(Problems.voice("closed with 1006"), "phone's internet")
        assertContains(Problems.voice(null), "phone's internet")
        assertEquals("This key needs access to Voices.", Problems.voice("This key needs access to Voices."))
    }
}
