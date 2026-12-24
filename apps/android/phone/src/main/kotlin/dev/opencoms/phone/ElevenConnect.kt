package dev.opencoms.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Emotions
import dev.opencoms.protocol.Problems
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.launch

private enum class ConnectStep { MAKE, PASTE, TRY }

/**
 * Walks through connecting ElevenLabs. It has no sign-in for other apps that covers listening too, so a key it is:
 * make one there, paste it here, hear that it works.
 */
@Composable
internal fun ElevenConnect(hub: Hub, center: VoiceCenter, onBack: () -> Unit) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val settings by center.settings.collectAsStateWithLifecycle()
    val checks by center.checks.collectAsStateWithLifecycle()
    var step by remember { mutableStateOf(if (ElevenSpeech.id in settings.keys) ConnectStep.TRY else ConnectStep.MAKE) }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val check = checks[ElevenSpeech.id]
    // Any AI will do for the test; this one is also heard.
    val ai = remember { hub.contacts().firstOrNull { it.id != Hub.DEMO }?.let { center.aiFor(it.id) } ?: "claude" }

    fun connect() {
        if (busy || key.isBlank()) return
        busy = true
        error = null
        scope.launch {
            center.link(ElevenSpeech, key).onSuccess { key = ""; step = ConnectStep.TRY }.onFailure { error = Problems.voice(it.message) }
            busy = false
        }
    }
    fun leave() {
        hub.tts.stop()
        if (step == ConnectStep.PASTE) step = ConnectStep.MAKE else onBack()
    }
    BackHandler { leave() }
    LaunchedEffect(step) { if (step == ConnectStep.TRY && center.checks.value[ElevenSpeech.id]?.works != true) center.check(ElevenSpeech, ai) }

    Page(onBack = { leave() }, title = "ElevenLabs", bottom = {
        when (step) {
            ConnectStep.MAKE -> {
                BigButton("Open ElevenLabs") { uri.openUri(ElevenSpeech.keyUrl); step = ConnectStep.PASTE }
                QuietButton("I have a key", Brand) { step = ConnectStep.PASTE }
            }
            ConnectStep.PASTE -> {
                // One tap after coming back from the browser: paste and check.
                BigButton(if (busy) "Checking…" else if (key.isBlank()) "Paste key" else "Connect", enabled = !busy) {
                    if (key.isBlank()) {
                        val copied = readClipboard(context)
                        if (copied == null) error = "Copy the key in ElevenLabs first." else key = copied
                    }
                    connect()
                }
                QuietButton("Open ElevenLabs again", Brand) { uri.openUri(ElevenSpeech.keyUrl) }
            }
            ConnectStep.TRY -> {
                BigButton("Done") { hub.tts.stop(); onBack() }
                QuietButton("Use another key", Brand) { hub.tts.stop(); step = ConnectStep.MAKE }
                QuietButton("Disconnect", Bad) { hub.tts.stop(); center.unlink(ElevenSpeech); onBack() }
            }
        }
    }) {
        Progress(step.ordinal, ConnectStep.entries.size)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { AiBadge(Brands.of(ElevenSpeech.id), "idle", Modifier.size(120.dp)) }
        when (step) {
            ConnectStep.MAKE -> {
                Heading("Make a key", "In ElevenLabs, tap Create Key and set it like this.")
                Spacer(Modifier.height(16.dp))
                CardGroup {
                    KeySetting("Text to Speech", "On")
                    KeySetting("Speech to Text", "On")
                    KeySetting("Voices", "Read")
                    KeySetting("Everything else", "Off", Muted)
                    KeySetting("Credit limit", "You choose", Muted)
                }
                Text("Then copy the key. ElevenLabs shows it only once.", color = Muted, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(16.dp))
            }
            ConnectStep.PASTE -> {
                Heading("Paste your key", "It's stored encrypted on this phone.")
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = key, onValueChange = { key = it.trim(); error = null }, placeholder = { Text("sk_…", color = Muted) }, enabled = !busy,
                    singleLine = true, visualTransformation = PasswordVisualTransformation(), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = Bad, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 8.dp)) }
            }
            ConnectStep.TRY -> {
                Heading(
                    when {
                        check?.works == true -> "ElevenLabs works"
                        check?.failed == true -> "Almost there"
                        else -> "Trying it out"
                    },
                    if (check?.works == true && !settings.elevenOn) "It's connected, but turned off." else null,
                )
                Spacer(Modifier.height(16.dp))
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).padding(16.dp)) {
                    CheckLine("Talking", true, check?.talks)
                    CheckLine("Listening", true, check?.hears)
                    val fix = when {
                        check?.talks is VoiceCheck.Failed -> "Text to Speech"
                        check?.hears is VoiceCheck.Failed -> "Speech to Text"
                        else -> null
                    }
                    if (fix != null) {
                        Text("Check in ElevenLabs that this key allows $fix.", color = Ink, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 8.dp))
                        Row {
                            QuietButton("Open ElevenLabs", Brand) { uri.openUri(ElevenSpeech.keyUrl) }
                            QuietButton("Test again", Brand) { center.check(ElevenSpeech, ai) }
                        }
                    }
                }
                if (check?.works == true && settings.elevenOn && center.serviceFor(ai) == ElevenSpeech) {
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                        QuietButton("Hear it", Brand) {
                            hub.tts.speak(Emotions.reply("Hi, this is how ${Brands.of(ai).name} will sound."), Cast.byId(ai), agent = ai)
                        }
                    }
                }
            }
        }
    }
}

/** One line of the key's settings, as they should look on the ElevenLabs page. */
@Composable
private fun KeySetting(name: String, value: String, color: Color = Good) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, color = Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Pill(value, color)
    }
}
