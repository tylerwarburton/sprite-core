package dev.opencoms.phone

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Character

private val Bg = Color(0xFF0E1116)
private val Card = Color(0xFF1A1F27)
private val Muted = Color(0xFF8B95A5)

class MainActivity : ComponentActivity() {
    private val pairLink = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val hub = (application as OpenComsApp).hub
        pairLink.value = intent?.dataString?.takeIf { it.startsWith("opencoms://") }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Bg, surface = Bg)) {
                Surface(Modifier.fillMaxSize(), color = Bg) { PhoneScreen(hub, pairLink.value) }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.dataString?.takeIf { it.startsWith("opencoms://") }?.let { pairLink.value = it }
    }

    override fun onResume() {
        super.onResume()
        (application as OpenComsApp).hub.refreshWatch()
    }
}

@Composable
fun PhoneScreen(hub: Hub, incomingPairLink: String? = null) {
    val items by hub.items.collectAsStateWithLifecycle()
    val busy by hub.busy.collectAsStateWithLifecycle()
    val watch by hub.watch.collectAsStateWithLifecycle()
    val key by hub.openRouterKey.collectAsStateWithLifecycle()
    val playing by hub.tts.playing.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf(Cast.default.id) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(incomingPairLink) { if (incomingPairLink != null) showSettings = true }
    val character = Cast.byId(selected)
    val emotion = when {
        playing?.agent == selected -> playing?.emotion ?: "talking"
        selected in busy -> "thinking"
        else -> "idle"
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("OpenComs", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
            TextButton(onClick = { showSettings = !showSettings }) { Text(if (showSettings) "Done" else "Agents & keys") }
        }
        WatchBanner(watch, onRefresh = hub::refreshWatch)

        if (showSettings) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                ComputerCard(hub, incomingPairLink)
                SettingsCard(hub, key)
            }
            return@Column
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 10.dp)) {
            items(Cast.all) { c ->
                CharacterChip(c, c.id == selected, hub.brainLabel(c.id)) { selected = c.id }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            CharacterFace(character, emotion, Modifier.size(96.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(character.name, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text(character.bio, color = Muted, fontSize = 13.sp)
                Text(
                    "Brain: " + hub.brainLabel(character.id) + if (selected in busy) "  ·  thinking…" else "",
                    color = Color(character.accent), fontSize = 12.sp,
                )
            }
        }
        OutlinedButton(onClick = { hub.pingWatchAsAgent(selected) }, modifier = Modifier.padding(top = 6.dp)) {
            Text("Send a test message to my watch")
        }

        val thread = items.filter { it.agent == selected }
        val listState = rememberLazyListState()
        LaunchedEffect(thread.size) { if (thread.isNotEmpty()) listState.animateScrollToItem(thread.lastIndex) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp), state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (thread.isEmpty()) {
                item {
                    Text(
                        "Open OpenComs on your watch, hold the big button and talk. Or type below. " +
                            "Replies come back with ${character.name}'s voice.",
                        color = Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 16.dp),
                    )
                }
            }
            items(thread, key = { it.id }) { Bubble(it, character) { hub.tts.speak(it.reply!!, character) } }
        }

        var draft by rememberSaveable { mutableStateOf("") }
        val send = {
            if (draft.isNotBlank()) {
                hub.sendFromPhone(selected, draft.trim()); draft = ""
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
            OutlinedTextField(
                value = draft, onValueChange = { draft = it }, modifier = Modifier.weight(1f),
                placeholder = { Text("Message ${character.name}") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = send, colors = ButtonDefaults.buttonColors(containerColor = Color(character.accent))) {
                Text("Send", color = Bg)
            }
        }
    }
}

@Composable
private fun WatchBanner(link: WatchLink, onRefresh: () -> Unit) {
    val (text, color) = when (link) {
        WatchLink.CONNECTED -> "Watch connected" to Color(0xFF68D391)
        WatchLink.WATCH_NO_APP -> "Watch found, but OpenComs isn't installed on it yet" to Color(0xFFF6AD55)
        WatchLink.NONE -> "No watch connected. Pair it in the Galaxy Wearable or Pixel Watch app." to Color(0xFFFC8181)
        WatchLink.UNKNOWN -> "Looking for your watch…" to Muted
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(10.dp)).background(Card).clickable(onClick = onRefresh).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Text(text, color = Color.White, fontSize = 13.sp)
    }
}

