package dev.opencoms.protocol

/** What went wrong and what to do about it, in words for the person. */
data class Problem(
    val title: String,
    /** what to do, in this order; each a whole sentence */
    val steps: List<String>,
    /** where that is done, if it's a web page */
    val page: WebLink? = null,
    /** false: the cause is unknown, so the steps are only the usual ones */
    val known: Boolean = true,
    /** what one tap can do about it, see [Fixes] */
    val fix: String? = null,
) {
    /** With the name of the computer it's about, once that is known. */
    fun on(computer: String?): Problem {
        if (computer == null) return this
        fun String.named() = replace("Your computer", computer).replace("your computer", computer)
        return copy(title = title.named(), steps = steps.map { it.named() })
    }

    /** For the small notice about the connection. */
    val line: String get() = (listOf(title) + steps).joinToString(" ")

    /** For a chat: a card of its own, and never a word of it out loud. The text is for apps from before there were cards. */
    fun reply(replyTo: String? = null): MsgAgentBody {
        val list = if (steps.size == 1) steps[0] else steps.withIndex().joinToString("\n") { (i, s) -> "${i + 1}. $s" }
        val link = page?.let { "\n\n[${it.label}](${it.url})" }.orEmpty()
        return MsgAgentBody(text = "**$title**\n\n$list$link", segments = emptyList(), summary = title, replyTo = replyTo, problem = ProblemBody(steps, page?.url, page?.label, fix))
    }
}

/** What is left to read next to a button that does [ProblemBody.fix]. */
fun ProblemBody.stepsBeside(button: Boolean): List<String> = when {
    !button -> steps
    url == null && fix == Fixes.AGENT -> steps.filterNot { it.startsWith(Problems.OPEN_AGENT) }
    url == null && fix == Fixes.RETRY -> steps.filterNot { it == Problems.AGAIN || it == Problems.THEN_AGAIN }
    else -> steps
}

/**
 * An error as phones up to 0.1.1022 made it, which was to be read aloud. Phone and watch may still have some saved.
 * Everything else stays as it is.
 */
fun MsgAgentBody.hushed(): MsgAgentBody {
    val said = segments.singleOrNull()?.takeIf { it.emotion == "sad" }?.text ?: return this
    if (problem != null || !text.startsWith("**$summary**\n\n") || !said.startsWith("$summary ")) return this
    val link = OLD_LINK.find(text)
    return copy(segments = emptyList(), problem = ProblemBody(listOf(said.removePrefix("$summary ")), link?.groupValues?.get(2), link?.groupValues?.get(1)))
}

private val OLD_LINK = Regex("""\n\n\[([^\]]+)]\((https://[^)\s]+)\)$""")

/**
 * Explains the raw errors of AI tools and services. They come from many programs,
 * change without notice and can be cut short, so this looks for a few telling words.
 */
object Problems {
    /** How the AI is reached, which decides where a sign-in or key is fixed. */
    enum class Way { PLAN, KEY_ON_PHONE, ON_COMPUTER }

    internal const val OPEN_AGENT = "On your phone, open Settings in OpenComs and tap "
    internal const val THEN_AGAIN = "Then send your message again."
    internal const val AGAIN = "Send your message again."

    /** For the computer's terminal. PowerShell blocks plain `npx`, and `npx.cmd` is only there on Windows. */
    fun command(rest: String = "") = "npx opencoms$rest (on Windows: npx.cmd opencoms$rest)"

    val COMPUTER_AWAY = Problem("Your computer isn't answering.", listOf("Check that it's on and online.", "Run ${command()} there, then send your message again."), fix = Fixes.RETRY)

    /** It went back to a version from before the phone could tell who a message is really from (X1.lacksProof). */
    val COMPUTER_OLD = Problem("Your computer needs an update.", listOf("OpenComs there went back to an older version.", "Open Settings, then Devices, then Updates."))

