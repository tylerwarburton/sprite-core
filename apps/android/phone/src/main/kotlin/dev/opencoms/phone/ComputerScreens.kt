package dev.opencoms.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.SetupJob
import dev.opencoms.protocol.SetupStateBody
import kotlinx.coroutines.delay

private const val STEPS = 3
private const val SLOW_MS = 8_000L
private const val MEANWHILE = "You can go back and link others meanwhile."

/**
 * Links one AI's plan: get the computer connected (once), then let it do the rest while we show how it's going.
 * [onAgain]: it was linked before and only needs a new sign-in; called when the person is done looking at the result.
 */
@Composable
internal fun ComputerFlow(hub: Hub, v: Vendor, switched: Boolean = false, onAgain: (() -> Unit)? = null, onBack: () -> Unit) {
    ComputerFirst(hub, v, onBack) { s ->
        if (v.addedLater && s.vendors.none { it.id == v.id }) {
            KeepAsking(hub, hub.relay.state.collectAsStateWithLifecycle().value)
            UpdateFirst(hub, v, s, onBack)
        } else LinkProgress(hub, v, s, switched, onAgain, onBack)
    }
}

/** [ready] once a computer is paired, answers, and lets this phone set it up. Until then, the one thing to do about it. */
@Composable
internal fun ComputerFirst(hub: Hub, v: Vendor, onBack: () -> Unit, onWithout: (() -> Unit)? = null, ready: @Composable (SetupStateBody) -> Unit) {
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val reach by hub.computer.reach.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    if (relay == RelayState.UNPAIRED) return ComputerPage(hub, onBack, onWithout)
    // While something is missing on the computer, keep looking so this moves on by itself.
    LaunchedEffect(reach) {
        while (reach == ComputerReach.SILENT || reach == ComputerReach.OLD) {
            hub.computer.refresh()
            hub.refreshAgents()
            delay(15_000)
        }
    }
    val s = setup
    when {
        reach == ComputerReach.SILENT -> Step(v, Scene.TERMINAL, 1, STEPS, "Start it on your computer", "Then this continues by itself.", onBack, bottom = {}) {
            BridgeCommand()
        }
        reach == ComputerReach.OLD -> Step(v, Scene.TERMINAL, 1, STEPS, "Update your computer", "Close the running command, then run this.", onBack, bottom = {}) {
            BridgeCommand("@latest")
        }
        s == null -> Step(v, Scene.TERMINAL, 1, STEPS, "Finding your computer…", onBack = onBack, bottom = {}) { Spinner(v) }
        s.control != "ok" -> ScanAgain(hub, v, onBack)
        else -> ready(s)
    }
}

