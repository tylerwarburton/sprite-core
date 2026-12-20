package dev.opencoms.phone

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Cast
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val Bg = Color(0xFF0E1116)
private val Card = Color(0xFF1A1F27)
private val Muted = Color(0xFF8B95A5)
private val Good = Color(0xFF68D391)
private val Warn = Color(0xFFF6AD55)
private val Bad = Color(0xFFFC8181)
private val Brand = Color(0xFF7DD3FC)

class MainActivity : ComponentActivity() {
    private val pairLink = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val hub = (application as OpenComsApp).hub
        pairLink.value = intent?.dataString?.takeIf { it.startsWith("opencoms://") }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Bg, surface = Bg, primary = Brand)) {
                Surface(Modifier.fillMaxSize(), color = Bg) { PhoneRoot(hub, pairLink.value) { pairLink.value = null } }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.takeIf { it.startsWith("opencoms://") }?.let { pairLink.value = it }
    }

    override fun onResume() {
        super.onResume()
        (application as OpenComsApp).hub.refreshWatch()
    }
}

/** Onboarding: Welcome → Pick → First → Setup (per AI) → Watch → Home. */
private sealed interface Screen {
    data object Welcome : Screen
    data object Pick : Screen
    data object First : Screen
    data class Setup(val vendor: String) : Screen
    data object Watch : Screen
    data object Home : Screen
    data object Connections : Screen
}

@Composable
fun PhoneRoot(hub: Hub, pairLink: String?, onPairLinkUsed: () -> Unit) {
    val onboarded by hub.onboarded.collectAsStateWithLifecycle()
    var screen by remember { mutableStateOf<Screen>(if (hub.onboarded.value) Screen.Home else Screen.Welcome) }
    // Scanning the bridge's QR with the camera opens the app with the pairing link: pair right away.
    LaunchedEffect(pairLink) {
        if (pairLink != null) {
            hub.pairWith(pairLink)
            onPairLinkUsed()
            if (screen == Screen.Welcome || screen == Screen.Home) screen = Screen.Setup(Vendors.computer.id)
        }
    }

    val back: Screen? = when (screen) {
        Screen.Welcome, Screen.Home -> null
        Screen.Pick -> Screen.Welcome
        Screen.First -> Screen.Pick
        is Screen.Setup -> if (onboarded) Screen.Connections else Screen.First
        Screen.Watch -> if (onboarded) Screen.Connections else Screen.First
        Screen.Connections -> Screen.Home
    }
    BackHandler(enabled = back != null) { back?.let { screen = it } }

    val nextAfterSetup: () -> Screen = {
        if (onboarded) {
            Screen.Connections
        } else {
            val next = Vendors.all.firstOrNull { it.id in hub.picked.value && it.style != ApiStyle.SOON && !hub.isConnected(it.id) }
            if (next != null) Screen.First else Screen.Watch
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 20.dp)) {
        Text(
            "v${BuildConfig.VERSION_NAME}", color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
        )
        when (val s = screen) {
            Screen.Welcome -> WelcomeScreen { screen = Screen.Pick }
            Screen.Pick -> PickScreen(hub) { screen = Screen.First }
            Screen.First -> FirstScreen(hub, onSetup = { screen = Screen.Setup(it) }, onSkip = { screen = Screen.Watch })
            is Screen.Setup -> SetupScreen(hub, Vendors.byId(s.vendor) ?: Vendors.claude, onDone = { screen = nextAfterSetup() })
            Screen.Watch -> WatchScreen(hub, finishLabel = if (onboarded) "Done" else "Finish setup") {
                hub.setOnboarded(true)
                screen = Screen.Home
            }
            Screen.Home -> HomeScreen(hub, onConnections = { screen = Screen.Connections })
            Screen.Connections -> ConnectionsScreen(
                hub,
                onSetup = { screen = Screen.Setup(it) },
                onWatch = { screen = Screen.Watch },
                onBack = { screen = Screen.Home },
                onRestart = {
                    hub.setOnboarded(false)
                    screen = Screen.Welcome
                },
            )
        }
    }
}

// ---------------------------------------------------------------- onboarding

