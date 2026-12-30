package dev.opencoms.protocol

import dev.opencoms.protocol.Problems.Way
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProblemsTest {
    private fun title(raw: String, vendor: String = "claude", name: String = "Claude", way: Way = Way.PLAN) = Problems.of(vendor, name, raw, way).title

    /** What a watch showed on Dec 24 2026, from a computer on 0.1.6. */
    private val grok = "Grok failed (exit 1): Hooks loaded with 6 errors. See /hooks or grok inspect.\nError: You've hit your usage limit: Premium gives you more Agent usage, plus Grok Bot, Grok, and X."

    @Test fun grokRefusal() {
        val p = Problems.of("grok", "Grok", grok)
        assertEquals("Grok says you've hit your usage limit.", p.title)
        assertContains(p.steps[0], "account that has your plan")
        assertEquals("You've hit your usage limit: Premium gives you more Agent usage, plus Grok Bot, Grok, and X.", Problems.tidy(grok))
        // newer computers send it without the lines before it
        assertEquals(p, Problems.of("grok", "Grok", "Grok says: You've hit your usage limit: Premium gives you more Agent usage"))
    }

    /** PowerShell blocks plain npx, so wherever a step names the command, it has the one for Windows too. */
    @Test fun commandsForWindows() {
        val steps = Problems.COMPUTER_AWAY.steps + Problems.of("openclaw", "OpenClaw", "OpenClaw isn't running on this computer.").steps
        val named = steps.filter { "npx " in it }
        assertEquals(2, named.size)
        for (s in named) assertContains(s, "npx.cmd opencoms")
        assertContains(named[1], "npx.cmd opencoms link openclaw --url")
    }

    @Test fun namesTheComputer() {
        val p = Problems.of("ollama", "Ollama", "Ollama isn't running on this computer. Open Ollama.", linking = true)
        assertEquals(p, p.on(null))
        val named = p.on("DESKTOP-1")
        assertEquals("Ollama isn't running on DESKTOP-1.", named.title)
        assertContains(named.steps[1], "Is it on another computer? Run this on DESKTOP-1: npx opencoms link ollama --url")
        assertEquals("DESKTOP-1 can't reach Ollama.", Problems.of("ollama", "Ollama", "fetch failed", Way.ON_COMPUTER).on("DESKTOP-1").title)
    }

    @Test fun causes() {
        assertEquals("Claude says you've hit your usage limit.", title("Claude Code failed: You've hit your limit · resets 3pm (America/New_York)"))
        assertEquals("Claude isn't signed in any more.", title("Claude Code failed: Not logged in · Please run /login"))
        assertEquals("Claude isn't signed in any more.", title("Claude Code failed: Failed to authenticate. API Error: 401 {\"type\":\"error\""))
        assertEquals("Claude isn't signed in any more.", title("Claude Code failed: Login expired · Please run /login"))
        assertEquals("Claude isn't signed in any more.", title("Claude Code failed: Your login has reached its time limit"))
        assertEquals("Claude is having trouble right now.", title("Claude Code failed: API Error: 529 {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\"}}"))
        assertEquals("Claude took too long.", title("Claude Code took longer than 60 minutes"))
        assertEquals("Claude's app is missing on your computer.", title("spawn claude ENOENT"))
        assertEquals("Claude isn't linked on your computer.", title("agent \"claude-code\" isn't set up on this bridge"))
        assertEquals("Claude can't take that.", title("Claude can't take that."))
        assertEquals("ChatGPT's limit for OpenComs is used up.", title("You've hit your ChatGPT plan's limit for OpenComs. Raise it in ChatGPT Settings > Usage, or wait for it to reset.", "chatgpt", "ChatGPT"))
        assertEquals("ChatGPT isn't signed in any more.", title("ChatGPT link expired (invalid_grant). Link ChatGPT again in the phone app.", "chatgpt", "ChatGPT"))
        assertEquals("ChatGPT is getting too many messages.", title("ChatGPT returned 429: {\"error\":{\"message\":\"Rate limit reached\"}}", "chatgpt", "ChatGPT"))
        assertEquals("Your computer can't reach OpenClaw.", title("fetch failed", "openclaw", "OpenClaw", Way.ON_COMPUTER))
        assertEquals("Your computer can't reach Ollama.", title("fetch failed", "ollama", "Ollama", Way.ON_COMPUTER))
        // packages/bridge/src/accounts/local.ts writes these
        assertEquals("Hermes isn't running on your computer.", title("Hermes isn't running on this computer. Put API_SERVER_ENABLED=true and an API_SERVER_KEY in /h/.hermes/.env, then run: hermes gateway", "hermes", "Hermes"))
        assertEquals("OpenClaw isn't answering.", title("OpenClaw isn't answering at http://box:18789.", "openclaw", "OpenClaw"))
        assertEquals("OpenCode has no AI to use yet.", title("OpenCode is not signed in. On the computer, run: opencode auth login", "opencode", "OpenCode"))
        assertEquals("OpenCode's AI model isn't answering.", title("OpenCode can't reach its AI model qwen3-coder:30b (spark).", "opencode", "OpenCode"))
        assertEquals("OpenCode is set to use qwen3-coder:30b. Start the program that runs it.", Problems.of("opencode", "OpenCode", "OpenCode can't reach its AI model qwen3-coder:30b (spark).").steps.first())
        assertEquals("Kimi Code isn't signed in any more.", title("Kimi Code is not signed in. On the computer, run: kimi login", "kimi", "Kimi Code"))
        assertEquals("Gemini isn't signed in any more.", title("Gemini is not signed in. On the computer, run: agy login", "gemini", "Gemini"))
        assertEquals("A rule on your computer is stopping ChatGPT.", title("Codex failed: invalid thread settings override: invalid value for `approval_policy`: `OnRequest` is not in the allowed set [Never] (set by C:\\ProgramData\\OpenAI\\Codex\\requirements.toml)", "chatgpt", "ChatGPT"))
        // packages/bridge/src/adapters/acp-agents.ts writes this
        assertEquals("Gemini may do everything without asking.", title("Gemini is set to do everything without asking. On the computer, run agy, type /config and set Tool Permission to request-review.", "gemini", "Gemini"))
        assertEquals("Hermes needs a key.", title("Hermes needs a key. Put API_SERVER_ENABLED=true and an API_SERVER_KEY in /h/.hermes/.env, then run: hermes gateway", "hermes", "Hermes"))
        assertEquals("LM Studio has no model yet.", title("LM Studio has no model to talk to yet. Download one in LM Studio first.", "lmstudio", "LM Studio"))
        assertEquals("OpenClaw didn't accept the key.", title("OpenClaw didn't accept the key in its settings on this computer.", "openclaw", "OpenClaw"))
        assertEquals("OpenRouter didn't accept the key.", title("OpenRouter returned 401: No auth credentials found", "openrouter", "OpenRouter", Way.ON_COMPUTER))
        assertEquals("Your Claude account is out of credit.", title("Claude returned 400: Your credit balance is too low to access the Anthropic API.", way = Way.KEY_ON_PHONE))
        assertEquals("Your phone can't reach Claude.", title("UnknownHostException: Unable to resolve host \"api.anthropic.com\"", way = Way.KEY_ON_PHONE))
        assertEquals("Claude can't use the chosen model.", title("Claude returned 404: model: claude-old-1 not found", way = Way.KEY_ON_PHONE))
    }

    /** "Check your phone's internet" for trouble at the provider sends people the wrong way. */
    @Test fun aProvidersOwnTroubleIsNotThePhones() {
        for (raw in listOf("OpenRouter failed: Network error", "OpenRouter failed: fetch failed", "OpenRouter returned 400: Provider connection reset"))
            assertEquals("OpenRouter is having trouble right now.", title(raw, "openrouter", "OpenRouter", Way.KEY_ON_PHONE))
        assertEquals("OpenRouter is getting too many messages.", title("OpenRouter returned 429: Provider returned error", "openrouter", "OpenRouter", Way.KEY_ON_PHONE))
    }

    @Test fun saysWhatKeptThePhoneFromAnAgent() {
        val all = Problems.Unreached.entries.map { Problems.unreached("OpenRouter", it) }
        assertEquals(all.size, all.map { it.steps }.toSet().size)
        for (p in all) {
            assertEquals(Fixes.RETRY, p.fix)
            assertTrue(p.reply().segments.isEmpty(), "never read aloud")
            assertFalse(p.steps.any { "internet" in it }, "it isn't about the internet unless the phone is offline")
        }
        assertEquals("OpenRouter isn't connected.", Problems.notConnected("OpenRouter").title)
        assertEquals(Fixes.AGENT, Problems.notConnected("OpenRouter").fix)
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
        assertEquals("", r.spoken)
        assertEquals(2, r.problem?.steps?.size)
        assertFalse("exit" in r.text || "Hooks" in r.text)
    }

    /** Signed in, but the plan doesn't come with it: signing in again wouldn't help. */
    @Test fun planWithoutIt() {
        val raw = "Kimi Code failed: Your current subscription does not have access to Kimi Code right now. Upgrade your plan"
        val p = Problems.of("kimi", "Kimi Code", raw)
        assertEquals("Your Kimi Code plan doesn't include this.", p.title)
        assertEquals(Fixes.AGENT, p.fix)
        assertEquals("Then tap Try again.", Problems.of("kimi", "Kimi Code", raw, linking = true).steps.last())
        assertEquals("Kimi Code says you've hit your usage limit.", title("Kimi Code failed: You've reached your usage limit. Upgrade your plan for more", "kimi", "Kimi Code"))
    }

    @Test fun errorsThatComeAsAnswers() {
        fun hidden(vendor: String, text: String) = Problems.disguised(vendor, text)
        // Copilot 1.0.129
        val policy = "Error: Access denied by policy settings. Your Copilot CLI policy setting may be preventing access."
        assertEquals(policy, hidden("copilot", policy))
        assertEquals("GitHub is blocking Copilot for this account.", title(policy, "copilot", "Copilot"))
        // openclaw 2026.9.2
        for (t in listOf("⚠️ Agent failed before reply: boom.", "⚠️ API rate limit reached. Please try again later.", "⚠️ Anthropic returned a billing error — your API key has run out of credits.", "No response from OpenClaw.")) assertEquals(t, hidden("openclaw", t))
        assertEquals("Your OpenClaw account is out of credit.", title("⚠️ Anthropic returned a billing error — check your account.", "openclaw", "OpenClaw"))
        // hermes-agent 0.19.0
        assertEquals("Hermes isn't signed in any more.", hidden("hermes", "API call failed after 3 retries: HTTP 401: invalid api key")?.let { title(it, "hermes", "Hermes") })
        // The computer's own words, when its status didn't arrive.
        assertEquals("Codex failed: boom", hidden("chatgpt", "I couldn't do that. Codex failed: boom"))
        val cut = "OpenComs restarted on your computer before I finished this. I didn't start it again. Send it again if you still want it."
        assertEquals("Claude was interrupted.", title(hidden("claude", cut)!!))
    }

    @Test fun realAnswersStay() {
        for ((vendor, text) in listOf(
            "copilot" to "The log says Error: 402, which means there is no credit left.",
            "claude" to "Error: 402 means that a payment is needed.",
            "claude" to "I couldn't do that. The file isn't there any more.",
            "openclaw" to "⚠️ Storm warning for tonight. Take the plants inside.",
            "hermes" to "The API call failed because the key is old.",
        )) assertEquals(null, Problems.disguised(vendor, text), text)
    }

    @Test fun oldErrorsFallSilent() {
        val old = MsgAgentBody(
            "**GitHub is blocking Copilot for this account.**\n\n1. Check your plan.\n2. Then send your message again.\n\n[Open Copilot settings](https://github.com/settings/copilot)",
            listOf(Segment("GitHub is blocking Copilot for this account. Check your plan. Then send your message again.", "sad")), summary = "GitHub is blocking Copilot for this account.", replyTo = "q",
        )
        val now = old.hushed()
        assertEquals("", now.spoken)
        assertEquals(ProblemBody(listOf("Check your plan. Then send your message again."), "https://github.com/settings/copilot", "Open Copilot settings"), now.problem)
        assertEquals(now, now.hushed())
        val answer = Emotions.reply("<<<sad>>> Bad news. The train is late.")
        assertEquals(answer, answer.hushed())
    }

    @Test fun buttonReplacesItsStep() {
        val busy = Problems.of("claude", "Claude", "Claude returned 429").reply().problem!!
        assertEquals(Fixes.RETRY, busy.fix)
        assertEquals(listOf("Wait a minute."), busy.stepsBeside(true))
        assertEquals(listOf("Wait a minute.", "Then send your message again."), busy.stepsBeside(false))
        assertEquals(listOf("Sign in again, then resend your message."), Problems.of("claude", "Claude", "Not logged in").reply().problem!!.stepsBeside(true))
        // where there is a Try again button already
        assertEquals(null, Problems.of("claude", "Claude", "Not logged in", linking = true).fix)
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
