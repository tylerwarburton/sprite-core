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
            "Talk to your AI from your watch.\nHold to talk, let go, hear the answer.",
            color = Muted, fontSize = 16.sp, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(32.dp))
        BigButton("Get started", onStart)
        Spacer(Modifier.height(12.dp))
        Text("Three steps: pick your AIs, connect one, connect your watch.", color = Muted, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun PickScreen(hub: Hub, onNext: () -> Unit) {
    var sel by remember { mutableStateOf(hub.picked.value) }
    Column(Modifier.fillMaxSize()) {
        StepHeader(1, "Which AIs do you use?", "Pick all that apply. You can add more later.")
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
        StepHeader(2, if (done.isNotEmpty()) "Set up the next one" else "Which one do you want to set up first?", "Takes about a minute each.")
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
            var mode by remember(v.id) { mutableStateOf(if (v.plans != null) "choose" else "key") }
            val conns by hub.connections.collectAsStateWithLifecycle()
            val agents by hub.agents.collectAsStateWithLifecycle()
            val sub = remember(agents) { hub.subscriptionAgent(v.id) }
            val keyConn = conns.firstOrNull { it.vendor == v.id }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                VendorHeader(v, connected = sub != null || keyConn != null)
                when {
                    sub != null -> Connected(v, "Linked to your ${v.name} subscription through your computer.", onDone) { hub.unpair() }
                    keyConn != null && mode != "sub" -> Connected(v, "Using an API key (${keyConn.model}). It stays on this phone.", onDone) { hub.disconnect(v.id) }
                    mode == "choose" -> {
                        OptionCard(
                            "Use my ${v.name} subscription", "Recommended · works with ${v.plans}",
                            "Sign in on ${v.name}'s own page from your computer. Uses the plan you already pay for.",
                        ) { mode = "sub" }
                        Spacer(Modifier.height(10.dp))
                        if (v.style != ApiStyle.SUBSCRIPTION_ONLY) {
                            OptionCard("Use an API key instead", "Billed separately from your plan", "Paste a key from ${v.name}'s developer site. No computer needed.") { mode = "key" }
                        }
                        TextButton(onClick = onDone, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Skip for now", color = Muted) }
                    }
                    mode == "sub" -> SubscriptionSetup(hub, v, onBack = { mode = "choose" }, onSkip = onDone)
                    else -> KeySetup(hub, v, onBack = if (v.plans != null) ({ mode = "choose" }) else null, onSkip = onDone)
                }
            }
        }
    }
}

