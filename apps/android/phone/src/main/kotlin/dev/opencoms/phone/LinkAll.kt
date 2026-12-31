package dev.opencoms.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentModeInfo
import dev.opencoms.protocol.AgentModes
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.SetupJob
import dev.opencoms.protocol.SetupStateBody
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.delay

/** How far one agent is in the first run, and so what its row offers. */
internal enum class LinkStep {
    READY,
    /** the computer is on it */
    WORKING,
    /** its turn comes by itself */
    NEXT,
    /** a sign-in page is waiting, on this phone or in the computer's browser */
    SIGN_IN, SIGN_IN_THERE,
    /** these wait for the person; AGREE has something to read before it links */
    AGREE, INSTALL, KEY, COMPUTER, CHOOSE, UPDATE, STOPPED;

    /** something is still going on, or about to */
    val moving: Boolean get() = this == WORKING || this == NEXT || this == SIGN_IN || this == SIGN_IN_THERE
}

/** What this first run has done so far. Kept while the person looks at one agent's own page. */
internal class LinkRun {
    /** already asked for once; a computer that restarted is asked again */
    var tried by mutableStateOf(emptySet<String>())
    /** the person has no computer at hand */
    var without by mutableStateOf(false)
    /** linked although there is something to know first ([Vendor.planNote]) */
    var agreed by mutableStateOf(emptySet<String>())
    /** null until the person picks one: then nothing is changed */
    var mode by mutableStateOf<String?>(null)
    /** the same for pages to fill in ([ScreenSwitch]) */
    var screens by mutableStateOf<Boolean?>(null)

    /** "Check again" was tapped, and the computer is still looking */
    var checking by mutableStateOf(false)

    /** It has looked: try again whatever is there now. What isn't would only ask to be installed again. */
    fun looked(s: SetupStateBody) {
        checking = false
        tried = s.vendors.filter { it.state == "not_installed" }.mapTo(HashSet()) { "${s.session} ${it.id}" }.intersect(tried)
    }

    fun triedOn(s: SetupStateBody?): Set<String> = if (s == null) emptySet() else tried.filter { it.startsWith(s.session + " ") }.mapTo(HashSet()) { it.substringAfter(' ') }
    fun trying(s: SetupStateBody, id: String) { tried = tried + "${s.session} $id" }
}

/** [setup]: what the computer says; null when there is none. */
internal fun linkStep(v: Vendor, connected: Boolean, setup: SetupStateBody?, tried: Set<String>, agreed: Set<String> = emptySet()): LinkStep {
    if (connected) return LinkStep.READY
    val job = setup?.jobOf(v.id)
    if (v.style == ApiStyle.FAMILY) {
        // One of them may be on its way already.
        val m = v.members.firstOrNull { setup?.jobOf(it.id)?.step in RUNNING }
        return if (m == null) LinkStep.CHOOSE else linkStep(m, false, setup, tried, agreed)
    }
    val key = v.style == ApiStyle.OPENAI_COMPAT || v.style == ApiStyle.ANTHROPIC
    if (key && v.plans == null) return LinkStep.KEY
    if (setup == null) return if (key) LinkStep.KEY else LinkStep.COMPUTER
    val state = setup.vendors.firstOrNull { it.id == v.id }?.state
    // It answers, but was made before this agent could be linked.
    if (state == null && (v.addedLater || v.style == ApiStyle.COMPUTER)) return LinkStep.UPDATE
    if (job != null && job.step in RUNNING) return when {
        job.step != "sign_in" -> LinkStep.WORKING
        signInUrl(v.id, job.url) != null -> LinkStep.SIGN_IN
        else -> LinkStep.SIGN_IN_THERE
    }
    return when {
        v.planNote != null && v.id !in agreed -> LinkStep.AGREE
        v.id !in tried -> LinkStep.NEXT
        // Linked, only the list of agents isn't here yet.
        state == "linked" || job?.step == "done" -> LinkStep.WORKING
        v.style != ApiStyle.COMPUTER && (state == "not_installed" || job?.step == "confirm_install") -> LinkStep.INSTALL
        else -> LinkStep.STOPPED
    }
}

/** Keeps the next one waiting. An answer, or a sign-in on this phone, needn't: only an older computer does one at a time. */
private fun holdsUp(j: SetupJob, s: SetupStateBody) = s.jobs == null || (j.step != "testing" && !(j.step == "sign_in" && signInUrl(j.vendor, j.url) != null))

/** One starts after the other, so no two pages open at once in the computer's browser. Those it calls linked come last: they usually turn up by themselves. */
internal fun nextToLink(steps: List<Pair<Vendor, LinkStep>>, setup: SetupStateBody): String? {
    if (setup.control != "ok" || setup.looking == true || setup.linking().any { holdsUp(it, setup) }) return null
    return steps.filter { it.second == LinkStep.NEXT }.map { it.first.id }.minByOrNull { id -> if (setup.vendors.any { it.id == id && it.state == "linked" }) 1 else 0 }
}

