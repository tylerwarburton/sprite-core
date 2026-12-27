package dev.opencoms.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.SetupJob
import kotlinx.coroutines.delay

private const val STEPS = 3

/** Links one AI's plan: get the computer connected (once), then let it do the rest while we show how it's going. */
@Composable
internal fun ComputerFlow(hub: Hub, v: Vendor, switched: Boolean = false, onBack: () -> Unit) {
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val reach by hub.computer.reach.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    var step by rememberSaveable(v.id) { mutableIntStateOf(0) }
    if (relay == RelayState.UNPAIRED) {
        if (step == 0) {
            Step(v, Scene.TERMINAL, 0, STEPS, "Run this on your computer", "Just once. The rest happens here.", onBack, bottom = { BigButton("Done") { step = 1 } }) {
                BridgeCommand()
            }
        } else {
            ScanStep(hub, v, 1, STEPS) { step = 0 }
        }
        return
    }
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
        s.control != "ok" -> ScanStep(hub, v, 1, STEPS, "Scan a new code", "Once, so this phone can set up your computer.", onBack)
        v.addedLater && s.vendors.none { it.id == v.id } -> {
            KeepAsking(hub, relay)
            UpdateFirst(hub, v, s, onBack)
        }
        else -> LinkProgress(hub, v, s.session, s.job, s.computer ?: "your computer", switched, onBack)
    }
}

@Composable
private fun LinkProgress(hub: Hub, v: Vendor, session: String, job: SetupJob?, computer: String, switched: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    // Coming here is the request: start once, not again when the screen is redrawn.
    // A new session means the computer restarted and lost the job, so ask again.
    var asked by rememberSaveable(v.id, session) { mutableStateOf(false) }
    val running = job != null && job.step in RUNNING
    val mine = job?.takeIf { it.vendor == v.id && asked } ?: SetupJob(v.id, "checking")
    LaunchedEffect(asked, running) {
        if (!asked && !running) {
            hub.computer.link(v.id)
            asked = true
        } else if (job?.vendor == v.id) {
            asked = true
        }
    }
    // Notices when the computer goes away in the middle.
    LaunchedEffect(Unit) {
        while (true) {
            delay(20_000)
            hub.computer.refresh()
        }
    }
    val cancel = {
        hub.computer.cancel()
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
    if (running && job?.vendor != v.id) {
        val other = Vendors.byId(job?.vendor)?.name ?: "another agent"
        Step(v, Scene.TERMINAL, 2, STEPS, "Finishing $other first", onBack = onBack, bottom = { QuietButton("Cancel $other") { hub.computer.cancel() } }) { Spinner(v) }
        return
    }
    when (mine.step) {
        "confirm_install" -> Step(
            v, Scene.TERMINAL, 2, STEPS, "Install ${v.name} on $computer?", "This runs there:", onBack = cancel,
            bottom = {
                BigButton("Install") { hub.computer.link(v.id, install = true) }
                QuietButton("Not now", onClick = cancel)
            },
        ) { CommandBox(mine.installs.orEmpty()) }
        "installing" -> Step(v, Scene.TERMINAL, 2, STEPS, "Installing ${v.name}…", "On $computer. This can take a minute.", onBack, bottom = { QuietButton("Cancel", onClick = cancel) }) { Spinner(v) }
        "sign_in" -> {
            val url = signInUrl(v.id, mine.url)
            val code = mine.code
            if (url != null) {
                val how = if (code != null) "Copy this code, then enter it on the page." else "Then come back here."
                val other = "\nWrong account there? Sign out on that page first.".takeIf { switching }.orEmpty()
                Step(v, Scene.SIGN_IN, 2, STEPS, "Sign in to ${v.name}", how + other, onBack, bottom = {
                    BigButton("Open sign-in page") { openUrl(context, url) }
                    QuietButton("Cancel", onClick = cancel)
                }) { if (code != null) CommandBox(code) else Spinner(v) }
            } else {
                Step(v, Scene.SIGN_IN, 2, STEPS, "Sign in on $computer", "${v.name}'s page is open in its browser.", onBack, bottom = { QuietButton("Cancel", onClick = cancel) }) { Spinner(v) }
            }
        }
        "testing", "done" -> Step(v, Scene.DONE, 2, STEPS, "Saying hello to ${v.name}…", who, onBack, bottom = { QuietButton("Cancel", onClick = cancel) }) { Spinner(v) }
        "failed", "cancelled" -> {
            val again = { hub.computer.link(v.id) }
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
                    switch()
                }) { if (problem != null) FixSteps(problem.steps) else Spacer(Modifier.height(1.dp)) }
            }
        }
        else -> Step(v, Scene.TERMINAL, 2, STEPS, "Checking $computer…", onBack = onBack, bottom = { QuietButton("Cancel", onClick = cancel) }) { Spinner(v) }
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

/** Before signing in with another account: it changes the computer too. */
@Composable
internal fun SwitchStep(v: Vendor, computer: String, onBack: () -> Unit, onContinue: () -> Unit) =
    Step(v, Scene.SIGN_IN, 2, STEPS, "Use another ${v.name} account?", "This changes it on $computer too.", onBack, bottom = {
        BigButton("Continue", onClick = onContinue)
        QuietButton("Not now", onClick = onBack)
    })

private val RUNNING = setOf("checking", "installing", "sign_in", "testing")
