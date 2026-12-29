package dev.opencoms.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.launch

/**
 * An agent that can write to the person by itself, through the relay's address for agents.
 * The steps use the names in the vendor's own help ([source]).
 */
internal data class Reach(
    val id: String,
    val name: String,
    val brand: String,
    val steps: List<String>,
    val source: String,
    val plan: String? = null,
    /** what to run where the agent lives; [ADDRESS] stands for the address */
    val command: String? = null,
    /** the vendor's own link that opens its form filled in; [ADDRESS] stands for the address, encoded */
    val link: String? = null,
    /** the computer can open the vendor's page with the address copied: the vendor's name in `setup.do` */
    val page: String? = null,
    /** opens a new chat with the vendor; the message goes behind it, encoded */
    val chat: String? = null,
    /** where its sign-in goes back to; empty when it isn't known to be able to sign in */
    val hosts: List<String> = emptyList(),
    /** [steps] when it signs in */
    val signInSteps: List<String> = steps,
    /** someone got a message from it on a real phone */
    val tested: Boolean = false,
) {
    /** Why it can't write with the person's own [plan], as far as that is known. */
    fun notWith(plan: String?): String? = if (id == "chatgpt" && plan != null && WRITES.none { plan.contains(it, ignoreCase = true) }) "Not with your $plan plan" else null

    /** What the person asks it, to see that it works. */
    val test get() = "Send me a test message with OpenComs. Use notify_me with character \"$brand\" and via \"Chat\"."

    companion object {
        const val ADDRESS = "ADDRESS"

        /** ChatGPT's plans whose own tools may do more than read. */
        private val WRITES = listOf("business", "enterprise", "edu", "team")

        val all = listOf(
            Reach(
                "claude", "Claude Duet and scheduled tasks", "claude",
                listOf("Tap Connect. Claude opens in your browser, filled in.", "Choose No sign-in, then Add."),
                "https://support.claude.com/en/articles/11175166-get-started-with-custom-connectors-using-remote-mcp",
                // https://claude.com/docs/connectors/building/directory-vs-custom
                link = "https://claude.ai/customize/connectors?modal=add-custom-connector&connectorName=OpenComs&connectorUrl=$ADDRESS",
                page = "claude",
                chat = "https://claude.ai/new?q=",
                hosts = listOf("claude.ai", "claude.com"),
                signInSteps = listOf("Tap Connect. Claude opens in your browser, filled in.", "Choose OAuth, then Add, then Connect.", "Come back here and tap Allow."),
                tested = true,
            ),
            Reach(
                "grok-bot", "Grok Bot", "grok",
                listOf("In Grok on your computer, open Connect apps.", "Choose Add a custom connector, then Remote HTTPS.", "Paste the address as Server URL. Choose Add plugin."),
                "https://docs.grok.com/grok-bot/computer-and-apps",
                page = "grok",
            ),
            Reach(
                "chatgpt", "chatgpt.com", "chatgpt",
                listOf("On chatgpt.com, open Plugins.", "Choose +, then Add custom MCP server.", "Paste the address. Choose Create as a plugin."),
                "https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt",
                plan = "Business, Enterprise or Edu",
                page = "chatgpt",
                chat = "https://chatgpt.com/?q=",
                hosts = listOf("chatgpt.com"),
                signInSteps = listOf("On chatgpt.com, open Plugins.", "Choose +, then Add custom MCP server.", "Paste the address. Choose OAuth, then Create as a plugin.", "Come back here and tap Allow."),
            ),
            Reach(
                "gemini", "Gemini", "gemini",
                listOf("On gemini.google.com, open Settings, then Connected Apps.", "Choose Add a custom app.", "Paste the address. Choose Next."),
                "https://support.google.com/gemini/answer/17209137",
                plan = "US only, personal account",
                page = "gemini",
            ),
            Reach(
                "openclaw", "OpenClaw", "openclaw",
                listOf("Run the command where OpenClaw runs."),
                "https://docs.openclaw.ai/tools/mcp",
                command = "openclaw mcp add opencoms --transport streamable-http --url $ADDRESS",
            ),
            Reach(
                "hermes", "Hermes Agent", "hermes",
                listOf("Run the command where Hermes runs.", "Start a new session."),
                "https://hermesagent.com/docs/user-guide/features/mcp",
                command = "hermes mcp add opencoms --url $ADDRESS",
            ),
        )

        /** One without a key in it is no secret, and there is nothing to replace. */
        fun hasKey(url: String) = url.substringAfter("/mcp/").contains('/')

        fun byId(id: String) = all.first { it.id == id }
    }
}