@Composable
private fun VendorHeader(v: Vendor, connected: Boolean) {
    Spacer(Modifier.height(16.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        AiBadge(Brands.of(v.id, v.name), "idle", Modifier.size(64.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            Text("Connect ${v.name}", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(if (connected) "Connected" else v.blurb, color = if (connected) Good else Muted, fontSize = 14.sp)
        }
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun ColumnScope.Connected(v: Vendor, how: String, onDone: () -> Unit, onDisconnect: () -> Unit) {
    Panel {
        Text("✓ ${v.name} is connected", color = Good, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(how, color = Muted, fontSize = 13.sp)
    }
    Spacer(Modifier.height(16.dp))
    BigButton("Continue", onDone)
    TextButton(onClick = onDisconnect) { Text("Disconnect ${v.name}", color = Bad) }
}

@Composable
private fun NotAvailable(v: Vendor, onDone: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        VendorHeader(v, connected = false)
        Panel { Text(v.noPlanNote ?: "${v.name} can't be connected yet.", color = Color.White, fontSize = 15.sp) }
        Spacer(Modifier.height(16.dp))
        BigButton("OK", onDone)
    }
}

@Composable
private fun OptionCard(title: String, tag: String, body: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Card)
            .border(1.dp, Brand.copy(alpha = 0.35f), RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(14.dp),
    ) {
        Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Text(tag, color = Brand, fontSize = 13.sp)
        Spacer(Modifier.height(4.dp))
        Text(body, color = Muted, fontSize = 14.sp)
    }
}

/** Vendors picked in onboarding whose plans link through `npx opencoms setup`. */
private fun setupCommand(hub: Hub, v: Vendor): String {
    val ids = (Vendors.all.filter { it.plans != null && (it.id in hub.picked.value) }.map { it.id } + v.id).distinct()
    return "npx opencoms setup " + ids.joinToString(" ")
}

@Composable
private fun ColumnScope.SubscriptionSetup(hub: Hub, v: Vendor, onBack: () -> Unit, onSkip: () -> Unit) {
    val state by hub.relay.state.collectAsStateWithLifecycle()
    val command = remember(v.id) { setupCommand(hub, v) }
    LaunchedEffect(state) {
        // Keep asking the computer what it has linked until this vendor shows up.
        while (state != RelayState.UNPAIRED) {
            hub.refreshAgents()
            delay(4000)
        }
    }
    Panel {
        Text("Use your ${v.name} ${v.plans} plan", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text("1. On your computer, open a terminal and run:", color = Muted, fontSize = 14.sp)
        CommandBox(command)
        Text("2. Sign in on the ${v.name} page it opens. OpenComs never sees your password.", color = Muted, fontSize = 14.sp)
        Text("3. Tap Scan QR code below and point it at the QR code it shows.", color = Muted, fontSize = 14.sp)
        Spacer(Modifier.height(6.dp))
        Text("Your computer needs to stay on for this. Phone and computer on the same Wi-Fi for now.", color = Muted, fontSize = 12.sp)
    }
    Spacer(Modifier.height(12.dp))
    if (state == RelayState.UNPAIRED) {
        PairPanel(hub)
    } else {
        Panel {
            Text(
                if (state == RelayState.ONLINE) "Computer connected. Waiting for ${v.name} to finish signing in…" else "Connecting to your computer…",
                color = Warn, fontSize = 15.sp,
            )
            Text("If it doesn't appear, run the command again and finish the sign-in.", color = Muted, fontSize = 13.sp)
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = onBack) { Text("‹ Other options", color = Muted) }
        TextButton(onClick = onSkip) { Text("Skip for now", color = Muted) }
    }
}

@Composable
private fun CommandBox(command: String) {
    val context = LocalContext.current
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(8.dp)).background(Bg).padding(10.dp)) {
        Text(command, color = Brand, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
    }
    TextButton(onClick = {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("command", command))
    }) { Text("Copy command") }
}

/** Paste an opencoms://pair link (scanning the QR with the camera does the same). */
@Composable
private fun PairPanel(hub: Hub) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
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
                result = "That QR code isn't an OpenComs pairing code."
            }
        }, onError = { result = it })
    }
    Spacer(Modifier.height(10.dp))
    Text("Or paste the link it prints:", color = Muted, fontSize = 13.sp)
    OutlinedTextField(
        value = link, onValueChange = { link = it.trim() }, label = { Text("opencoms://pair?…") },
        singleLine = true, modifier = Modifier.fillMaxWidth(),
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { readClipboard(context)?.let { link = it } }) { Text("Paste from clipboard") }
        Spacer(Modifier.weight(1f))
        Button(
            onClick = { pairNow(link) },
            enabled = link.startsWith("opencoms://") && !working,
            colors = ButtonDefaults.buttonColors(containerColor = Brand),
        ) { Text(if (working) "Connecting…" else "Connect", color = Bg) }
    }
    result?.let { Text(it, color = Bad, fontSize = 14.sp) }
}