/** Those that can be asked how much they may do. One that is on Full auto was set that way by hand, so it's left alone. */
internal fun askable(modes: List<AgentModeInfo>, mine: Set<String>): List<AgentModeInfo> =
    modes.filter { it.agent in mine && !it.cantAsk && it.mode != AgentModes.FULL && AgentModes.ASK in it.offers && AgentModes.AUTO in it.offers }

/** Every picked agent on one page. They link one after another; a row asks only when it needs the person. */
@Composable
internal fun LinkAllScreen(hub: Hub, run: LinkRun, onBack: () -> Unit, onAgent: (id: String, now: Boolean) -> Unit, onNext: () -> Unit) {
    val picked by hub.picked.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val list = remember(picked) { Vendors.choices.filter { it.id in picked } }
    val on = remember(list, conns, agents, relay, setup) { list.filter { hub.isConnected(it.id) }.mapTo(HashSet()) { it.id } }
    val there = !run.without && list.any { it.id !in on && (it.plans != null || it.style == ApiStyle.COMPUTER || it.style == ApiStyle.FAMILY) }
    if (there) ComputerFirst(hub, Vendors.computer, onBack, onWithout = { run.without = true }) { LinkList(hub, run, list, on, it, relay, onBack, onAgent, onNext) }
    else LinkList(hub, run, list, on, setup?.takeIf { relay != RelayState.UNPAIRED && it.control == "ok" }, relay, onBack, onAgent, onNext)
}

@Composable
private fun LinkList(
    hub: Hub, run: LinkRun, list: List<Vendor>, on: Set<String>, setup: SetupStateBody?, relay: RelayState,
    onBack: () -> Unit, onAgent: (String, Boolean) -> Unit, onNext: () -> Unit,
) {
    val context = LocalContext.current
    KeepAsking(hub, relay)
    val steps = list.map { it to linkStep(it, it.id in on, setup, run.triedOn(setup), run.agreed) }
    val next = setup?.let { nextToLink(steps, it) }
    LaunchedEffect(next, setup?.session) {
        if (next == null || setup == null) return@LaunchedEffect
        // The list of agents may be on its way, with this one in it.
        delay(1_200)
        hub.computer.link(next)
        run.trying(setup, next)
    }
    LaunchedEffect(run.checking, setup?.looking) { if (run.checking && setup != null && setup.looking != true) run.looked(setup) }
    LaunchedEffect(setup?.job, setup?.jobs) { if (setup?.job?.step == "done") hub.refreshAgents() }

    val moving = steps.any { it.second.moving }
    val ready = steps.count { it.second == LinkStep.READY }
    val agents by hub.agents.collectAsStateWithLifecycle()
    val approvals by hub.approvals.state.collectAsStateWithLifecycle()
    LaunchedEffect(ready) { if (ready > 0) hub.approvals.refresh() }
    val vendors = list.flatMap { v -> v.members.map { it.id } + v.id }
    val modes = askable(approvals?.modes.orEmpty(), agents.filter { it.vendor.orEmpty() in vendors }.mapTo(HashSet()) { it.id })
    val computer = setup?.computer ?: "your computer"

    Page(onBack, bottom = {
        if (!moving && ready > 0) BigButton("Next: your watch") {
            run.mode?.let { m -> modes.forEach { if (it.mode != m) hub.approvals.choose(it.agent, m) } }
            run.screens?.let { on -> hub.screens.turn(hub.contacts().filter { it.kind in vendors && ScreenSwitch.fits(it.kind) }.map { it.id }, on) }
            onNext()
        } else QuietButton("Skip for now", onClick = onNext)
    }) {
        Progress(1, 3)
        when {
            ready == list.size -> Heading(if (ready == 1) "${list[0].name} is linked" else "All linked", if (ready == 1) "You can talk to it now" else "You can talk to them now")
            moving -> Heading("Linking your agents", "Through $computer")
            setup == null && ready == 0 -> Heading("Connect your agents", "A key works without a computer")
            else -> Heading("Almost there", "The rest needs you")
        }
        Spacer(Modifier.height(24.dp))
        CardGroup {
            steps.forEachIndexed { i, (v, step) ->
                if (i > 0) RowDivider()
                // Of a family, the one that is being linked.
                val id = if (v.style == ApiStyle.FAMILY && step != LinkStep.CHOOSE) v.members.firstOrNull { setup?.jobOf(it.id)?.step in RUNNING }?.id ?: v.id else v.id
                val job = setup?.jobOf(id)
                ListRow(v.name, if (step == LinkStep.AGREE) v.planNote else line(step, job, computer), onClick = { onAgent(v.id, false) }, leading = { AiBadge(Brands.of(v.id), "idle", Modifier.size(52.dp)) }) {
                    when (step) {
                        LinkStep.READY -> Box(Modifier.size(24.dp).clip(CircleShape).background(Good), contentAlignment = Alignment.Center) { Icon(Glyph.CHECK, Bg, 14.dp) }
                        LinkStep.WORKING, LinkStep.SIGN_IN_THERE -> CircularProgressIndicator(color = Brand, trackColor = Hairline, strokeWidth = 3.dp, modifier = Modifier.size(24.dp))
                        LinkStep.NEXT -> {}
                        LinkStep.SIGN_IN -> Do("Sign in") {
                            // A code has to be seen; without one the page is all there is.
                            if (job?.code == null) signInUrl(id, job?.url)?.let { openUrl(context, it) } else onAgent(id, true)
                        }
                        LinkStep.AGREE -> Do("Link") { run.agreed = run.agreed + v.id }
                        LinkStep.INSTALL -> Do("Install") { onAgent(id, true) }
                        LinkStep.KEY -> Do("Add key") { onAgent(id, false) }
                        LinkStep.COMPUTER -> Do("Connect") { run.without = false }
                        LinkStep.CHOOSE -> Do("Choose") { onAgent(id, false) }
                        // Its page links by itself after the update, so one with a note shows that first.
                        LinkStep.UPDATE -> Do("Update") { onAgent(id, v.planNote == null || v.id in run.agreed) }
                        LinkStep.STOPPED -> Do("Try again") { onAgent(id, true) }
                    }
                    if (step != LinkStep.READY) {
                        Spacer(Modifier.width(12.dp))
                        Icon(Glyph.MORE, Muted, 18.dp)
                    }
                }
            }
        }
        if (!moving && setup != null && steps.any { it.second == LinkStep.STOPPED || it.second == LinkStep.INSTALL }) {
            Spacer(Modifier.height(16.dp))
            // Something may have been installed or signed in there meanwhile.
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (setup.looking == true) CircularProgressIndicator(color = Brand, trackColor = Hairline, strokeWidth = 3.dp, modifier = Modifier.padding(8.dp).size(24.dp))
                else SoftButton("Check again", glyph = Glyph.AGAIN) { hub.computer.look(); run.checking = true }
            }
        }
        if (!moving && ready > 0 && modes.isNotEmpty()) BeforeThey(if (modes.size == 1) agents.firstOrNull { it.id == modes[0].agent }?.let { a -> list.firstOrNull { it.id == a.vendor }?.name ?: a.name } else null, modes, run)
        if (!moving && ready > 0) ScreensChoice(run.screens ?: ScreenSwitch.AT_FIRST, picture = true) { run.screens = it }
        Spacer(Modifier.height(24.dp))
    }
}