/** An old pairing can't set up the computer yet; a new code settles that. */
@Composable
private fun ScanAgain(hub: Hub, v: Vendor, onBack: () -> Unit) {
    val scan = rememberScan(hub)
    var help by rememberSaveable { mutableStateOf(false) }
    if (help) {
        BackHandler { help = false }
        return ComputerHelp(scan) { help = false }
    }
    Step(v, Scene.SCAN, 1, STEPS, "Scan a new code", "Once, so this phone can set up your computer.", onBack, bottom = {
        BigButton(if (scan.working) "Connecting…" else "Scan the code", enabled = !scan.working, onClick = scan.start)
        QuietButton("It didn't work") { help = true }
    }) { Text(scan.problem ?: "No code? Type qr where the command runs.", color = if (scan.problem != null) Bad else Muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
}

@Composable
private fun LinkProgress(hub: Hub, v: Vendor, s: SetupStateBody, switched: Boolean, onAgain: (() -> Unit)?, onBack: () -> Unit) {
    val context = LocalContext.current
    val session = s.session
    val computer = s.computer ?: "your computer"
    val job = s.jobOf(v.id)
    val ahead = s.ahead(v.id)
    // Coming here is the request: start once, not again when the screen is redrawn.
    // A new session means the computer restarted and lost the job, so ask again.
    var asked by rememberSaveable(v.id, session) { mutableStateOf(false) }
    // Not once it has worked: a restart after that is no reason to sign in a third time.
    var renewed by rememberSaveable(v.id) { mutableStateOf(false) }
    // An earlier link may still be reported as done.
    var began by rememberSaveable(v.id) { mutableStateOf(false) }
    // Through the vendor's own tool, for a plan the usual sign-in doesn't take.
    var byTool by rememberSaveable(v.id) { mutableStateOf(false) }
    var toTool by rememberSaveable(v.id) { mutableStateOf(false) }
    val start = { if (onAgain != null) hub.computer.signInAgain(v.id) else hub.computer.link(v.id, anyPlan = byTool) }
    val running = job != null && job.step in RUNNING
    val mine = job?.takeIf { asked } ?: SetupJob(v.id, "checking")
    LaunchedEffect(asked, running, ahead != null) {
        if (renewed) return@LaunchedEffect
        if (!asked && !running && ahead == null) {
            start()
            asked = true
        } else if (running) {
            asked = true
        }
    }
    // The usual sign-in has to end first: the computer does one thing at a time for each agent.
    LaunchedEffect(toTool, running) {
        if (!toTool || running) return@LaunchedEffect
        toTool = false
        byTool = true
        start()
    }
    val anyPlan: @Composable ColumnScope.() -> Unit = {
        if (onAgain == null && !byTool && hub.computer.takesAnyPlan(v.id)) QuietButton("No Plus or Pro? Use Codex") {
            toTool = true
            if (running) hub.computer.cancel(v.id)
        }
    }
    val tool = if (byTool) "Codex" else v.name
    // Notices when the computer goes away in the middle.
    LaunchedEffect(Unit) {
        while (true) {
            delay(20_000)
            hub.computer.refresh()
        }
    }
    val cancel = {
        hub.computer.cancel(v.id)
        onBack()
    }
    val who = hub.computer.accountLine(v.id)
    var ask by rememberSaveable(v.id) { mutableStateOf(false) }
    var switching by rememberSaveable(v.id) { mutableStateOf(switched) }
    if (ask) {
        SwitchStep(v, computer, onBack = { ask = false }) {
            hub.computer.switchAccount(v.id)
            switching = true
            ask = false
        }
        return
    }
    LaunchedEffect(asked, mine.step) {
        if (onAgain == null || !asked) return@LaunchedEffect
        if (running) began = true else if (began && mine.step == "done") renewed = true
    }
    if (onAgain != null && renewed) {
        val ends = AgentNews.signIn(hub.computer.state.collectAsStateWithLifecycle().value, v.id)?.endsAt
        Step(v, Scene.DONE, 3, STEPS, "${v.name} is signed in", listOfNotNull(who, ends?.let { "Until around ${AgentNews.day(it)}" }).joinToString("\n").ifEmpty { null }, onAgain, bottom = { BigButton("Done", onClick = onAgain) })
        return
    }
    if (ahead != null) {
        val other = Vendors.byId(ahead.vendor)?.name ?: "Another agent"
        val why = when (ahead.step) {
            "sign_in" -> "It waits for you to sign in."
            "installing" -> "$computer is installing it."
            else -> "$computer is waiting for its first answer."
        }
        Step(v, Scene.TERMINAL, 2, STEPS, "$other is still linking", "$why\n${v.name} comes right after.", onBack, bottom = {
            QuietButton("Stop $other") { hub.computer.cancel(ahead.vendor) }
        }) { Spinner(v) }
        return
    }
    // What is on the computer is looked up again only when the link has ended.
    var installed by rememberSaveable(v.id) { mutableStateOf(false) }
    LaunchedEffect(mine.step) { if (mine.step == "installing") installed = true }
    val there = if (installed) "Now on $computer" else Places.tool(v, s)
    var slow by remember(mine.step) { mutableStateOf(false) }
    // An older computer can't go on with another one meanwhile.
    LaunchedEffect(mine.step) {
        delay(SLOW_MS)
        slow = s.jobs != null
    }
    when (mine.step) {
        "confirm_install" -> Step(
            v, Scene.TERMINAL, 2, STEPS, "Install $tool on $computer?", (if (byTool) "OpenAI's own tool, for every ChatGPT plan." else "It isn't there yet.") + " This runs there:", onBack = cancel,
            bottom = {
                BigButton("Install") { hub.computer.link(v.id, install = true) }
                QuietButton("Not now", onClick = cancel)
            },
        ) { CommandBox(mine.installs.orEmpty()) }
        "installing" -> Step(v, Scene.TERMINAL, 2, STEPS, "Installing $tool…", "On $computer. This can take a minute.", onBack, bottom = { QuietButton("Cancel", onClick = cancel) }) { Spinner(v) }
        "sign_in" -> {
            val url = signInUrl(v.id, mine.url)
            val code = mine.code
            if (url != null) {
                val other = "\nWrong account there? Sign out on that page first.".takeIf { switching }.orEmpty()
                SignInPage(v, "Sign in to ${v.name}", (if (code != null) "Paste this code on the page" else "Then come back here") + other, code, onBack, bottom = {
                    BigButton(if (code != null) "Copy code and open page" else "Open sign-in page") {
                        if (code != null) copy(context, code)
                        openUrl(context, url)
                    }
                    QuietButton("Cancel", onClick = cancel)
                })
            } else {
                val screen = screenUrl(hub.computer.state.collectAsStateWithLifecycle().value)
                SignInPage(v, "Sign in on $computer", "${v.name}'s page is open in its browser" + if (screen != null) ".\nFinish it there, then come back here" else "", null, onBack, bottom = {
                    if (screen != null) BigButton("Open $computer's screen") { openUrl(context, screen) }
                    anyPlan()
                    QuietButton("Cancel", onClick = cancel)
                })
            }
        }
        "testing", "done" -> Step(v, if (mine.step == "done") Scene.DONE else Scene.TERMINAL, 2, STEPS, "Saying hello to ${v.name}…", listOfNotNull(who ?: there, MEANWHILE.takeIf { slow }).joinToString("\n").ifEmpty { null }, onBack, bottom = { QuietButton("Cancel", onClick = cancel) }) { Spinner(v) }
        "failed", "cancelled" -> {
            val again = { start() }
            val page = blockedPage(v.id, mine.note)
            val asWho = who?.let { "Signed in as $it." }
            val switch: @Composable ColumnScope.() -> Unit = { if (hub.computer.canSwitch(v.id)) QuietButton("Use another account") { ask = true } }
            if (page != null) {
                Step(v, Scene.TERMINAL, 2, STEPS, "GitHub is blocking Copilot", listOfNotNull("Check your plan, and that Copilot CLI is on.", asWho).joinToString("\n"), onBack, bottom = {
                    BigButton("Open Copilot settings") { openUrl(context, page) }
                    QuietButton("Try again") { again() }
                    switch()
                }) { Spacer(Modifier.height(1.dp)) }
            } else {
                val note = mine.note?.takeIf { mine.step == "failed" }
                val problem = note?.let { Problems.of(v.id, v.name, it, linking = true).on(hub.computer.state.value?.computer) }?.takeIf { it.known }
                val title = problem?.title?.removeSuffix(".") ?: if (mine.step == "failed") "${v.name} isn't connected yet" else "Stopped"
                Step(v, Scene.TERMINAL, 2, STEPS, title, listOfNotNull(note?.takeIf { problem == null }?.let(Problems::tidy), asWho).joinToString("\n").ifEmpty { null }, onBack, bottom = {
                    BigButton("Try again") { again() }
                    anyPlan()
                    switch()
                }) { if (problem != null) FixSteps(problem.steps) else Spacer(Modifier.height(1.dp)) }
            }
        }
        else -> Step(v, Scene.TERMINAL, 2, STEPS, "Checking $computer…", there, onBack, bottom = { QuietButton("Cancel", onClick = cancel) }) { Spinner(v) }
    }
}

/** What the person can do about it, one thing at a time. */
@Composable
private fun FixSteps(steps: List<String>) {
    CardGroup {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            steps.forEachIndexed { i, s ->
                Row {
                    if (steps.size > 1) Text("${i + 1}.", color = Muted, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.width(24.dp))
                    Text(s, color = Ink, fontSize = 16.sp, lineHeight = 22.sp)
                }
            }
        }
    }
}

/** The same page for every agent that needs signing in: whose it is, what to do, and the code if there is one. */
@Composable
private fun SignInPage(v: Vendor, title: String, hint: String, code: String?, onBack: () -> Unit, wait: Boolean = true, bottom: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onBack)
    Page(onBack, bottom, centered = true) {
        VendorHeader(v, 128.dp)
        Spacer(Modifier.height(12.dp))
        Heading(title, hint)
        Spacer(Modifier.height(28.dp))
        if (code != null) CodeTiles(code) else if (wait) Spinner(v)
        Spacer(Modifier.height(12.dp))
    }
}