    /** Everyone shares one relay, and it has a limit. [again]: the time it works again, if it said so. */
    fun relayFull(again: String? = null) =
        if (again != null) Problem("OpenComs has reached its limit for today.", listOf("Your phone and computer are fine.", "It works again at $again."))
        else Problem("OpenComs is full right now.", listOf("Your phone and computer are fine.", "Try again later."))

    val RELAY_DOWN = Problem("OpenComs isn't working right now.", listOf("Your phone and computer are fine.", "Try again in a few minutes."), fix = Fixes.RETRY)

    /** The phone calls some agents itself, with a key. What kept it from one of them. */
    enum class Unreached {
        OFFLINE,
        /** Android keeps the app off the internet, as it does with apps nobody has open. */
        HELD_BACK,
        /** The phone is online, but its VPN is on. */
        VPN,
        /** The phone is online and has no VPN, but doesn't find the address. */
        NAME,
        NO_ANSWER,
        /** It was reached, but the connection ended before the answer was here. */
        BROKE_OFF,
    }

    fun unreached(name: String, why: Unreached): Problem = when (why) {
        Unreached.OFFLINE -> Problem("Your phone has no internet.", listOf("Check its Wi-Fi or mobile data.", THEN_AGAIN), fix = Fixes.RETRY)
        Unreached.HELD_BACK -> Problem("Android is keeping OpenComs offline.", listOf("Keep OpenComs open on your phone.", "Allow it to use data in the background in Android's settings.", THEN_AGAIN), fix = Fixes.RETRY)
        Unreached.VPN -> Problem("Your phone can't reach $name.", listOf("Your phone is online, but its VPN may be blocking $name.", "Turn the VPN off for a moment.", THEN_AGAIN), fix = Fixes.RETRY)
        Unreached.NAME -> Problem("Your phone can't find $name.", listOf("Your phone is online, but an ad blocker, Private DNS or this Wi-Fi may be blocking $name.", "Turn that off or switch to mobile data.", THEN_AGAIN), fix = Fixes.RETRY)
        Unreached.NO_ANSWER -> Problem("$name isn't answering.", listOf("Your phone is online, so $name may be down, or this network blocks it.", "Try mobile data, or wait a few minutes.", THEN_AGAIN), fix = Fixes.RETRY)
        Unreached.BROKE_OFF -> Problem("The connection to $name broke off.", listOf(AGAIN), fix = Fixes.RETRY)
    }

    /** It was there a moment ago, on a watch or an old screen, but its key is gone from this phone. */
    fun notConnected(name: String) = Problem("$name isn't connected.", listOf("$OPEN_AGENT$name.", "Connect it, then resend your message."), fix = Fixes.AGENT)