@Composable
private fun WelcomeScreen(onStart: () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        AiBadge(dev.opencoms.protocol.AiBrand("app", "OpenComs", 0xFF7DD3FC), "idle", Modifier.size(140.dp))
        Spacer(Modifier.height(16.dp))
        Text("OpenComs", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Your AI, on your wrist.",
            color = Muted, fontSize = 16.sp, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(32.dp))
        BigButton("Get started", onStart)
    }
}

@Composable
private fun PickScreen(hub: Hub, onNext: () -> Unit) {
    var sel by remember { mutableStateOf(hub.picked.value) }
    Column(Modifier.fillMaxSize()) {
        StepHeader(1, "Which AIs do you use?", "Pick all that apply")
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Vendors.all.forEach { v ->
                val soon = v.style == ApiStyle.SOON
                val on = v.id in sel
                VendorRow(v, selected = on, enabled = !soon, trailing = if (soon) "Not available" else if (on) "✓" else "") {
                    sel = if (on) sel - v.id else sel + v.id
                }
            }
        }
        BigButton("Continue", enabled = sel.isNotEmpty()) {
            hub.setPicked(sel)
            onNext()
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun FirstScreen(hub: Hub, onSetup: (String) -> Unit, onSkip: () -> Unit) {
    val picked by hub.picked.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val relayState by hub.relay.state.collectAsStateWithLifecycle()
    val list = Vendors.all.filter { it.id in picked && it.style != ApiStyle.SOON }
    val done = remember(conns, relayState, picked) { list.filter { hub.isConnected(it.id) }.map { it.id }.toSet() }
    Column(Modifier.fillMaxSize()) {
        StepHeader(2, if (done.isNotEmpty()) "Set up the next one" else "Which one first?", "")
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            list.forEach { v ->
                val ok = v.id in done
                VendorRow(v, selected = ok, enabled = true, trailing = if (ok) "Connected" else "Set up ›") { onSetup(v.id) }
            }
        }
        BigButton(if (done.isNotEmpty()) "Next: connect your watch" else "Skip, connect my watch", onSkip)
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SetupScreen(hub: Hub, v: Vendor, onDone: () -> Unit) {
    when {
        v.style == ApiStyle.COMPUTER -> ComputerSetup(hub, v, onDone)
        v.style == ApiStyle.SOON -> NotAvailable(v, onDone)
        else -> {
            // Subscription first (recommended), API key as the fallback.
            var mode by rememberSaveable(v.id) { mutableStateOf(if (v.plans != null) "choose" else "key") }
            val conns by hub.connections.collectAsStateWithLifecycle()
            val agents by hub.agents.collectAsStateWithLifecycle()
            val sub = remember(agents) { hub.subscriptionAgent(v.id) }
            val keyConn = conns.firstOrNull { it.vendor == v.id }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                VendorHeader(v)
                when {
                    sub != null -> Connected(v, "Your ${v.name} plan", onDone) { hub.unpair() }
                    keyConn != null && mode != "sub" -> Connected(v, "API key", onDone) { hub.disconnect(v.id) }
                    mode == "choose" -> {
                        Spacer(Modifier.height(8.dp))
                        OptionCard("Use my ${v.name} plan", "Recommended · ${v.plans}") { mode = "sub" }
                        Spacer(Modifier.height(10.dp))
                        if (v.style != ApiStyle.SUBSCRIPTION_ONLY) {
                            OptionCard("Use an API key", "Billed separately") { mode = "key" }
                        }
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = onDone, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Skip for now", color = Muted) }
                    }
                    mode == "sub" -> SubscriptionSetup(hub, v, onBack = { mode = "choose" })
                    else -> KeySetup(hub, v, onBack = if (v.plans != null) ({ mode = "choose" }) else onDone)
                }
            }
        }
    }
}

@Composable
private fun VendorHeader(v: Vendor) {
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        AiBadge(Brands.of(v.id, v.name), "idle", Modifier.size(40.dp))
        Spacer(Modifier.width(10.dp))
        Text(v.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
    Spacer(Modifier.height(8.dp))
}

private fun accentOf(v: Vendor) = Color(Brands.of(v.id, v.name).accent)

/** One step: progress dots, a looping drawing, a short title, then the controls. */
@Composable
private fun ColumnScope.Step(
    v: Vendor, scene: Scene, index: Int, total: Int, title: String, hint: String? = null,
    onBack: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit,
) {
    val accent = accentOf(v)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) TextButton(onClick = onBack) { Text("‹ Back", color = Muted) } else Spacer(Modifier.width(1.dp))
        Spacer(Modifier.weight(1f))
        for (i in 0 until total) {
            Box(
                Modifier.padding(horizontal = 3.dp).size(if (i == index) 10.dp else 8.dp).clip(CircleShape)
                    .background(if (i <= index) accent else Card),
            )
        }
        Spacer(Modifier.weight(1f))
        Spacer(Modifier.width(64.dp))
    }
    Illustration(scene, accent, Modifier.fillMaxWidth().height(200.dp).padding(vertical = 8.dp))
    Text(title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    if (hint != null) {
        Spacer(Modifier.height(4.dp))
        Text(hint, color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
    Spacer(Modifier.height(16.dp))
    content()
}

@Composable
private fun ColumnScope.Connected(v: Vendor, how: String, onDone: () -> Unit, onDisconnect: () -> Unit) {
    Illustration(Scene.DONE, accentOf(v), Modifier.fillMaxWidth().height(200.dp).padding(vertical = 8.dp))
    Text("${v.name} connected", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    Text(how, color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(20.dp))
    BigButton("Continue", onDone)
    TextButton(onClick = onDisconnect, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Disconnect", color = Bad) }
}

@Composable
private fun NotAvailable(v: Vendor, onDone: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        VendorHeader(v)
        Panel { Text(v.noPlanNote ?: "${v.name} can't be connected yet.", color = Color.White, fontSize = 15.sp) }
        Spacer(Modifier.height(16.dp))
        BigButton("OK", onDone)
    }
}

@Composable
private fun OptionCard(title: String, tag: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Card)
            .border(1.dp, Brand.copy(alpha = 0.35f), RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(16.dp),
    ) {
        Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(tag, color = Brand, fontSize = 13.sp)
    }
}

/** Links just this one vendor's plan. */
private fun setupCommand(v: Vendor) = "npx opencoms setup ${v.id}"

/** Until `opencoms` is on npm: the same thing from a checkout of the repo. */
private fun repoCommand(args: String) =
    "pnpm install && pnpm --filter opencoms build && node packages/bridge/dist/cli.js $args".trimEnd()

@Composable
private fun ColumnScope.SubscriptionSetup(hub: Hub, v: Vendor, onBack: () -> Unit) {
    val state by hub.relay.state.collectAsStateWithLifecycle()
    var step by rememberSaveable(v.id) { mutableIntStateOf(0) }
    LaunchedEffect(state) {
        // Keep asking the computer what it has linked until this vendor shows up.
        while (state != RelayState.UNPAIRED) {
            hub.refreshAgents()
            delay(4000)
        }
    }
    when (step) {
        0 -> Step(v, Scene.TERMINAL, 0, 3, "Run this on your computer", onBack = onBack) {
            CommandBox(setupCommand(v), repoCommand("setup ${v.id}"))
            Spacer(Modifier.height(12.dp))
            BigButton("Done") { step = 1 }
        }
        1 -> Step(v, Scene.SIGN_IN, 1, 3, "Sign in to ${v.name}", onBack = { step = 0 }) {
            BigButton("I'm signed in") { step = 2 }
        }
        else -> if (state == RelayState.UNPAIRED) {
            Step(v, Scene.SCAN, 2, 3, "Scan the code", onBack = { step = 1 }) {
                PairPanel(hub)
            }
        } else {
            Step(v, Scene.TERMINAL, 2, 3, "Waiting for ${v.name}…", if (state == RelayState.ONLINE) "Finish signing in on your computer" else "Connecting to your computer", onBack = { step = 1 }) {
                CircularProgressIndicator(color = accentOf(v), modifier = Modifier.align(Alignment.CenterHorizontally))
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = { step = 0 }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Show the command again", color = Muted) }
            }
        }
    }
}

@Composable
private fun CommandBox(command: String, alternative: String? = null) {
    val context = LocalContext.current
    var showAlt by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf<String?>(null) }
    val shown = if (showAlt && alternative != null) alternative else command
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(shown, color = Brand, fontFamily = FontFamily.Monospace, fontSize = 14.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("command", shown))
            copied = shown
        }) { Text(if (copied == shown) "Copied" else "Copy") }
    }
    if (alternative != null) {
        TextButton(onClick = { showAlt = !showAlt }, modifier = Modifier.fillMaxWidth()) {
            Text(if (showAlt) "Use npx instead" else "Running from the repo folder?", color = Muted, fontSize = 13.sp)
        }
    }
}