@Composable
private fun ColumnScope.KeySetup(hub: Hub, v: Vendor, onBack: (() -> Unit)?, onSkip: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var key by remember(v.id) { mutableStateOf("") }
    var model by remember(v.id) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showAdvanced by remember { mutableStateOf(false) }
    v.noPlanNote?.let {
        Text(it, color = Muted, fontSize = 14.sp)
        Spacer(Modifier.height(10.dp))
    }
    Panel {
        Text("Get an API key from ${v.name}", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        if (v.plans != null) Text("API keys are billed separately from a ${v.name} ${v.plans} plan.", color = Warn, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        v.keySteps.forEachIndexed { i, step ->
            Text("${i + 1}. $step", color = Muted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 2.dp))
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = { openUrl(context, v.keyUrl) }) { Text("Open ${v.name} key page ↗") }
    }
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = key, onValueChange = { key = it.trim(); error = null }, label = { Text("Paste your ${v.name} key") },
        singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
    )
    Row {
        TextButton(onClick = {
            readClipboard(context)?.let {
                key = it
                error = null
            }
        }) { Text("Paste from clipboard") }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { showAdvanced = !showAdvanced }) { Text(if (showAdvanced) "Hide advanced" else "Advanced") }
    }
    if (showAdvanced) {
        OutlinedTextField(
            value = model, onValueChange = { model = it.trim() }, label = { Text("Model (empty = pick automatically)") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
    }
    val prefix = v.keyPrefix
    if (prefix != null && key.isNotEmpty() && !key.startsWith(prefix)) {
        Text("${v.name} keys usually start with $prefix", color = Warn, fontSize = 13.sp)
    }
    error?.let { Text(it, color = Bad, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
    Spacer(Modifier.height(12.dp))
    BigButton(if (busy) "Checking your key…" else "Connect ${v.name}", enabled = key.length > 8 && !busy) {
        busy = true
        error = null
        scope.launch {
            val res = DirectBackend.verify(v, key)
            res.onSuccess { picked -> hub.connect(Connection(v.id, key, model.ifBlank { picked })) }
            res.onFailure { error = it.message ?: "Couldn't connect" }
            busy = false
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        if (onBack != null) TextButton(onClick = onBack) { Text("‹ Other options", color = Muted) } else Spacer(Modifier.width(1.dp))
        TextButton(onClick = onSkip) { Text("Skip for now", color = Muted) }
    }
}

@Composable
private fun ComputerSetup(hub: Hub, v: Vendor, onDone: () -> Unit) {
    val state by hub.relay.state.collectAsStateWithLifecycle()
    val relayError by hub.relay.error.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        VendorHeader(v, connected = state == RelayState.ONLINE)
        if (state != RelayState.UNPAIRED) {
            Panel {
                val (label, color) = when (state) {
                    RelayState.ONLINE -> "✓ Connected to your computer" to Good
                    RelayState.CONNECTING -> "Connecting…" to Warn
                    else -> (relayError ?: "Computer offline. Is the bridge still running?") to Bad
                }
                Text(label, color = color, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                if (agents.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("Found on your computer:", color = Color.White, fontSize = 14.sp)
                    agents.forEach { Text("• ${it.name}" + if (it.online) "" else " (not running)", color = Muted, fontSize = 14.sp) }
                } else {
                    Text("Looking for agents on your computer…", color = Muted, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(16.dp))
            BigButton("Continue", onDone)
            TextButton(onClick = { hub.unpair() }) { Text("Disconnect computer", color = Bad) }
        } else {
            Panel {
                Text("1. On your computer, open a terminal and run:", color = Color.White, fontSize = 15.sp)
                CommandBox(BRIDGE_COMMAND)
                Text("It finds ${v.name.takeIf { v.id != Vendors.computer.id } ?: "the agents"} on that computer and shows a QR code.", color = Muted, fontSize = 13.sp)
                Spacer(Modifier.height(10.dp))
                Text("2. Tap Scan QR code below and point it at the QR code.", color = Color.White, fontSize = 15.sp)
                Spacer(Modifier.height(6.dp))
                Text("Phone and computer on the same Wi-Fi for now.", color = Muted, fontSize = 13.sp)
            }
            Spacer(Modifier.height(12.dp))
            PairPanel(hub)
            TextButton(onClick = onDone, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Skip for now", color = Muted) }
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
        StepHeader(3, "Connect your watch", "Any Wear OS watch: Galaxy Watch, Pixel Watch and more.")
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
                        "Pair your watch with this phone in the Galaxy Wearable app (Samsung) or the Pixel Watch app, then come back.",
                        color = Muted, fontSize = 14.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { openWatchCompanion(context) }) { Text("Open watch app ↗") }
                }
                WatchLink.WATCH_NO_APP -> {
                    Text("This early build isn't on the Play Store yet, so the watch app goes on from a computer:", color = Muted, fontSize = 14.sp)
                    Text("1. Watch: Settings > About watch > Software info > tap Software version 5 times.", color = Muted, fontSize = 14.sp)
                    Text("2. Settings > Developer options > turn on ADB debugging and Wireless debugging.", color = Muted, fontSize = 14.sp)
                    Text("3. On your PC run the OpenComs installer and enter the code from Wireless debugging > Pair new device.", color = Muted, fontSize = 14.sp)
                    OutlinedButton(
                        onClick = { openUrl(context, "https://github.com/tylerwarburton/sprite-core/blob/claude/project-thread-wgjjcl/docs/INSTALL.md") },
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Text("Full instructions ↗") }
                }
                WatchLink.CONNECTED -> {
                    Text("Open OpenComs on your watch. Turn the dial to pick who to talk to, hold the button, talk, let go.", color = Muted, fontSize = 14.sp)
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
    Spacer(Modifier.height(4.dp))
    Text(subtitle, color = Muted, fontSize = 14.sp)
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