    /**
     * [name]: the AI as the person knows it. [vendor]: its id, such as "grok".
     * [linking]: the person is linking it right now, on a screen with its own Try again button.
     */
    fun of(vendor: String, name: String, raw: String, way: Way = Way.PLAN, linking: Boolean = false): Problem {
        val t = raw.lowercase()
        val code = CODE.find(t)?.groupValues?.get(1)?.toIntOrNull()
        fun has(vararg words: String) = words.any { it in t }
        val again = if (linking) "Then tap Try again." else THEN_AGAIN
        val retry = Fixes.RETRY.takeUnless { linking }
        val page = Fixes.AGENT.takeUnless { linking }
        val relink = when {
            linking -> listOf("Tap Try again and sign in.")
            way == Way.PLAN -> listOf("$OPEN_AGENT$name.", "Sign in again, then resend your message.")
            way == Way.KEY_ON_PHONE -> listOf("$OPEN_AGENT$name.", "Paste a new key, then resend your message.")
            else -> listOf("Check $name's key or token on your computer.", again)
        }
        val relinkFix = if (way == Way.ON_COMPUTER) retry else page
        val busy = Problem("$name is getting too many messages.", listOf("Wait a minute.", again), fix = retry)
        return when {
            has("restarted on your computer before") -> Problem("$name was interrupted.", listOf("OpenComs restarted on your computer.", AGAIN), fix = Fixes.RETRY)
            vendor == "copilot" && has("policy settings", "denied by policy", "denied by copilot", "copilot settings", "policy setting", "not authorized to use this copilot") ->
                Problem("GitHub is blocking Copilot for this account.", listOf("Check that your plan includes Copilot, and turn on Copilot CLI.", again), WebLink("https://github.com/settings/copilot", "Open Copilot settings"))
            vendor == "gemini" && has("without asking") ->
                Problem("Gemini may do everything without asking.", listOf("On your computer, open a terminal and run agy.", "Type /config and set Tool Permission to request-review.", again))
            // Computers up to 0.1.21 let Codex ask although a rule there forbids it. Newer ones keep to the rule.
            has("requirements.toml", "not in the allowed set") ->
                Problem("A rule on your computer is stopping $name.", listOf("Update OpenComs there: open Settings, then Devices, then Updates.", again))
            // It asks which AI to use in a terminal, so the phone can't do this part.
            vendor == "opencode" && has("opencode auth login") ->
                Problem("OpenCode has no AI to use yet.", listOf("On your computer, open a terminal and run opencode auth login.", again))
            vendor == "opencode" && has("can't reach its ai model") -> {
                val model = OWN_MODEL.find(raw)?.groupValues?.get(1)
                Problem("OpenCode's AI model isn't answering.", listOf(if (model != null) "OpenCode is set to use $model. Start the program that runs it." else "Start the program that runs its model.", "Or choose another model in OpenCode on your computer.", again))
            }
            has("isn't running on this computer") -> Problem("$name isn't running on your computer.", start(vendor, name) + again, fix = retry)
            has("isn't answering at http") -> Problem("$name isn't answering.", listOf("Check that it's running on its computer, and that yours can reach it.", again), fix = retry)
            vendor == "hermes" && has("needs a key") -> Problem("Hermes needs a key.", listOf("Add an API_SERVER_KEY to Hermes' .env file on your computer.", "Restart hermes gateway.", again))
            has("no model to talk to") -> Problem("$name has no model yet.", listOf("Download one in $name on your computer.", again))
            has("didn't accept the key in its settings") -> Problem("$name didn't accept the key.", listOf("Check $name's key or token on your computer.", again))
            has("isn't set up on this bridge") ->
                Problem("$name isn't linked on your computer.", listOf("$OPEN_AGENT$name.", "Link it, then resend your message."), fix = Fixes.AGENT)
            has("voice-only messages") -> Problem("No words arrived.", listOf("Hold and say it again."))
            // Written for the person already, by our own program on the computer.
            has("can't take ", "is larger than 25 mb", "didn't arrive. keep opencoms open", "arrived damaged", "is already on its way") ->
                Problem(sentence(raw), listOf(if (has("can't take ")) "Send your message without it." else "Send it again${if (has("larger")) " in a smaller size" else ""}."))
            has("settings > usage", "sharing_usage_limit") ->
                Problem("$name's limit for OpenComs is used up.", listOf("Raise it in $name, under Settings, Usage.", "Or wait until it resets."))
            has("plan usage isn't available", "plan usage wasn't granted", "sharing_usage_unavailable") ->
                Problem("This $name account can't share its plan.", listOf("Check that it has a paid plan.", "Link $name again with that account."))
            has("insufficient_quota", "credit balance", "out of credits", "insufficient credits", "credits exhausted", "billing error", "payment required") || code == 402 ->
                Problem("Your $name account is out of credit.", listOf("Add credit to that account.", again))
            has("rate limit", "rate_limit", "rate-limit", "too many requests") && !has("usage limit", "quota") -> busy
            LIMIT.containsMatchIn(t) -> {
                // "3pm (America/New_York)": the computer is likely where the person is
                val reset = RESET.find(raw)?.groupValues?.get(1)?.substringBefore(" (")?.trim()
                val wait = if (reset != null) "wait until it resets ($reset)" else "wait until it resets"
                // Grok gives this reason, too, to accounts whose plan doesn't include its tool.
                if (vendor == "grok" && way == Way.PLAN) Problem("Grok says you've hit your usage limit.", listOf("Check that Grok is linked with the account that has your plan.", "If it is, $wait."))
                else Problem("$name says you've hit your usage limit.", listOf(wait.replaceFirstChar { it.uppercase() } + ".", "Or use another agent until then."))
            }
            code == 429 -> busy
            NOT_IN_PLAN.containsMatchIn(t) -> Problem("Your $name plan doesn't include this.", listOf("Upgrade your plan with $name, or use another account.", again), fix = page)
            has("sign-in was cancelled") -> Problem("The sign-in was cancelled.", relink, fix = relinkFix)
            has("waiting for sign-in") -> Problem("The sign-in took too long.", relink, fix = relinkFix)
            code == 401 || SIGNED_OUT.containsMatchIn(t) ->
                Problem(if (way != Way.PLAN) "$name didn't accept the key." else if (linking) "$name isn't signed in." else "$name isn't signed in any more.", relink, fix = relinkFix)
            code == 403 || has("forbidden", "permission denied", "access denied") ->
                Problem("$name refused this account.", listOf("Check that its plan includes this use.", if (linking) again else "Or link $name with another account."), fix = page)
            NO_TOOL.containsMatchIn(t) ->
                Problem("$name's app is missing on your computer.", if (linking) listOf("Tap Try again to install it.") else listOf("$OPEN_AGENT$name.", "Install it from there, then resend your message."), fix = page)
            has("prompt is too long", "context length", "context_length", "context window", "maximum context", "context is too large", "context overflow", "context limit", "request too large") || code == 413 ->
                Problem("That was too much for $name at once.", listOf("Send a shorter message or a smaller file."))
            MODEL.containsMatchIn(t) ->
                Problem("$name can't use the chosen model.", listOf(if (way == Way.KEY_ON_PHONE) "Open Settings in OpenComs, tap $name and connect it again." else "Update $name's app on your computer.", again), fix = if (way == Way.KEY_ON_PHONE) page else retry)
            has("overloaded", "service unavailable", "internal server error", "bad gateway", "at capacity") || code in 500..599 ->
                Problem("$name is having trouble right now.", listOf("Wait a few minutes.", again), fix = retry)
            has("took longer than", "took too long", "timed out", "timeout", "stopped waiting") ->
                Problem("$name took too long.", listOf(again.removePrefix("Then ").replaceFirstChar { it.uppercase() }, "If it happens again, ask for something smaller."), fix = retry)
            NETWORK.containsMatchIn(t) -> when {
                // Its own words, so the phone did reach it: the trouble is behind it.
                way == Way.KEY_ON_PHONE && (t.startsWith("${name.lowercase()} returned") || t.startsWith("${name.lowercase()} failed")) ->
                    Problem("$name is having trouble right now.", listOf("Wait a few minutes.", again), fix = retry)
                way == Way.KEY_ON_PHONE -> Problem("Your phone can't reach $name.", listOf("Check your phone's internet.", again), fix = retry)
                vendor in RUNS_THERE -> Problem("Your computer can't reach $name.", listOf("Check that $name is running.", again), fix = retry)
                else -> Problem("Your computer can't reach $name.", listOf("Check your computer's internet.", again), fix = retry)
            }
            else -> Problem(
                "$name couldn't answer.",
                listOf(again.removePrefix("Then ").replaceFirstChar { it.uppercase() }) + if (way == Way.KEY_ON_PHONE) "If it happens again, connect $name again in Settings." else "If it happens again, restart OpenComs on your computer.",
                known = false, fix = retry,
            )
        }
    }