/** Scan the pairing QR (or paste the opencoms://pair link printed under it). */
@Composable
private fun PairPanel(hub: Hub) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var showPaste by remember { mutableStateOf(false) }
    val pairNow: (String) -> Unit = { l ->
        working = true
        result = null
        scope.launch {
            result = hub.pairWith(l).exceptionOrNull()?.let { it.message ?: "Pairing failed" }
            working = false
        }
    }
    BigButton(if (working) "Connecting…" else "Scan QR code", enabled = !working) {
        scanQr(context, onResult = { code ->
            if (code.startsWith("opencoms://")) {
                link = code
                pairNow(code)
            } else {
                result = "That isn't an OpenComs code."
            }
        }, onError = { result = it })
    }
    result?.let { Text(it, color = Bad, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp)) }
    Spacer(Modifier.height(10.dp))
    Text("Lost the code? Type qr in the terminal, or run", color = Muted, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    Text("npx opencoms start --new", color = Brand, fontFamily = FontFamily.Monospace, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    if (!showPaste) {
        TextButton(onClick = { showPaste = true }, modifier = Modifier.fillMaxWidth()) { Text("Paste the link instead", color = Muted) }
        return
    }
    Spacer(Modifier.height(10.dp))
    OutlinedTextField(
        value = link, onValueChange = { link = it.trim() }, label = { Text("opencoms://pair?…") },
        singleLine = true, modifier = Modifier.fillMaxWidth(),
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { readClipboard(context)?.let { link = it.trim() } }) { Text("Paste") }
        Spacer(Modifier.weight(1f))
        Button(
            onClick = { pairNow(link) },
            enabled = link.startsWith("opencoms://") && !working,
            colors = ButtonDefaults.buttonColors(containerColor = Brand),
        ) { Text(if (working) "Connecting…" else "Connect", color = Bg) }
    }
}

