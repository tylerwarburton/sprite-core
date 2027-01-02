package dev.opencoms.phone

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentModel
import dev.opencoms.protocol.AgentModels
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.SignInInfo
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- onboarding

private val allLogos = listOf("claude", "chatgpt", "gemini", "grok")

/** A watch with the AIs' logos taking turns on its face. */
@Composable
private fun WatchHero(kinds: List<String>, size: Dp, words: String? = null) {
    var i by remember(kinds) { mutableIntStateOf(0) }
    LaunchedEffect(kinds) {
        while (kinds.size > 1) {
            delay(2200)
            i = (i + 1) % kinds.size
        }
    }
    Box(Modifier.size(size * 0.9f, size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = this.size.height * 0.33f
            val c = Offset(this.size.width / 2, this.size.height / 2)
            // strap, side button, case, face
            drawRoundRect(Card, Offset(c.x - r * 0.62f, 0f), Size(r * 1.24f, this.size.height), CornerRadius(r * 0.3f))
            drawRoundRect(Color(0xFF4A5464), Offset(c.x + r * 0.98f, c.y - r * 0.2f), Size(r * 0.17f, r * 0.4f), CornerRadius(r * 0.06f))
            drawCircle(Color(0xFF39424F), r * 1.07f, c)
            drawCircle(Color(0xFF07090C), r * 0.97f, c)
        }
        Crossfade(words ?: "", animationSpec = tween(400), label = "words") { said ->
            Box(Modifier.size(size * 0.54f), contentAlignment = Alignment.Center) {
                if (said.isEmpty()) Crossfade(kinds.getOrNull(i) ?: "claude", animationSpec = tween(500), label = "logo") { AiBadge(Brands.of(it), "listening", Modifier.fillMaxSize()) }
                else Text(said, color = Ink, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun WelcomeScreen(onStart: () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        WatchHero(allLogos, 260.dp)
        Spacer(Modifier.height(36.dp))
        Text("OpenComs", color = Ink, fontSize = 36.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        Text("Your agents, on your wrist", color = Muted, fontSize = 17.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.weight(1f))
        BigButton("Get started", onClick = onStart)
        PRIVACY_POLICY?.let { page ->
            val context = LocalContext.current
            QuietButton("Privacy policy") { openUrl(context, page) }
        }
        Spacer(Modifier.height(12.dp))
    }
}

/** Every agent at a glance. What each one takes comes later, when it's linked. */
@Composable
internal fun PickScreen(hub: Hub, onBack: () -> Unit, onNext: () -> Unit) {
    var sel by remember { mutableStateOf(hub.picked.value) }
    Page(onBack, bottom = {
        BigButton("Continue", enabled = sel.isNotEmpty()) {
            hub.setPicked(sel)
            onNext()
        }
    }) {
        Progress(0, 3)
        Heading("Which agents do you use?")
        Spacer(Modifier.height(24.dp))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (row in Vendors.choices.chunked(3)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (v in row) AgentTile(v, v.id in sel, Modifier.weight(1f)) { on -> sel = if (on) sel + v.id else sel - v.id }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun AgentTile(v: Vendor, on: Boolean, modifier: Modifier, onChange: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier.fillMaxHeight().heightIn(min = 128.dp).clip(shape).background(Card).background(if (on) Brand.copy(alpha = 0.12f) else Color.Transparent)
            .border(2.dp, if (on) Brand else Color.Transparent, shape).toggleable(on, role = Role.Checkbox, onValueChange = onChange),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.padding(horizontal = 6.dp, vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            AiBadge(Brands.of(v.id), "idle", Modifier.size(60.dp))
            Spacer(Modifier.height(8.dp))
            Text(v.name, color = Ink, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        }
        if (on) Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(20.dp).clip(CircleShape).background(Brand), contentAlignment = Alignment.Center) { Icon(Glyph.CHECK, Bg, 12.dp) }
    }
}

/** How this AI can be connected, before tapping it. */
@Composable
internal fun WayTags(v: Vendor) {
    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        v.ways.forEach { Pill(it.label, if (it == Way.PLAN) Brand else Muted) }
        if (v.untested) Pill("Not tested yet", Muted)
    }
}

/** Several products with one name: which one is meant. Each is set up, and unlinked, on its own. */
@Composable
internal fun FamilyScreen(hub: Hub, v: Vendor, onBack: () -> Unit, onPick: (String) -> Unit) {
    val conns by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val relayState by hub.relay.state.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val on = remember(conns, agents, relayState, setup) { v.members.filter { hub.isConnected(it.id) } }
    KeepAsking(hub, relayState)
    Page(onBack) {
        VendorHeader(v, 88.dp)
        Heading("Which ${v.name}?", "Each one has its own account")
        Spacer(Modifier.height(20.dp))
        CardGroup {
            v.members.forEachIndexed { i, m ->
                if (i > 0) RowDivider()
                ListRow(m.name, m.about, onClick = { onPick(m.id) }, leading = { AiBadge(Brands.of(m.id), "idle", Modifier.size(52.dp)) }, below = {
                    when {
                        m in on -> {}
                        m.style == ApiStyle.SOON -> Box(Modifier.padding(top = 4.dp)) { Pill(if (m.id == Vendors.msCopilot.id) "Can't be connected" else "Not yet", Muted) }
                        m.untested && setup?.vendors?.any { it.id == m.id } != true -> Box(Modifier.padding(top = 4.dp)) { Pill("Not yet", Muted) }
                        else -> WayTags(m)
                    }
                }) { RowStatus(m in on) }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ---------------------------------------------------------------- setting up one AI

/** While nothing is chosen, the computer's own settings count. */
internal const val USUAL = "Same as on your computer"

@Composable
internal fun SetupScreen(hub: Hub, v: Vendor, onBack: () -> Unit, withPlan: Boolean = false, again: Boolean = false, onSkip: (() -> Unit)? = null, onReach: ((String) -> Unit)? = null, onDone: () -> Unit) {
    if (v.id == Vendors.computer.id) return ComputerSetup(hub, v, onBack, onDone)
    if (v.style == ApiStyle.COMPUTER) return LocalAgentScreen(hub, v, onBack, onReach, onDone)
    if (v.style == ApiStyle.SOON) return NotAvailable(v, onBack)
    // Pairing or updating a computer isn't enough for this one, so don't start what can't be finished.
    val reported by hub.computer.state.collectAsStateWithLifecycle()
    if (v.untested && reported?.vendors?.any { it.id == v.id } != true) return NotAvailable(v, onBack)
    // Subscription first (recommended), API key as the fallback.
    var mode by rememberSaveable(v.id) { mutableStateOf(if (v.plans == null) "key" else if (again) "again" else if (withPlan) "sub" else "choose") }
    val conns by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val relayState by hub.relay.state.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val sub = remember(agents, relayState, setup) { hub.subscriptionAgent(v.id) }
    val keyConn = conns.firstOrNull { it.vendor == v.id }
    val job = setup?.jobOf(v.id)
    // the agent whose model or thinking is being chosen
    var tuning by remember(v.id) { mutableStateOf<Pair<String, Tune>?>(null) }
    when {
        mode == "ask-switch" -> SwitchStep(v, setup?.computer ?: "your computer", onBack = { mode = "choose" }) {
            hub.computer.switchAccount(v.id)
            mode = "switching"
        }
        mode == "again" -> ComputerFlow(hub, v, onAgain = if (again) onDone else ({ mode = "choose" }), onBack = if (again) onBack else ({ mode = "choose" }))
        // Until the new account has answered; the old one may still be listed.
        mode == "switching" && !(sub != null && job?.step == "done") -> ComputerFlow(hub, v, switched = true, onBack = { mode = "choose" })
        sub != null -> {
            // Older computers can't unlink one AI, only the whole computer.
            val one = setup?.control == "ok"
            val who = setup?.let { accountLine(it, v.id) }
            val approvals by hub.approvals.state.collectAsStateWithLifecycle()
            // A newly linked agent isn't in what the computer said before.
            LaunchedEffect(sub.id) { hub.approvals.refresh() }
            val modes = if (one) agents.filter { it.vendor == v.id }.mapNotNull { a -> approvals?.modes?.firstOrNull { it.agent == a.id }?.let { it to if (a.id == sub.id) v.name else a.name } } else emptyList()
            val first = modes.firstOrNull()
            val models by hub.models.state.collectAsStateWithLifecycle()
            val choosing by hub.models.choosing.collectAsStateWithLifecycle()
            LaunchedEffect(sub.id) { hub.models.refresh() }
            val mine = if (one) agents.filter { it.vendor == v.id }.map { a -> (if (a.id == sub.id) v.name else a.name) to a.id } else emptyList()
            fun modelsOf(agent: String) = models?.agents?.firstOrNull { it.agent == agent }?.let { m -> choosing[agent]?.let { m.copy(model = it.model, effort = it.effort) } ?: m }
            val open = tuning?.let { t -> mine.firstOrNull { it.second == t.first }?.let { (name, id) -> modelsOf(id)?.let { Triple(name, it, t.second) } } }
            if (open != null) return TunePage(open.first, open.second, open.third, USUAL, onBack = { tuning = null }) { model, effort ->
                hub.models.choose(open.second.agent, model, effort)
                tuning = null
            }
            if (mode == "mode" && first != null) return ModeStep(hub, v, first.first, first.second, onBack = { mode = "sub" }, onDone = onDone)
            val tools = if (one) agents.filter { it.vendor == v.id }.firstNotNullOfOrNull { a -> approvals?.tools?.firstOrNull { it.agent == a.id } } else null
            val links = if (one) agents.filter { it.vendor == v.id }.firstNotNullOfOrNull { a -> approvals?.connections?.firstOrNull { it.agent == a.id } } else null
            if (mode == "tools" && tools != null) return ToolsScreen(hub, tools, v.name, links) { mode = "sub" }
            if (mode == "tools" && links != null) return ConnectionsScreen(hub, links, v.name, approvals?.modes?.firstOrNull { it.agent == links.agent }) { mode = "sub" }
            // Just linked: how much it may do by itself is the last step.
            val fresh = mode == "sub" && first != null
            Connected(v, who ?: "Your ${v.name} plan", if (one) "Remove ${v.name}" else "Unlink my computer", onBack, onDone, next = { mode = "mode" }.takeIf { fresh }, extra = {
                if (!fresh) {
                    if (models != null) mine.forEach { (name, id) ->
                        val info = modelsOf(id)
                        if (info != null) ModelCard(name, info, USUAL) { tuning = id to it } else ModelNote("$name uses the model set on your computer")
                    }
                    modes.forEach { (info, name) -> ModeCard(hub, info.agent, name) }
                    if (tools?.acts != null) ActsCard(hub, tools, v.name)
                    else if (one && modes.isEmpty() && approvals != null) NoModeCard(v.name, noModeLine(sub.id, cantAsk = tools != null), warn = tools != null)
                }
                if (one) ScreensCard(hub, v.id, picture = fresh)
                if (one) DeviceUseCard(hub, v.id)
                if (tools != null) ToolsCard(tools, v.name) { mode = "tools" }
                else if (links != null && !fresh) ConnectionsCard(links) { mode = "tools" }
                if (!fresh && onReach != null) ReachCard(hub, v, onReach)
                // An older computer doesn't say, and couldn't do it.
                val signIn = AgentNews.signIn(setup, v.id).takeIf { one && !fresh }
                if (signIn != null) {
                    signIn.endsAt?.let {
                        Spacer(Modifier.height(16.dp))
                        Text("Signed in until around ${AgentNews.day(it)}", color = if (signIn.state == SignInInfo.ENDING) Warn else Muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    }
                    Middle { QuietButton("Sign in again") { mode = "again" } }
                }
                if (one && hub.computer.canSwitch(v.id)) Middle { QuietButton("Use another account") { mode = "ask-switch" } }
            }) {
                if (one) hub.computer.unlink(v.id) else hub.unpair()
                mode = "choose"
            }
        }
        keyConn != null && mode != "sub" -> {
            var found by remember(keyConn.apiKey) { mutableStateOf<List<AgentModel>>(emptyList()) }
            LaunchedEffect(keyConn.apiKey) { DirectBackend.models(v, keyConn.apiKey).onSuccess { found = it } }
            val info = AgentModels(v.id, keyConn.model, keyConn.effort, found.ifEmpty { listOf(DirectBackend.model(keyConn.model)) })
            // Connected before there was a choice: the vendor's own level counts until one is made.
            val open = tuning
            if (open != null) return TunePage(v.name, info, open.second, "Standard".takeIf { open.second == Tune.THINKING }, onBack = { tuning = null }) { model, effort ->
                hub.tune(v.id, model ?: keyConn.model, effort)
                tuning = null
            }
            Connected(v, "API key", "Remove ${v.name}", onBack, onDone, extra = {
                ModelCard(v.name, info, "Standard") { tuning = v.id to it }
                NoModeCard(v.name, ONLY_CHATS)
                ScreensCard(hub, v.id)
                if (onReach != null) ReachCard(hub, v, onReach)
            }) { hub.disconnect(v.id) }
        }
        mode == "choose" -> Page(onBack, centered = true, bottom = { QuietButton("Skip for now", onClick = onSkip ?: onDone) }) {
            VendorHeader(v, 112.dp)
            Heading(if (AgentNews.signIn(setup, v.id)?.state == SignInInfo.ENDED) "${v.name} is signed out" else "Connect ${v.name}")
            Spacer(Modifier.height(28.dp))
            val here = setup?.let { Places.tool(v, it) }
            OptionCard("Use my ${v.name} plan", listOfNotNull("${v.plans}, through your computer", here).joinToString("\n"), recommended = true) { mode = "sub" }
            if (v.style != ApiStyle.SUBSCRIPTION_ONLY) {
                Spacer(Modifier.height(12.dp))
                OptionCard("Use an API key", if (v.freeKey) "Free, with limits" else "Billed separately") { mode = "key" }
            }
            v.planNote?.let {
                Spacer(Modifier.height(20.dp))
                Text(it, color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
        }
        mode == "sub" -> ComputerFlow(hub, v, onBack = if (withPlan) onBack else ({ mode = "choose" }))
        else -> KeySetup(hub, v, onBack = if (v.plans != null) ({ mode = "choose" }) else onBack)
    }
}

@Composable
private fun Middle(content: @Composable () -> Unit) = Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { content() }

@Composable
internal fun VendorHeader(v: Vendor, size: Dp) {
    Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
        AiBadge(Brands.of(v.id, v.name), "idle", Modifier.size(size))
    }
}

internal fun accentOf(v: Vendor) = Color(Brands.of(v.id, v.name).accent)

@Composable
private fun Picture(scene: Scene, v: Vendor) {
    Illustration(scene, accentOf(v), Modifier.fillMaxWidth().height(232.dp).clip(RoundedCornerShape(24.dp)).background(Card).padding(28.dp))
}

/** One step: whose setup this is, how far along, a looping drawing, a short title, the controls. */
@Composable
internal fun Step(
    v: Vendor, scene: Scene, index: Int, total: Int, title: String, hint: String? = null, onBack: () -> Unit,
    bottom: @Composable ColumnScope.() -> Unit, content: @Composable ColumnScope.() -> Unit = {},
) {
    BackHandler(onBack = onBack)
    Page(onBack, bottom) {
        VendorHeader(v, 64.dp)
        Progress(index, total, accentOf(v))
        Spacer(Modifier.height(8.dp))
        Picture(scene, v)
        Spacer(Modifier.height(24.dp))
        Heading(title, hint)
        Spacer(Modifier.height(20.dp))
        content()
    }
}

@Composable
internal fun Connected(v: Vendor, how: String, unlink: String, onBack: () -> Unit, onDone: () -> Unit, next: (() -> Unit)? = null, extra: @Composable () -> Unit = {}, onDisconnect: () -> Unit) {
    Page(onBack, centered = true, bottom = {
        BigButton(if (next != null) "Next" else "Done", onClick = next ?: onDone)
        // Not in the moment it was just linked.
        if (next == null) {
            Spacer(Modifier.height(4.dp))
            QuietButton(unlink, Bad, onDisconnect)
        }
    }) {
        // Its logo with a tick says it all.
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            VendorHeader(v, 148.dp)
            Box(
                Modifier.padding(start = 92.dp, top = 92.dp).size(44.dp).clip(CircleShape).background(Bg).padding(4.dp).clip(CircleShape).background(Good),
                contentAlignment = Alignment.Center,
            ) { Icon(Glyph.CHECK, Bg, 20.dp) }
        }
        Spacer(Modifier.height(12.dp))
        Heading("${v.name} connected", how)
        extra()
    }
}

@Composable
private fun NotAvailable(v: Vendor, onBack: () -> Unit) {
    Page(onBack, centered = true, bottom = { BigButton("OK", onClick = onBack) }) {
        VendorHeader(v, 112.dp)
        Heading(v.name, v.noPlanNote ?: "Can't be connected yet")
    }
}

@Composable
private fun OptionCard(title: String, detail: String?, recommended: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(Card)
            .border(1.dp, if (recommended) Brand.copy(alpha = 0.6f) else Color.Transparent, shape).clickable(onClick = onClick).padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (recommended) {
                Pill("Recommended", Brand)
                Spacer(Modifier.height(4.dp))
            }
            Text(title, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            if (detail != null) Text(detail, color = Muted, fontSize = 14.sp)
        }
        Icon(Glyph.NEXT, Muted, 18.dp)
    }
}

/**
 * The command that starts OpenComs on a computer. PowerShell runs `npx` as a script, which Windows blocks
 * unless its owner allowed scripts; `npx.cmd` works there and in Command Prompt, but only exists on Windows.
 */
@Composable
internal fun BridgeCommand(version: String = "") {
    CommandBox("npx.cmd opencoms$version", "Windows")
    Spacer(Modifier.height(10.dp))
    CommandBox("npx opencoms$version", "Mac or Linux")
}

@Composable
internal fun ColumnScope.Spinner(v: Vendor) {
    CircularProgressIndicator(color = accentOf(v), trackColor = Hairline, modifier = Modifier.align(Alignment.CenterHorizontally).size(36.dp))
}

@Composable
internal fun CommandBox(command: String, label: String? = null) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF07090C)).border(1.dp, Hairline, RoundedCornerShape(16.dp))
            .clickable(onClickLabel = "Copy") {
                copy(context, command)
                copied = true
            }.padding(horizontal = 18.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (label != null) Text(label, color = Muted, fontSize = 14.sp)
            Text(command, color = Ink, fontFamily = FontFamily.Monospace, fontSize = 15.sp)
        }
        Spacer(Modifier.width(12.dp))
        Icon(if (copied) Glyph.CHECK else Glyph.COPY, if (copied) Good else Brand, 18.dp)
        Spacer(Modifier.width(6.dp))
        Text(if (copied) "Copied" else "Copy", color = if (copied) Good else Brand, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun KeySetup(hub: Hub, v: Vendor, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by rememberSaveable(v.id) { mutableIntStateOf(0) }
    var key by remember(v.id) { mutableStateOf("") }
    var model by remember(v.id) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showAdvanced by remember { mutableStateOf(false) }
    if (step == 0) {
        Step(
            v, Scene.KEY, 0, 2, "Get a ${v.name} API key", if (v.plans == null) v.noPlanNote else if (v.freeKey) "Free, and separate from your plan" else "Billed separately from your plan", onBack = onBack,
            bottom = {
                BigButton("Open ${v.name}") {
                    openUrl(context, v.keyUrl)
                    step = 1
                }
                QuietButton("I have a key") { step = 1 }
            },
        )
        return
    }
    Step(v, Scene.PASTE, 1, 2, "Paste it here", onBack = { step = 0 }, bottom = {
        BigButton(if (busy) "Checking…" else "Connect", enabled = key.length > 8 && !busy) {
            busy = true
            error = null
            scope.launch {
                val res = DirectBackend.verify(v, key)
                res.onSuccess { picked -> hub.connect(Connection(v.id, key, model.ifBlank { picked }, effort = "low")) }
                res.onFailure { error = if (it is java.io.IOException) PhoneNet.line(context, v.name, it) else it.message ?: "Couldn't connect" }
                busy = false
            }
        }
        QuietButton(if (showAdvanced) "Pick the model for me" else "Choose a model") {
            showAdvanced = !showAdvanced
            if (!showAdvanced) model = ""
        }
    }) {
        OutlinedTextField(
            value = key, onValueChange = { key = it.trim(); error = null }, placeholder = { Text("${v.name} key", color = Muted) },
            singleLine = true, visualTransformation = PasswordVisualTransformation(), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
            trailingIcon = { TextButton(onClick = { readClipboard(context)?.let { key = it.trim(); error = null } }) { Text("Paste") } },
        )
        if (showAdvanced) {
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = model, onValueChange = { model = it.trim() }, placeholder = { Text("Model name", color = Muted) },
                singleLine = true, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
            )
        }
        val prefix = v.keyPrefix
        if (prefix != null && key.isNotEmpty() && !key.startsWith(prefix)) {
            Text("${v.name} keys usually start with $prefix", color = Warn, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        }
        error?.let { Text(it, color = Bad, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp)) }
    }
}

@Composable
private fun ComputerSetup(hub: Hub, v: Vendor, onBack: () -> Unit, onDone: () -> Unit) {
    val state by hub.relay.state.collectAsStateWithLifecycle()
    val reach by hub.computer.reach.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    KeepAsking(hub, state)
    when {
        state == RelayState.ONLINE && computerHealth(state, reach).first != Health.BAD ->
            Connected(v, if (agents.isEmpty()) "Looking for agents…" else agents.filter { it.kind != "mock" }.joinToString(" · ") { it.name }, "Unlink my computer", onBack, onDone, extra = {
                StartupCard(hub)
                AwakeCard(hub)
                AwayCard(hub)
            }) { hub.unpair() }
        state != RelayState.UNPAIRED -> ComputerAway(hub, v, onBack)
        else -> ComputerPage(hub, onBack)
    }
}

/** Nothing when the computer can't start OpenComs by itself, or is too old to say. */
@Composable
private fun StartupCard(hub: Hub) {
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val s = setup?.startup ?: return
    SwitchCard("Start with the computer", s.note ?: "OpenComs runs once you sign in there", s.on, warn = s.note != null) { hub.computer.startWithComputer(it) }
}

/** Nothing when that computer can't be kept awake from here. */
@Composable
private fun AwakeCard(hub: Hub) {
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val s = setup?.awake ?: return
    SwitchCard("Keep it awake", s.note ?: "While it's plugged in. Closing a laptop still puts it to sleep, and then your agents can't answer", s.on, warn = s.note != null) { hub.computer.keepAwake(it) }
}

/** The computer can't say that it stopped, so the phone looks. For one that is meant to be always on. */
@Composable
private fun AwayCard(hub: Hub) {
    // A relay on that computer goes away with it, and couldn't say.
    if (hub.relay.relayUrl?.startsWith("https://") != true) return
    val on by hub.away.on.collectAsStateWithLifecycle()
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        refused = !ok
        if (ok) hub.away.set(true)
    }
    val may = hub.notifier.allowed
    SwitchCard(
        "Tell me if it stops",
        if (refused || on && !may) "Allow notifications for OpenComs in your phone's settings" else "For a computer that is always on. Can take an hour or more",
        on, warn = refused || on && !may,
    ) {
        if (it && !may && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else hub.away.set(it)
    }
}

@Composable
private fun SwitchCard(title: String, line: String, on: Boolean, warn: Boolean, onChange: (Boolean) -> Unit) {
    Spacer(Modifier.height(24.dp))
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card)
            .toggleable(on, role = Role.Switch, onValueChange = onChange).padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(line, color = if (warn) Warn else Muted, fontSize = 14.sp, lineHeight = 19.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            on, null,
            colors = SwitchDefaults.colors(checkedThumbColor = Bg, checkedTrackColor = Brand, uncheckedThumbColor = Muted, uncheckedTrackColor = Card, uncheckedBorderColor = Muted),
        )
    }
}

/** Paired, but nothing answers there. It comes back by itself, or with a new code when the computer's key or pairing was replaced. */
@Composable
internal fun ComputerAway(hub: Hub, v: Vendor, onBack: () -> Unit) {
    val state by hub.relay.state.collectAsStateWithLifecycle()
    val problem by hub.relay.error.collectAsStateWithLifecycle()
    val trouble by hub.relay.trouble.collectAsStateWithLifecycle()
    val scan = rememberScan(hub)
    Step(
        v, Scene.TERMINAL, 1, 2, if (state == RelayState.CONNECTING) "Connecting…" else trouble?.title?.removeSuffix(".") ?: "Computer offline",
        scan.problem ?: trouble?.steps?.joinToString(" ") ?: problem ?: "Keep the command running",
        onBack = onBack, bottom = {
            QuietButton(if (scan.working) "Connecting…" else "Scan a new code") { if (!scan.working) scan.start() }
            QuietButton("Unlink and start over") { hub.unpair() }
        },
    ) { Spinner(v) }
}

// ---------------------------------------------------------------- watch

@Composable
internal fun WatchScreen(hub: Hub, onBack: () -> Unit, onboarding: Boolean, onFinish: () -> Unit) {
    val seen by hub.watches.all.collectAsStateWithLifecycle()
    val watches = seen.orEmpty()
    val best = watches.firstOrNull()?.link
    val name = watchName(watches.firstOrNull())
    val conns by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var sent by remember { mutableStateOf(false) }
    val buttons by hub.watchButtons.all.collectAsStateWithLifecycle()
    var buttonsOf by rememberSaveable { mutableStateOf<String?>(null) }
    watches.firstOrNull { it.id == buttonsOf }?.let { w ->
        WatchButtonsScreen(hub.watchButtons, w, onForget = { hub.watches.forget(w.id); buttonsOf = null }) { buttonsOf = null }
        return
    }
    LaunchedEffect(sent) {
        if (sent) {
            delay(5000)
            sent = false
        }
    }
    if (onboarding && best?.connected == true && hub.contacts().any { it.kind != "mock" }) return FirstHello(hub, onBack, onFinish)
    val kinds = remember(conns, agents) { hub.contacts().map { it.kind }.filter { it != "mock" }.ifEmpty { allLogos } }
    Page(onBack, centered = !onboarding, bottom = {
        val finish = if (onboarding) "Finish" else "Done"
        when (best) {
            WatchLink.NEARBY, WatchLink.ONLINE -> {
                BigButton(finish, onClick = onFinish)
            }
            WatchLink.NO_APP -> {
                BigButton(if (BuildConfig.PLAY) "Open Google Play" else "How to install it") { openUrl(context, watchAppPage()) }
                QuietButton("Later", onClick = onFinish)
            }
            WatchLink.LOST, WatchLink.SILENT, WatchLink.CHECKING, null -> {
                BigButton(if (best == WatchLink.LOST) "Reconnect" else "Open my watch's app") { openWatchCompanion(context) }
                QuietButton("Later", onClick = onFinish)
            }
        }
    }) {
        if (onboarding) Progress(2, 3)
        Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) { WatchHero(kinds, 240.dp) }
        when (best) {
            WatchLink.NEARBY -> Heading("$name connected", "Turn the dial to pick an agent.\nHold to talk, let go to send.")
            WatchLink.ONLINE -> Heading("$name connected", "It isn't near this phone.\nIt's connected over the internet.")
            WatchLink.CHECKING -> Heading("$name found", "Checking if it answers…")
            WatchLink.SILENT -> Heading("$name isn't answering", "Bring it near and open OpenComs on it.")
            WatchLink.LOST -> Heading("$name lost its connection", "Reconnect it in your watch's app.\nThe rest happens by itself.")
            WatchLink.NO_APP -> Heading("$name found", "Now install OpenComs on it.")
            null -> Heading("Connect your watch", if (seen == null) "Looking for it…" else "Pair it with this phone first.")
        }
        if (best?.connected == true) {
            Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TestHello(sent) {
                    hub.contacts().firstOrNull()?.let { hub.pingWatchAsAgent(it.id, it.name) }
                    sent = true
                }
            }
        }
        val only = watches.singleOrNull()?.takeIf { it.link != WatchLink.NO_APP }
        if (only != null) {
            val has = buttons[only.id].regular()
            // no page for a watch with nothing to change
            val some = buttons[only.id] == null || has.any { !it.fixed }
            Spacer(Modifier.height(24.dp))
            CardGroup {
                if (some) ListRow(
                    "Buttons", if (has.isEmpty()) "Open OpenComs on the watch to see them" else "${has.count { !it.fixed }} you can change",
                    onClick = { buttonsOf = only.id }, leading = { ButtonIcon(has.map { it.at }, Ink) },
                ) { Icon(Glyph.NEXT, Muted, 18.dp) }
                if (some) RowDivider()
                PartRow("Watch app", watchStatus(only, versionLabel, BuildConfig.BUILD)) { Tile(Glyph.WATCH) }
            }
            // Otherwise it's on the page of the buttons.
            if (!some && only.link == WatchLink.LOST) ForgetWatch { hub.watches.forget(only.id) }
        }
        if (watches.size > 1) {
            Spacer(Modifier.height(24.dp))
            CardGroup {
                watches.forEachIndexed { i, w ->
                    if (i > 0) RowDivider()
                    val install = w.link == WatchLink.NO_APP
                    ListRow(
                        w.name, watchLabel(w.link) + ((w.version as? WatchVersion.Is)?.let { " · ${it.about.version}" } ?: ""),
                        onClick = { if (install) openUrl(context, watchAppPage()) else buttonsOf = w.id },
                        leading = { Tile(Glyph.WATCH) },
                    ) {
                        when {
                            install -> Pill("Install", Brand)
                            w.link == WatchLink.LOST -> Box(Modifier.clip(CircleShape).clickable { openWatchCompanion(context) }) { Pill("Reconnect", Brand) }
                            w.link.connected -> RowStatus(true)
                        }
                        if (!install) {
                            Spacer(Modifier.width(8.dp))
                            Icon(Glyph.NEXT, Muted, 18.dp)
                        }
                    }
                }
            }
        }
    }
}

/** Setup ends with a real message from the watch, which this screen shows as it happens. */
@Composable
private fun FirstHello(hub: Hub, onBack: () -> Unit, onFinish: () -> Unit) {
    val items by hub.items.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    // What was said before this page doesn't count.
    val before = remember { hub.items.value.mapTo(HashSet()) { it.id } }
    val (said, answer) = remember(items) { firstHello(items.filterNot { it.id in before }) }
    val contacts = remember(conns, agents) { hub.contacts() }
    val contact = contacts.firstOrNull { it.id == said?.agent } ?: contacts.first()
    val worked = answer != null && answer.problem == null
    Page(onBack, bottom = { if (worked) BigButton("Start", onClick = onFinish) else QuietButton("Later", onClick = onFinish) }) {
        Progress(2, 3)
        Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) { WatchHero(listOf(contact.kind), 280.dp, answer?.text ?: said?.text) }
        if (worked) Heading("It works", "That was your first message") else Heading("Hold, talk, let go", "Say hello to ${contact.name} on your watch")
    }
}

/** The last thing said on the watch, and the answer to it once there is one. */
internal fun firstHello(items: List<ChatItem>): Pair<ChatItem?, ChatItem?> {
    val i = items.indexOfLast { it.fromUser && it.origin == Senders.WATCH }
    if (i < 0) return null to null
    return items[i] to items.drop(i + 1).firstOrNull { !it.fromUser && it.agent == items[i].agent && !it.isPart }
}

/** Right under the watch it goes to. */
@Composable
private fun TestHello(sent: Boolean, onSend: () -> Unit) {
    val color = if (sent) Good else Brand
    Row(
        Modifier.heightIn(min = 48.dp).clip(CircleShape).background(color.copy(alpha = 0.14f)).clickable(enabled = !sent, onClick = onSend)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (sent) Glyph.CHECK else Glyph.SEND, color, 16.dp)
        Spacer(Modifier.width(8.dp))
        Text(if (sent) "Sent! Check your watch" else "Send a test hello", color = color, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

/** Where the watch app comes from. Google Play doesn't allow its apps to send people to downloads elsewhere. */
internal fun watchAppPage(play: Boolean = BuildConfig.PLAY): String =
    if (play) "https://play.google.com/store/apps/details?id=${BuildConfig.APPLICATION_ID}" else INSTALL_DOC

private const val INSTALL_DOC = "https://github.com/tylerwarburton/sprite-core/blob/claude/project-thread-wgjjcl/docs/INSTALL.md"

internal fun openUrl(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

/** Google's code scanner: no camera permission, works on any phone with Play services. */
internal fun scanQr(context: Context, onResult: (String) -> Unit, onError: (String) -> Unit) {
    val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
        .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
        .build()
    com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { b -> b.rawValue?.let(onResult) ?: onError("Couldn't read that QR code.") }
        .addOnFailureListener { e -> onError("The scanner didn't open. Try again, or paste the link instead.") }
}

internal fun copy(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(android.content.ClipData.newPlainText("OpenComs", text))
}

internal fun readClipboard(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    return cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
}

/** Galaxy Wearable, Pixel Watch and Wear OS. Each must be under <queries> in the manifest too, or Android hides it from us. */
internal val WATCH_APPS = listOf("com.samsung.android.app.watchmanager", "com.google.android.apps.wear.companion", "com.google.android.wearable.app")

/** Only the watch's own app may bring back its Bluetooth link; Android has no way for others to do it. */
private fun openWatchCompanion(context: Context) {
    val pm = context.packageManager
    val launch = WATCH_APPS
        .firstNotNullOfOrNull { pm.getLaunchIntentForPackage(it) }
        ?: Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=wear%20os%20companion"))
    runCatching { context.startActivity(launch) }
}