    /**
     * An error that came as if it were the agent's answer: the reason in it, or null for a real answer. Some tools hand
     * their errors over like that, and a computer whose status got lost on the way has no other way to say it.
     */
    fun disguised(vendor: String, text: String): String? {
        val t = text.trim()
        if (t.startsWith(RESTARTED)) return t
        if (t.startsWith(CANT)) return t.removePrefix(CANT).takeIf(FROM_BRIDGE::containsMatchIn)
        if (t.length > LONGEST_ERROR) return null
        return t.takeIf {
            when (vendor) {
                "copilot" -> t.startsWith("Error: ")
                "openclaw" -> OPENCLAW.containsMatchIn(t)
                "hermes" -> HERMES.containsMatchIn(t)
                else -> false
            }
        }
    }

    /** Agents that run on the computer by themselves. */
    private val RUNS_THERE = setOf("openclaw", "hermes", "ollama", "lmstudio")

    private fun start(vendor: String, name: String): List<String> = begin(vendor, name) +
        if (vendor in RUNS_THERE) listOf("Is it on another computer? Run this on your computer: ${command(" link $vendor --url <its address>")}") else emptyList()

    private fun begin(vendor: String, name: String): List<String> = when (vendor) {
        "openclaw" -> listOf("Start OpenClaw there, with its chat address on: openclaw config set gateway.http.endpoints.chatCompletions.enabled true")
        "hermes" -> listOf("Add API_SERVER_ENABLED=true and an API_SERVER_KEY to Hermes' .env file.", "Run hermes gateway.")
        "lmstudio" -> listOf("Run lms server start.")
        else -> listOf("Open $name there.")
    }