/** The paired computer, when it can open a vendor's page by itself. [note]: what didn't work there. */
internal class OnComputer(val name: String, val note: String?, val screen: String? = null, val open: (vendor: String) -> Unit)

/**
 * [address] asks the relay: false shows the address, true replaces it.
 * [signsIn]: it asks to be let in, and has no key. [signedIn]: it was let in, until [onRemove].
 * [heard]: when this agent wrote last. [tried]: the person was here before to connect it.
 */
@Composable
internal fun ReachScreen(
    r: Reach, address: suspend (Boolean) -> Result<String>, onBack: () -> Unit, onComputer: OnComputer? = null,
    heard: Long? = null, tried: Boolean = false, onTried: () -> Unit = {}, plan: String? = null,
    signsIn: Boolean = false, signedIn: Boolean = false, onRemove: () -> Unit = {}, open: (Context, String) -> Unit = ::openInBrowser,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val onOpen = { url: String -> open(context, url) }
    // Not saved anywhere: it is asked for each time.
    var shown by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var replacing by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    // Connecting can't be seen from here, only that a message came. So it is steps, then a test, then connected.
    var stage by remember { mutableStateOf(if (heard != null || signedIn) Stage.CONNECTED else if (tried) Stage.TEST else Stage.STEPS) }
    var waiting by remember { mutableStateOf(false) }
    val before = remember { heard }
    LaunchedEffect(heard) {
        if (heard != null && heard != before) stage = Stage.CONNECTED
        waiting = false
    }
    val was = remember { signedIn }
    LaunchedEffect(signedIn) { if (signedIn != was) stage = if (signedIn) Stage.CONNECTED else Stage.STEPS }

    fun ask(renew: Boolean, inBrowser: Boolean = false) {
        if (busy) return
        busy = true
        problem = null
        copied = false
        replacing = false
        scope.launch {
            val got = address(renew)
            // After a failed replacement the old one may be gone already, so it isn't shown any more.
            if (!inBrowser) shown = got.getOrNull()
            else if (r.link != null) got.getOrNull()?.let {
                onOpen(r.link.replace(Reach.ADDRESS, Uri.encode(it)))
                onTried()
                stage = Stage.TEST
            }
            problem = got.exceptionOrNull()?.let { it.message ?: "That didn't work. Try again." }
            busy = false
        }
    }

    Page(onBack, title = r.name) {
        Spacer(Modifier.height(12.dp))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            AiBadge(Brands.of(r.brand), "idle", Modifier.size(88.dp))
            if (stage == Stage.CONNECTED || !r.tested) {
                Spacer(Modifier.height(12.dp))
                if (stage == Stage.CONNECTED) Pill("Connected", Good) else Pill("Not tested yet", Warn)
            }
            (r.notWith(plan) ?: r.plan)?.takeIf { stage != Stage.CONNECTED }?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center)
            }
        }
        Spacer(Modifier.height(20.dp))
        if (stage != Stage.STEPS) {
            Tested(r, stage, heard, waiting, onRemove.takeIf { signedIn }, onAgain = { stage = Stage.STEPS }) {
                waiting = true
                copyPrivately(context, r.test)
                r.chat?.let { onOpen(it + Uri.encode(r.test)) }
            }
        } else {
            (if (signsIn) r.signInSteps else r.steps + "Ask it: send me a test message with OpenComs.").forEachIndexed { i, step -> NumberedStep(i + 1, step) }
            Spacer(Modifier.height(16.dp))
            CardGroup {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val url = shown
                    val there: (@Composable () -> Unit)? = if (onComputer == null || r.page == null) null else ({
                        // Grok Bot's page is in its own app, which can't be opened from outside.
                        val copies = r.page == "grok"
                        val failed = onComputer.note?.takeIf { sent }
                        if (sent && failed == null) {
                            val screen = onComputer.screen
                            Text(
                                (if (copies) "The address is copied on ${onComputer.name}." else "The page is open on ${onComputer.name}, with the address copied.") + if (screen == null) " Go on there." else "",
                                color = Ink, fontSize = 15.sp, lineHeight = 21.sp, textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(16.dp))
                            if (screen != null) BigButton("See ${onComputer.name}'s screen") { onOpen(screen) }
                            QuietButton("I've added it", Brand) { stage = Stage.TEST }
                        } else {
                            val label = "${if (copies) "Copy" else "Open"} on ${onComputer.name}"
                            val tap = {
                                sent = true
                                onTried()
                                onComputer.open(r.page)
                            }
                            if (r.link != null) QuietButton(label) { tap() } else BigButton(label) { tap() }
                        }
                        failed?.let {
                            Spacer(Modifier.height(8.dp))
                            Text(it, color = Warn, fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
                        }
                        Spacer(Modifier.height(4.dp))
                    })
                    if (r.link != null && url == null) {
                        BigButton(if (busy) "One moment…" else "Connect", enabled = !busy) { ask(false, inBrowser = true) }
                        Spacer(Modifier.height(4.dp))
                        there?.invoke()
                        QuietButton("Show address") { ask(false) }
                    } else if (url == null && there != null) {
                        there()
                        QuietButton("Show address") { ask(false) }
                    } else if (url == null) {
                        BigButton(if (busy) "One moment…" else if (r.command != null) "Show command" else "Show address", enabled = !busy) { ask(false) }
                    } else {
                        val text = r.command?.replace(Reach.ADDRESS, url) ?: url
                        Text(text, color = Ink, fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(16.dp))
                        BigButton(if (copied) "Copied" else "Copy", enabled = !busy) {
                            copyPrivately(context, text)
                            copied = true
                            onTried()
                        }
                        Spacer(Modifier.height(4.dp))
                        if (!Reach.hasKey(url)) Unit
                        else if (!replacing) QuietButton("Replace address") { replacing = true }
                        else {
                            Spacer(Modifier.height(12.dp))
                            Text("Agents with the old address can't message you any more.", color = Warn, fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                QuietButton("Cancel") { replacing = false }
                                QuietButton("Replace", Warn) { ask(true) }
                            }
                        }
                    }
                    problem?.let {
                        Spacer(Modifier.height(12.dp))
                        Text(it, color = Bad, fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(if (signsIn) "Nobody can use the address until you allow it here." else "Keep it private. Anyone who has it can message you.", color = Muted, fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            QuietButton("Help from ${Uri.parse(r.source).host}", Brand) { openUrl(context, r.source) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

private enum class Stage { STEPS, TEST, CONNECTED }

/** It was connected, or should be: one message from it shows that. */
@Composable
private fun Tested(r: Reach, stage: Stage, heard: Long?, waiting: Boolean, onRemove: (() -> Unit)?, onAgain: () -> Unit, onTest: () -> Unit) {
    val context = LocalContext.current
    val name = Vendors.byId(r.brand)?.name ?: r.name
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            when {
                waiting -> "Waiting for its message…"
                stage == Stage.CONNECTED && heard != null -> "Last wrote " + DateUtils.formatDateTime(context, heard, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL)
                stage == Stage.CONNECTED -> "It can message you now."
                else -> "Added it? Let it send you a message."
            },
            color = Ink, fontSize = 16.sp, lineHeight = 22.sp, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        if (r.chat != null) {
            if (waiting) Text("In $name, send the message that is filled in, or paste it. Allow OpenComs if it asks.", color = Muted, fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(if (waiting) 16.dp else 0.dp))
            BigButton(if (stage == Stage.CONNECTED) "Send a test message" else "Test it", onClick = onTest)
        } else {
            BigButton(if (waiting) "Copied" else "Copy the test question", onClick = onTest)
            Spacer(Modifier.height(8.dp))
            Text("Paste it in ${r.name}.", color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(4.dp))
        if (onRemove != null) QuietButton("Remove", Bad, onRemove) else QuietButton("Connect again", onClick = onAgain)
    }
}

@Composable
private fun NumberedStep(n: Int, text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Box(Modifier.size(26.dp).clip(CircleShape).background(Card), contentAlignment = Alignment.Center) {
            Text("$n", color = Brand, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(12.dp))
        Text(text, color = Ink, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.weight(1f).padding(top = 2.dp))
    }
}

/** Android then doesn't show it in the little preview after copying. */
private fun copyPrivately(context: Context, text: String) {
    val clip = ClipData.newPlainText("OpenComs", text)
    clip.description.extras = PersistableBundle().apply { putBoolean(SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

/** ClipDescription.EXTRA_IS_SENSITIVE, which has a name only since Android 13. */
private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

/** The vendor's app would take its own links, and only its website has the form. */
private fun openInBrowser(context: Context, url: String) {
    val browser = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER).setData(Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(browser) }.onFailure { openUrl(context, url) }
}