/** A code large enough to read across to another screen. A tap copies it. */
@Composable
private fun CodeTiles(code: String) {
    val context = LocalContext.current
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Copy") { copy(context, code) }.clearAndSetSemantics {
            text = AnnotatedString(code)
            onClick("Copy") { copy(context, code); true }
        },
        contentAlignment = Alignment.Center,
    ) {
        if (code.length > 10) Text(code, color = Ink, fontFamily = FontFamily.Monospace, fontSize = 22.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(12.dp))
        else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            for (c in code) {
                if (c == '-') Box(Modifier.size(10.dp, 2.dp).background(Muted))
                else Box(Modifier.weight(1f, fill = false).width(38.dp).heightIn(min = 54.dp).clip(RoundedCornerShape(12.dp)).background(Card), contentAlignment = Alignment.Center) {
                    Text("$c", color = Ink, fontFamily = FontFamily.Monospace, fontSize = 24.sp, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/** Before signing in with another account: it changes the computer too. */
@Composable
internal fun SwitchStep(v: Vendor, computer: String, onBack: () -> Unit, onContinue: () -> Unit) =
    SignInPage(v, "Use another ${v.name} account?", "This changes it on $computer too.", null, onBack, wait = false, bottom = {
        BigButton("Continue", onClick = onContinue)
        QuietButton("Not now", onClick = onBack)
    })

internal val RUNNING = setOf("checking", "installing", "sign_in", "testing")