    /** Speech services: one line, because it stands in a small notice. */
    fun voice(why: String?): String {
        val t = why.orEmpty().trim()
        val low = t.lowercase()
        val code = (CODE.find(low) ?: BARE_CODE.find(low))?.groupValues?.get(1)?.toIntOrNull()
        return when {
            code == 401 || code == 403 || "api key" in low -> "The key was refused. Paste it again in Settings, Voice."
            code == 402 || "insufficient_quota" in low || "quota" in low || "credit" in low -> "Your account is out of credit. Add some, or pick another voice in Settings, Voice."
            code == 429 || "too many requests" in low || "rate limit" in low -> "Too many requests. Wait a minute, then try again."
            code in 500..599 -> "It's having trouble right now. Try again in a few minutes."
            t.isEmpty() || NETWORK.containsMatchIn(low) || SILENCE.containsMatchIn(low) -> "It didn't answer. Check your phone's internet, then try again."
            else -> sentence(t).replaceFirstChar { it.uppercase() }
        }
    }

    /** Whether a speech service may do better with the same sound later: bad signal and trouble there pass, a refused key doesn't. */
    fun voiceMayPass(why: String?): Boolean {
        val low = why.orEmpty().lowercase()
        val code = (CODE.find(low) ?: BARE_CODE.find(low))?.groupValues?.get(1)?.toIntOrNull()
        return when {
            code == 408 || code == 429 -> true
            code in 400..499 -> false
            else -> "api key" !in low && "quota" !in low && "credit" !in low && "linked" !in low
        }
    }

    /**
     * The tool's own reason, for whoever wants the details: without colors, the lines some print
     * while starting, our own "failed (exit 1)" and the JSON around it.
     */
    fun tidy(raw: String): String {
        val lines = raw.replace(ANSI, "").lines().map { it.trim() }.filter { it.isNotEmpty() }
        val at = lines.indexOfLast { it.startsWith("error: ", ignoreCase = true) }
        val text = (if (at < 0) lines else lines.drop(at)).joinToString(" ").replace(PREFIX, "").replace(ERROR, "")
        val said = JSON_MESSAGE.find(text)?.groupValues?.get(1)?.replace("\\\"", "\"")?.replace("\\n", " ") ?: text
        return said.replace(SPACE, " ").trim()
    }

    private fun sentence(raw: String) = tidy(raw).let { if (it.isEmpty() || it.last() in ".!?…") it else "$it." }