private fun line(step: LinkStep, job: SetupJob?, computer: String): String = when (step) {
    LinkStep.READY -> "Ready"
    LinkStep.WORKING -> when (job?.step) {
        "checking" -> "Checking…"
        "installing" -> "Installing…"
        else -> "Saying hello…"
    }
    LinkStep.NEXT -> "Next"
    LinkStep.SIGN_IN -> "Not signed in yet"
    LinkStep.SIGN_IN_THERE -> "Sign in on $computer. Its browser shows the page."
    LinkStep.AGREE -> "Not linked yet"
    LinkStep.INSTALL -> "Not on $computer yet"
    LinkStep.KEY -> "Needs a key"
    LinkStep.COMPUTER -> "Needs your computer"
    LinkStep.CHOOSE -> "There are several"
    LinkStep.UPDATE -> "Needs a newer OpenComs there"
    LinkStep.STOPPED -> "Not linked yet"
}

@Composable
private fun Do(label: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 40.dp).clip(CircleShape).background(Brand.copy(alpha = 0.14f)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Brand, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
}

/** Asked once for all of them. Full auto stays on each agent's own page, with its warning. Nothing changes before "Next". */
@Composable
private fun BeforeThey(only: String?, modes: List<AgentModeInfo>, run: LinkRun) {
    // What the computer uses now; none when they differ.
    val mode = run.mode ?: modes.map { it.mode }.distinct().singleOrNull()
    Spacer(Modifier.height(16.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).padding(16.dp)) {
        Text(if (only == null) "Before they act" else "Before $only acts", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(12.dp))
        Choice(listOf(AgentModes.ASK to "Ask me", AgentModes.AUTO to "Auto"), mode, fill = Hairline, on = Brand, onInk = Bg) { run.mode = it }
        Spacer(Modifier.height(12.dp))
        val line = when {
            mode == null -> "Each keeps its own"
            mode != AgentModes.AUTO -> "You decide each time"
            only == null -> "Their own safety check decides"
            else -> "Its own safety check decides"
        }
        Text(line, color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
    }
}