@Composable
private fun ColumnScope.KeySetup(hub: Hub, v: Vendor, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by rememberSaveable(v.id) { mutableIntStateOf(0) }
    var key by remember(v.id) { mutableStateOf("") }
    var model by remember(v.id) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showAdvanced by remember { mutableStateOf(false) }
    if (step == 0) {
        Step(v, Scene.KEY, 0, 2, "Get a ${v.name} API key", if (v.plans != null) "Billed separately from your plan" else v.noPlanNote, onBack = onBack) {
            BigButton("Open ${v.name}") {
                openUrl(context, v.keyUrl)
                step = 1
            }
            TextButton(onClick = { step = 1 }, modifier = Modifier.fillMaxWidth()) { Text("I have a key", color = Muted) }
        }
        return
    }
    Step(v, Scene.PASTE, 1, 2, "Paste it here", onBack = { step = 0 }) {
        OutlinedTextField(
            value = key, onValueChange = { key = it.trim(); error = null }, label = { Text("${v.name} key") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
        )
        Row {
            TextButton(onClick = { readClipboard(context)?.let { key = it.trim(); error = null } }) { Text("Paste") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { showAdvanced = !showAdvanced }) { Text(if (showAdvanced) "Hide model" else "Model", color = Muted) }
        }
        if (showAdvanced) {
            OutlinedTextField(
                value = model, onValueChange = { model = it.trim() }, label = { Text("Model (empty = automatic)") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
        }
        val prefix = v.keyPrefix
        if (prefix != null && key.isNotEmpty() && !key.startsWith(prefix)) {
            Text("${v.name} keys usually start with $prefix", color = Warn, fontSize = 13.sp)
        }
        error?.let { Text(it, color = Bad, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
        Spacer(Modifier.height(12.dp))
        BigButton(if (busy) "Checking…" else "Connect", enabled = key.length > 8 && !busy) {
            busy = true
            error = null
            scope.launch {
                val res = DirectBackend.verify(v, key)
                res.onSuccess { picked -> hub.connect(Connection(v.id, key, model.ifBlank { picked })) }
                res.onFailure { error = it.message ?: "Couldn't connect" }
                busy = false
            }
        }
    }
}

@Composable
private fun ComputerSetup(hub: Hub, v: Vendor, onDone: () -> Unit) {
    val state by hub.relay.state.collectAsStateWithLifecycle()
    val relayError by hub.relay.error.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    var step by rememberSaveable(v.id) { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        VendorHeader(v)
        when {
            state == RelayState.ONLINE -> {
                Connected(v, if (agents.isEmpty()) "Looking for agents…" else agents.joinToString(" · ") { it.name }, onDone) { hub.unpair() }
            }
            state != RelayState.UNPAIRED -> Step(v, Scene.TERMINAL, 1, 2, if (state == RelayState.CONNECTING) "Connecting…" else "Computer offline", relayError ?: "Keep the command running") {
                CircularProgressIndicator(color = accentOf(v), modifier = Modifier.align(Alignment.CenterHorizontally))
                TextButton(onClick = { hub.unpair() }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Start over", color = Muted) }
            }
            step == 0 -> Step(v, Scene.TERMINAL, 0, 2, "Run this on your computer", onBack = onDone) {
                CommandBox(BRIDGE_COMMAND, repoCommand(""))
                Spacer(Modifier.height(12.dp))
                BigButton("Done") { step = 1 }
            }
            else -> Step(v, Scene.SCAN, 1, 2, "Scan the code", onBack = { step = 0 }) {
                PairPanel(hub)
            }
        }
    }
}

private const val BRIDGE_COMMAND = "npx opencoms"

@Composable
private fun WatchScreen(hub: Hub, finishLabel: String, onFinish: () -> Unit) {
    val watch by hub.watch.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var sent by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            hub.refreshWatch()
            delay(3000)
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        StepHeader(3, "Connect your watch", "")
        Illustration(Scene.WATCH, Brand, Modifier.fillMaxWidth().height(160.dp))
        Spacer(Modifier.height(12.dp))
        Panel {
            val (label, color) = when (watch) {
                WatchLink.CONNECTED -> "✓ Your watch is connected" to Good
                WatchLink.WATCH_NO_APP -> "Watch found. Now install OpenComs on it." to Warn
                WatchLink.NONE -> "No watch paired with this phone yet" to Bad
                WatchLink.UNKNOWN -> "Looking for your watch…" to Muted
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(8.dp))
                Text(label, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(10.dp))
            when (watch) {
                WatchLink.NONE, WatchLink.UNKNOWN -> {
                    Text(
                        "Pair it in Galaxy Wearable or the Pixel Watch app.",
                        color = Muted, fontSize = 14.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { openWatchCompanion(context) }) { Text("Open watch app ↗") }
                }
                WatchLink.WATCH_NO_APP -> {
                    Text("Install the watch app from your PC with the OpenComs installer.", color = Muted, fontSize = 14.sp)
                    OutlinedButton(
                        onClick = { openUrl(context, "https://github.com/tylerwarburton/sprite-core/blob/claude/project-thread-wgjjcl/docs/INSTALL.md") },
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Text("Full instructions ↗") }
                }
                WatchLink.CONNECTED -> {
                    Text("Turn the dial to pick an AI. Hold to talk, let go to send.", color = Muted, fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = {
                        hub.contacts().firstOrNull()?.let { hub.pingWatchAsAgent(it.id, it.name) }
                        sent = true
                    }) { Text(if (sent) "Sent! Check your watch" else "Send a hello to my watch") }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        BigButton(finishLabel, onFinish)
        if (watch != WatchLink.CONNECTED) {
            TextButton(onClick = onFinish, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("I'll do this later", color = Muted) }
        }
    }
}

private fun openUrl(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

/** Google's code scanner: no camera permission, works on any phone with Play services. */
private fun scanQr(context: Context, onResult: (String) -> Unit, onError: (String) -> Unit) {
    val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
        .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
        .build()
    com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { b -> b.rawValue?.let(onResult) ?: onError("Couldn't read that QR code.") }
        .addOnFailureListener { e -> onError("Scanner unavailable: ${e.message}") }
}

private fun readClipboard(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    return cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
}

private fun openWatchCompanion(context: Context) {
    val pm = context.packageManager
    val launch = listOf("com.samsung.android.app.watchmanager", "com.google.android.apps.wear.companion", "com.google.android.wearable.app")
        .firstNotNullOfOrNull { pm.getLaunchIntentForPackage(it) }
        ?: Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=wear%20os%20companion"))
    runCatching { context.startActivity(launch) }
}

// ---------------------------------------------------------------- home

@Composable
private fun ColumnScope.HomeScreen(hub: Hub, onConnections: () -> Unit) {
    val items by hub.items.collectAsStateWithLifecycle()
    val busy by hub.busy.collectAsStateWithLifecycle()
    val watch by hub.watch.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val relayState by hub.relay.state.collectAsStateWithLifecycle()
    val playing by hub.tts.playing.collectAsStateWithLifecycle()
    val contacts = remember(conns, agents, relayState) { hub.contacts() }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val contact = contacts.firstOrNull { it.id == selected } ?: contacts.first()
    val character = Cast.byId(contact.id)
    val brand = Brands.of(contact.kind, contact.name)
    val emotion = when {
        playing?.agent == contact.id -> playing?.emotion ?: "talking"
        contact.id in busy -> "thinking"
        else -> "idle"
    }

    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("OpenComs", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
        val dot = when (watch) {
            WatchLink.CONNECTED -> Good
            WatchLink.WATCH_NO_APP -> Warn
            else -> Bad
        }
        Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
        Text(if (watch == WatchLink.CONNECTED) " Watch" else " No watch", color = Muted, fontSize = 13.sp)
        TextButton(onClick = onConnections) { Text("Connections") }
    }

    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 10.dp)) {
        items(contacts, key = { it.id }) { c ->
            val b = Brands.of(c.kind, c.name)
            val on = c.id == contact.id
            Column(
                Modifier.clip(RoundedCornerShape(14.dp)).background(if (on) Color(b.accent).copy(alpha = 0.25f) else Card)
                    .clickable { selected = c.id }.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AiBadge(b, if (c.id in busy) "thinking" else "idle", Modifier.size(44.dp))
                Text(c.name, color = Color.White, fontSize = 13.sp)
            }
        }
        item {
            Column(
                Modifier.clip(RoundedCornerShape(14.dp)).background(Card).clickable(onClick = onConnections)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Text("+", color = Brand, fontSize = 28.sp) }
                Text("Add AI", color = Muted, fontSize = 13.sp)
            }
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        AiBadge(brand, emotion, Modifier.size(72.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(contact.name, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(contact.detail + if (contact.id in busy) "  ·  thinking…" else "", color = Muted, fontSize = 13.sp)
        }
    }

    val thread = items.filter { it.agent == contact.id }
    val listState = rememberLazyListState()
    LaunchedEffect(thread.size) { if (thread.isNotEmpty()) listState.animateScrollToItem(thread.lastIndex) }
    LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp), state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (thread.isEmpty()) {
            item {
                Text(
                    if (contact.kind == "mock") "Connect an AI under Connections to get real answers. Meanwhile you can try the demo here or from your watch."
                    else "Hold the button on your watch and talk to ${contact.name}, or type below.",
                    color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 16.dp),
                )
            }
        }
        items(thread, key = { it.id }) { item ->
            Bubble(item, contact.name, Color(brand.accent)) { item.reply?.let { hub.tts.speak(it, character) } }
        }
    }

    var draft by rememberSaveable { mutableStateOf("") }
    val send: () -> Unit = {
        if (draft.isNotBlank()) {
            hub.sendFromPhone(contact.id, draft.trim())
            draft = ""
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
        OutlinedTextField(
            value = draft, onValueChange = { draft = it }, modifier = Modifier.weight(1f),
            placeholder = { Text("Message ${contact.name}") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
        )
        Spacer(Modifier.width(8.dp))
        Button(onClick = send, colors = ButtonDefaults.buttonColors(containerColor = Color(brand.accent))) { Text("Send", color = Bg) }
    }
}

@Composable
private fun ConnectionsScreen(hub: Hub, onSetup: (String) -> Unit, onWatch: () -> Unit, onBack: () -> Unit, onRestart: () -> Unit) {
    val conns by hub.connections.collectAsStateWithLifecycle()
    val relayState by hub.relay.state.collectAsStateWithLifecycle()
    val watch by hub.watch.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Connections", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
        Text("Your AIs", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp, bottom = 6.dp))
        Vendors.all.forEach { v ->
            val soon = v.style == ApiStyle.SOON
            val done = if (v.style == ApiStyle.COMPUTER) relayState != RelayState.UNPAIRED else conns.any { it.vendor == v.id }
            VendorRow(
                v, selected = done, enabled = !soon,
                trailing = when {
                    soon -> "Not available"
                    done -> "Connected"
                    else -> "Connect ›"
                },
            ) { onSetup(v.id) }
            Spacer(Modifier.height(8.dp))
        }
        Text("Your watch", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp, bottom = 6.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Card).clickable(onClick = onWatch).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Watch", color = Color.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
            Text(
                when (watch) {
                    WatchLink.CONNECTED -> "Connected"
                    WatchLink.WATCH_NO_APP -> "App not installed"
                    else -> "Not connected"
                },
                color = if (watch == WatchLink.CONNECTED) Good else Warn, fontSize = 14.sp,
            )
        }
        TextButton(onClick = onRestart, modifier = Modifier.padding(top = 16.dp)) { Text("Run setup again", color = Muted) }
    }
}

// ---------------------------------------------------------------- pieces

@Composable
private fun StepHeader(step: Int, title: String, subtitle: String) {
    Spacer(Modifier.height(20.dp))
    Text("Step $step of 3", color = Brand, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(4.dp))
    Text(title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    if (subtitle.isNotEmpty()) {
        Spacer(Modifier.height(4.dp))
        Text(subtitle, color = Muted, fontSize = 14.sp)
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun VendorRow(v: Vendor, selected: Boolean, enabled: Boolean, trailing: String, onClick: () -> Unit) {
    val b = Brands.of(v.id)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(if (selected) Color(b.accent).copy(alpha = 0.18f) else Card)
            .border(1.dp, if (selected) Color(b.accent) else Color.Transparent, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AiBadge(b, "idle", Modifier.size(40.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(v.name, color = if (enabled) Color.White else Muted, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(v.blurb, color = Muted, fontSize = 13.sp)
        }
        Text(trailing, color = if (selected) Good else Muted, fontSize = 14.sp)
    }
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Card).padding(14.dp), content = content)
}

@Composable
private fun BigButton(text: String, onClick: () -> Unit) = BigButton(text, true, onClick)

@Composable
private fun BigButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().height(54.dp),
        shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Brand),
    ) { Text(text, color = Bg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun Bubble(item: ChatItem, name: String, accent: Color, onPlay: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (item.fromUser) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(14.dp))
                .background(if (item.fromUser) Color(0xFF2D3748) else accent.copy(alpha = 0.18f))
                .then(if (item.reply != null) Modifier.clickable(onClick = onPlay) else Modifier)
                .padding(10.dp),
        ) {
            Text(item.text, color = Color.White, fontSize = 15.sp)
            val meta = buildString {
                append(if (item.fromUser) "you" else name)
                if (item.origin == "watch") append(" · from watch")
                if (item.reply != null) append(" · tap to play")
            }
            Text(meta, color = Muted, fontSize = 11.sp)
        }
    }
}