@Composable
private fun CharacterChip(c: Character, selected: Boolean, label: String, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(14.dp)).background(if (selected) Color(c.accent).copy(alpha = 0.25f) else Card)
            .clickable(onClick = onClick).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CharacterFace(c, if (selected) "happy" else "idle", Modifier.size(44.dp))
        Text(c.name, color = Color.White, fontSize = 12.sp)
        Text(label, color = Muted, fontSize = 10.sp)
    }
}

@Composable
private fun Bubble(item: ChatItem, c: Character, onPlay: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (item.fromUser) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(14.dp))
                .background(if (item.fromUser) Color(0xFF2D3748) else Color(c.accent).copy(alpha = 0.18f))
                .then(if (item.reply != null) Modifier.clickable(onClick = onPlay) else Modifier)
                .padding(10.dp),
        ) {
            Text(item.text, color = Color.White, fontSize = 15.sp)
            val meta = buildString {
                append(if (item.fromUser) "you" else c.name)
                if (item.origin == "watch") append(" · from watch")
                if (item.reply != null) append(" · tap to play")
            }
            Text(meta, color = Muted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun SettingsCard(hub: Hub, currentKey: String) {
    var key by remember { mutableStateOf(currentKey) }
    var model by remember { mutableStateOf(hub.model.value) }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(14.dp)).background(Card).padding(14.dp)) {
        Text("Give your characters a real brain", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            "Today: paste an OpenRouter key and every character except Pip answers with a real model, in its own personality. " +
                "Coming next: scan the QR from `npx opencoms` on your computer to connect Claude Code, Codex, OpenClaw and more.",
            color = Muted, fontSize = 13.sp,
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = key, onValueChange = { key = it }, label = { Text("OpenRouter API key") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = model, onValueChange = { model = it }, label = { Text("Model (default openrouter/auto)") },
            singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        )
        Row(Modifier.padding(top = 10.dp)) {
            Button(onClick = { hub.setOpenRouter(key, model) }) { Text("Save") }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = { key = ""; hub.setOpenRouter("", model) }) { Text("Use demo brains") }
        }
        Text("The key stays on this phone.", color = Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun ComputerCard(hub: Hub, incoming: String?) {
    val state by hub.relay.state.collectAsStateWithLifecycle()
    val relayError by hub.relay.error.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    var link by remember(incoming) { mutableStateOf(incoming.orEmpty()) }
    var result by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val connect: () -> Unit = {
        working = true
        result = null
        scope.launch {
            result = hub.pairWith(link).fold({ "Paired! Your computer's agents will show up in a moment." }, { it.message ?: "Pairing failed" })
            working = false
        }
    }
    LaunchedEffect(incoming) { if (incoming != null && state == RelayState.UNPAIRED) connect() }

    Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(14.dp)).background(Card).padding(14.dp)) {
        Text("Connect your computer", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        val (label, color) = when (state) {
            RelayState.UNPAIRED -> "Not paired" to Muted
            RelayState.CONNECTING -> "Connecting to ${hub.relay.relayUrl}…" to Color(0xFFF6AD55)
            RelayState.ONLINE -> "Connected to ${hub.relay.relayUrl}" to Color(0xFF68D391)
            RelayState.OFFLINE -> (relayError ?: "Offline") to Color(0xFFFC8181)
        }
        Text(label, color = color, fontSize = 13.sp)
        if (state == RelayState.UNPAIRED) {
            Text(
                "On your computer run `npx opencoms --local` (or `node packages/bridge/dist/cli.js` from the repo). " +
                    "Scan its QR code with your phone camera, or paste the opencoms://pair link here.",
                color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp),
            )
            OutlinedTextField(
                value = link, onValueChange = { link = it }, label = { Text("opencoms://pair?…") },
                singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            Button(onClick = connect, enabled = !working && link.isNotBlank(), modifier = Modifier.padding(top = 8.dp)) {
                Text(if (working) "Pairing…" else "Pair")
            }
        } else {
            if (agents.isNotEmpty()) {
                Text("Agents on your computer:", color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                agents.forEach { a ->
                    val c = Cast.forKind(a.kind).takeIf { _ -> Cast.all.none { it.id == a.characterId } } ?: Cast.byId(a.characterId)
                    Text("• ${a.name} as ${c.name}" + if (a.online) "" else " (offline)", color = Muted, fontSize = 13.sp)
                }
            }
            OutlinedButton(onClick = { hub.unpair() }, modifier = Modifier.padding(top = 8.dp)) { Text("Unpair") }
        }
        result?.let { Text(it, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
    }
}
