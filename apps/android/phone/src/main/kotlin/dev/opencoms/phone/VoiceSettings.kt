package dev.opencoms.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Emotions
import kotlinx.coroutines.launch

private sealed interface VoicePage {
    data object Main : VoicePage
    data class Link(val service: SpeechService) : VoicePage
    data class Pick(val ai: String) : VoicePage
}

/** Whose voice each AI uses, and which speech accounts are linked. The watch has no voice settings of its own. */
@Composable
internal fun VoiceSettingsScreen(hub: Hub, onBack: () -> Unit) {
    val center = VoiceCenter.get(LocalContext.current)
    var page by remember { mutableStateOf<VoicePage>(VoicePage.Main) }
    BackHandler(enabled = page != VoicePage.Main) { page = VoicePage.Main }
    when (val p = page) {
        VoicePage.Main -> VoiceMain(hub, center, onBack, onLink = { page = VoicePage.Link(it) }, onPick = { page = VoicePage.Pick(it) })
        is VoicePage.Link -> VoiceLink(center, p.service) { page = VoicePage.Main }
        is VoicePage.Pick -> VoicePick(hub, center, p.ai) { page = VoicePage.Main }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, color = Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp))
}

@Composable
private fun VoiceMain(hub: Hub, center: VoiceCenter, onBack: () -> Unit, onLink: (SpeechService) -> Unit, onPick: (String) -> Unit) {
    val settings by center.settings.collectAsStateWithLifecycle()
    val connections by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val down by center.passes.down.collectAsStateWithLifecycle()
    val ready = remember(settings, connections, down) { center.ready() }
    LaunchedEffect(Unit) { center.refreshVoices() }
    val ais = remember(connections, agents) { hub.contacts().filter { it.id != Hub.DEMO }.map { center.aiFor(it.id) }.distinct() }

    Page(onBack, title = "Voice") {
        if (ais.isNotEmpty()) {
            Label("Who sounds like what")
            CardGroup {
                ais.forEachIndexed { i, ai ->
                    if (i > 0) RowDivider()
                    val service = VoicePlan.serviceFor(ai, ready, settings.elevenOn)
                    val voice = service?.let { s -> center.voiceFor(s, ai)?.let { id -> center.voicesOf(s).firstOrNull { it.id == id } } }
                    val detail = if (service == null || voice == null) "Phone's built-in voice" else "${voice.name} · ${service.name}"
                    ListRow(
                        Brands.of(ai).name, detail, onClick = { if (service != null) onPick(ai) },
                        leading = { AiBadge(Brands.of(ai), "idle", Modifier.size(52.dp)) },
                    ) { if (service != null) Icon(Glyph.NEXT, Muted, 18.dp) }
                }
            }
        }
        Label("Speech accounts")
        CardGroup {
            SpeechService.all.filter { it != ElevenSpeech }.forEachIndexed { i, s ->
                if (i > 0) RowDivider()
                val on = s.id in ready
                ListRow(
                    if (s == OpenAiSpeech) "OpenAI" else s.name, if (on) "Linked" else "Add key", onClick = { onLink(s) },
                    leading = { AiBadge(Brands.of(s.id), "idle", Modifier.size(52.dp)) },
                ) { if (on) Icon(Glyph.CHECK, Good, 18.dp) else Icon(Glyph.PLUS, Muted, 18.dp) }
            }
        }
        if ("claude" in ais && !settings.elevenOn) {
            Text(
                "Claude has no voice for other apps, so it uses one from a linked account.",
                color = Muted, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
        Label("Extra")
        CardGroup {
            // The key can be here, or stay on the person's own server and only lend passes.
            val lent = settings.elevenFromComputer && ElevenSpeech.id !in settings.keys
            val linked = lent || ElevenSpeech.id in ready
            ListRow(
                "ElevenLabs",
                when {
                    !linked -> "Add key"
                    lent && settings.elevenOn && down != null -> down.orEmpty()
                    settings.elevenOn -> "On for every AI"
                    lent -> "Ready. The key stays on your server."
                    else -> "Off"
                },
                onClick = { if (lent) center.turnEleven(!settings.elevenOn) else onLink(ElevenSpeech) },
                leading = { Text("E", color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold) },
            ) {
                if (linked) {
                    Switch(settings.elevenOn, onCheckedChange = { center.turnEleven(it) })
                } else {
                    Icon(Glyph.PLUS, Muted, 18.dp)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun VoiceLink(center: VoiceCenter, service: SpeechService, onBack: () -> Unit) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val settings by center.settings.collectAsStateWithLifecycle()
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val own = service.id in settings.keys
    val shown = if (service == OpenAiSpeech) "OpenAI" else service.name

    Page(onBack, title = shown, bottom = {
        BigButton(if (busy) "Checking…" else "Link", enabled = key.isNotBlank() && !busy) {
            busy = true
            error = null
            scope.launch {
                center.link(service, key).onSuccess { onBack() }.onFailure { error = it.message ?: "That didn't work." }
                busy = false
            }
        }
        if (own) QuietButton("Unlink", Bad) { center.unlink(service); onBack() }
    }) {
        Spacer(Modifier.height(16.dp))
        Heading(if (own) "$shown is linked" else "Link $shown")
        Spacer(Modifier.height(20.dp))
        val steps = if (service == ElevenSpeech) {
            listOf("Create a key and set a credit limit.", "Allow Text to Speech, Speech to Text and Voices.", "Paste it here.")
        } else {
            listOf("Create a key.", "Paste it here.")
        }
        steps.forEachIndexed { i, s ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill("${i + 1}", Brand)
                Text(s, color = Ink, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.padding(start = 12.dp))
            }
        }
        QuietButton("Open $shown", Brand) { uri.openUri(service.keyUrl) }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = key, onValueChange = { key = it.trim(); error = null }, placeholder = { Text("$shown key", color = Muted) },
            singleLine = true, visualTransformation = PasswordVisualTransformation(), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
            trailingIcon = { TextButton(onClick = { readClipboard(context)?.let { key = it.trim(); error = null } }) { Text("Paste") } },
        )
        error?.let { Text(it, color = Bad, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp)) }
        val bill = when (service) {
            OpenAiSpeech -> "OpenAI bills speech separately from ChatGPT Plus or Pro."
            GrokSpeech -> "xAI bills speech separately from SuperGrok."
            GeminiSpeech -> "Google can use what you say on its free tier."
            ElevenSpeech -> "Uses your ElevenLabs credits."
        }
        Text(bill, color = Muted, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 14.dp))
    }
}

@Composable
private fun VoicePick(hub: Hub, center: VoiceCenter, ai: String, onBack: () -> Unit) {
    val settings by center.settings.collectAsStateWithLifecycle()
    val name = Brands.of(ai).name
    val service = remember(settings) { center.serviceFor(ai) }
    Page(onBack = { hub.tts.stop(); onBack() }, title = "$name's voice") {
        if (service == null) return@Page
        Label(service.name)
        val chosen = center.voiceFor(service, ai)
        CardGroup {
            center.voicesOf(service).forEachIndexed { i, v ->
                if (i > 0) RowDivider()
                ListRow(
                    v.name, v.note.ifBlank { null },
                    onClick = {
                        // Picking plays it, so choosing by ear takes one tap per voice.
                        center.pickVoice(service, ai, v.id)
                        hub.tts.speak(Emotions.reply("Hi, this is how $name will sound."), Cast.byId(ai), agent = ai)
                    },
                    leading = { Icon(Glyph.PLAY, Ink, 20.dp) },
                ) { Tick(v.id == chosen) }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