    private val ANSI = Regex("\u001b\\[[0-9;?]*[A-Za-z]")
    private val SPACE = Regex("\\s+")
    private val ERROR = Regex("^error: ", RegexOption.IGNORE_CASE)
    private val PREFIX = Regex("""^[\w ]{1,40} (?:failed|stopped)(?: \(exit -?\d+\))?: """)
    private const val LONGEST_ERROR = 600
    /** packages/bridge/src/bridge.ts writes these two */
    private const val CANT = "I couldn't do that. "
    private const val RESTARTED = "OpenComs restarted on your computer before I finished this."
    private val FROM_BRIDGE = Regex("""^[\w ]{1,40} (?:failed|stopped|returned \d{3}|took (?:longer|too long)|is not signed in|gave no answer|says: |returned an empty reply)|isn't set up on this bridge|doesn't let this account use|fetch failed|^spawn """)
    /** openclaw 2026.9.2 */
    private val OPENCLAW = Regex(
        """^⚠️ [^\n]*(?:billing error|rate limit reached|rate-limited|overloaded|agent (?:couldn't|failed|run failed)|context (?:is too large|overflow|limit)|timed out|couldn't process this message|app-server)|^No response from OpenClaw\.$|^LLM request (?:failed|timed out|rejected)""",
        RegexOption.IGNORE_CASE,
    )
    /** hermes-agent 0.19.0 */
    private val HERMES = Regex("""^(?:⚠️ )?(?:API call failed after \d|Billing or credits exhausted|Invalid API response after \d|Provider authentication failed|Request payload too large|Context length exceeded)""")
    /** Someone is signed in, but their plan doesn't come with it. */
    private val NOT_IN_PLAN = Regex("""\b(?:plan|subscription|membership) (?:does(?:n't| not) (?:have access|include|cover|support)|has no access)|not (?:included|available) (?:in|on|with) your (?:current )?(?:plan|subscription)|upgrade your (?:plan|subscription)""")
    /** The closing quote is missing when the message was cut. */
    private val JSON_MESSAGE = Regex(""""message"\s*:\s*"((?:[^"\\]|\\.)+)""")
    /** Only next to a word that makes it a status: "took 500 seconds" isn't one. */
    private val CODE = Regex("""\b(?:returned(?: error)?|error|error code|status|status code|http|code)\W{0,3}([45]\d\d)\b""")
    private val BARE_CODE = Regex("""^(?:[\w ]+: )?([45]\d\d)\b""")
    private val LIMIT = Regex("""usage limit|(?:hit|reached|exceeded) your (?:\w+ ){0,3}(?:limit|quota)|limit reached|(?:quota|limit) exceeded|exceeded your current quota""")
    /** in packages/bridge/src/adapters/acp-agents.ts: "its AI model NAME (WHERE)" */
    private val OWN_MODEL = Regex("""AI model (\S+) \(""")
    private val RESET = Regex("""\bresets? ((?:at |on |in )?[^.|\n·]{2,60})""", RegexOption.IGNORE_CASE)
    private val SIGNED_OUT = Regex(
        """not (?:logged|signed) in|isn't linked|link expired|unauthori[sz]ed|unauthenticated|authentication[ _](?:error|failed|required)|failed to authenticate|run /login|log ?in again|sign in again|login (?:has )?(?:expired|reached its time limit)|""" +
            """(?:token|session|credentials?) (?:has |have |is |was )?(?:expired|revoked|invalid)|(?:invalid|incorrect|expired|missing) (?:x-)?(?:api[ -]key|bearer|token|credentials)|no authentication information""",
    )
    private val NO_TOOL = Regex("""spawn \S+ enoent|command not found|not recognized as an internal""")
    private val MODEL = Regex("""model\b.{0,60}(?:not found|does(?:n't| not) exist|not supported|not available|isn't available)|(?:unknown|invalid|unsupported) model|no \S+ models are available""")
    private val NETWORK = Regex("""fetch failed|enotfound|econnrefused|econnreset|etimedout|eai_again|network error|socket hang up|unable to connect|connection (?:refused|reset|error|failed|abort)|unknownhost|unable to resolve host|connectexception|sslhandshake""")
    private val SILENCE = Regex("""no answer|didn't answer|connection closed|closed with|stream was reset|timeout|timed out|socket closed|failed to connect|canceled""")
}
