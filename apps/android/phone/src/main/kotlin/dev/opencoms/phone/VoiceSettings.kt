package dev.opencoms.phone

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.draw.clip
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
import dev.opencoms.protocol.Problems
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.launch

private sealed interface VoicePage {
    data object Main : VoicePage
    /** [forAi]: opened from that AI's page, so it should use the account once it's linked. */
    data class Link(val service: SpeechService, val forAi: String? = null) : VoicePage
    data class Pick(val ai: String) : VoicePage
    data object OnPhone : VoicePage
    data object Listening : VoicePage
}

/** Whose voice each AI uses, and which speech accounts are linked. The watch has no voice settings of its own. */
@Composable
internal fun VoiceSettingsScreen(hub: Hub, onBack: () -> Unit) {
    val center = VoiceCenter.get(LocalContext.current)
    var page by remember { mutableStateOf<VoicePage>(VoicePage.Main) }
    fun back() { page = (page as? VoicePage.Link)?.forAi?.let { VoicePage.Pick(it) } ?: VoicePage.Main }
    BackHandler(enabled = page != VoicePage.Main) { back() }
    when (val p = page) {
        VoicePage.Main -> VoiceMain(hub, center, onBack, onLink = { page = VoicePage.Link(it) }, onPick = { page = VoicePage.Pick(it) }, onKokoro = { page = VoicePage.OnPhone }, onListening = { page = VoicePage.Listening })
        VoicePage.Listening -> ListeningPage(hub, center, onLink = { page = VoicePage.Link(it) }) { page = VoicePage.Main }
        VoicePage.OnPhone -> KokoroVoices(center) { page = VoicePage.Main }
        is VoicePage.Link -> if (p.service == ElevenSpeech) ElevenConnect(hub, center) { back() }
        else VoiceLink(center, p.service, onLinked = { p.forAi?.let { center.chooseService(it, p.service) } }) { back() }
        is VoicePage.Pick -> VoicePick(hub, center, p.ai, onLink = { page = VoicePage.Link(it, p.ai) }) { page = VoicePage.Main }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, color = Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp))
}

@Composable
private fun VoiceMain(hub: Hub, center: VoiceCenter, onBack: () -> Unit, onLink: (SpeechService) -> Unit, onPick: (String) -> Unit, onKokoro: () -> Unit, onListening: () -> Unit) {
    val settings by center.settings.collectAsStateWithLifecycle()
    val connections by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val down by center.passes.down.collectAsStateWithLifecycle()
    val checks by center.checks.collectAsStateWithLifecycle()
    val ready = remember(settings, connections, down) { center.ready() }
    LaunchedEffect(Unit) { center.refreshVoices() }
    val ais = remember(connections, agents) { hub.contacts().filter { it.id != Hub.DEMO }.map { center.aiFor(it.id) }.distinct() }

    Page(onBack, title = "Voice") {
        if (ais.isNotEmpty()) {
            Label("Who sounds like what")
            CardGroup {
                ais.forEachIndexed { i, ai ->
                    if (i > 0) RowDivider()
                    val service = VoicePlan.serviceFor(ai, ready, settings.elevenOn, settings.choices[ai])
                    val voice = service?.let { s -> center.voiceFor(s, ai)?.let { id -> center.voicesOf(s).firstOrNull { it.id == id } } }
                    val detail = if (service == null || voice == null) "Phone's built-in voice" else "${voice.name} · ${from(service, ai)}"
                    ListRow(
                        Brands.of(ai).name, detail, onClick = { onPick(ai) },
                        leading = { AiBadge(Brands.of(ai), "idle", Modifier.size(52.dp)) },
                        below = { OwnVoicePill(ai, service, ready, checks) },
                    ) { Icon(Glyph.NEXT, Muted, 18.dp) }
                }
            }
        }
        val hears = remember(settings, connections, down) { center.listenerToTry("") }
        Label("Listening")
        CardGroup {
            ListRow(
                "Speech to text", if (hears == null) "Not set up" else "With ${hears.name}", onClick = onListening,
                leading = { if (hears != null) AiBadge(Brands.of(hears.id), "idle", Modifier.size(52.dp)) else Icon(Glyph.MIC, Muted, 22.dp) },
            ) { Icon(Glyph.NEXT, Muted, 18.dp) }
        }
        Label("Speech accounts")
        CardGroup {
            VoicePlan.COMPANIES.forEachIndexed { i, s ->
                if (i > 0) RowDivider()
                val on = s.id in ready
                ListRow(
                    account(s), if (on) "Linked" else "Add key", onClick = { onLink(s) },
                    leading = { AiBadge(Brands.of(s.id), "idle", Modifier.size(52.dp)) },
                ) { if (on) Icon(Glyph.CHECK, Good, 18.dp) else Icon(Glyph.PLUS, Muted, 18.dp) }
            }
        }
        Label("Extra")
        CardGroup {
            // The key can be here, or stay on the person's own server and only lend passes.
            val lent = settings.elevenFromComputer && ElevenSpeech.id !in settings.keys
            val linked = lent || ElevenSpeech.id in ready
            ListRow(
                "ElevenLabs",
                when {
                    !linked -> "Connect"
                    lent && settings.elevenOn && down != null -> down.orEmpty()
                    settings.elevenOn -> {
                        val others = ais.filter { VoicePlan.serviceFor(it, ready, true, settings.choices[it]) != ElevenSpeech }
                        if (others.isEmpty()) "On for every agent" else "On, except for ${others.joinToString { Brands.of(it).name }}"
                    }
                    lent -> "Ready, with the key on your server"
                    hears == ElevenSpeech -> "Only listens"
                    else -> "Off"
                },
                onClick = { onLink(ElevenSpeech) },
                leading = { AiBadge(Brands.of(ElevenSpeech.id), "idle", Modifier.size(52.dp)) },
            ) {
                if (linked) {
                    Switch(settings.elevenOn, onCheckedChange = { center.turnEleven(it) })
                } else {
                    Icon(Glyph.PLUS, Muted, 18.dp)
                }
            }
            if (center.kokoro.fits) {
                RowDivider()
                KokoroRow(center.kokoro, onKokoro)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Who turns speech into text, for the watch and this phone. */
@Composable
private fun ListeningPage(hub: Hub, center: VoiceCenter, onLink: (SpeechService) -> Unit, onBack: () -> Unit) {
    val settings by center.settings.collectAsStateWithLifecycle()
    val connections by hub.connections.collectAsStateWithLifecycle()
    val down by center.passes.down.collectAsStateWithLifecycle()
    val checks by center.checks.collectAsStateWithLifecycle()
    val ready = remember(settings, connections, down) { center.ready() }
    val used = remember(settings, connections, down) { center.listenerToTry("") }
    LaunchedEffect(used) { if (used != null && center.checks.value[used.id]?.hears != VoiceCheck.Works) center.check(used, "claude") }
    Page(onBack, title = "Speech to text") {
        Label("Used on your watch and phone")
        CardGroup {
            val linked = VoicePlan.listeners(ready)
            (linked + SpeechService.all.filter { it.listens && it !in linked }).forEachIndexed { i, s ->
                if (i > 0) RowDivider()
                ListRow(
                    s.name, if (s in linked) null else "Needs ${article(account(s))} key",
                    onClick = { if (s in linked) center.chooseListener(s) else onLink(s) },
                    leading = { AiBadge(Brands.of(s.id), "idle", Modifier.size(52.dp)) },
                ) { if (s in linked) Tick(s == used) else Icon(Glyph.PLUS, Muted, 18.dp) }
            }
        }
        if (used != null) {
            val check = checks[used.id]
            Column(Modifier.fillMaxWidth().padding(top = 16.dp).clip(RoundedCornerShape(20.dp)).background(Card).padding(16.dp)) {
                CheckLine("Listening", true, check?.hears)
                if (check?.busy != true) QuietButton("Test again", Brand) { center.check(used, "claude") }
            }
        }
    }
}

/** Tap to download, tap again to stop; once it's there, the row opens its voices. */
@Composable
private fun KokoroRow(kokoro: Kokoro, onOpen: () -> Unit) {
    val state by kokoro.state.collectAsStateWithLifecycle()
    ListRow(
        "Kokoro",
        when (val s = state) {
            Kokoro.State.Missing -> "Free, runs on this phone · 330 MB"
            is Kokoro.State.Downloading -> "Downloading ${(s.part * 100).toInt()}%"
            Kokoro.State.Ready -> "On this phone"
            is Kokoro.State.Failed -> s.why
        },
        onClick = {
            when (state) {
                Kokoro.State.Ready -> onOpen()
                is Kokoro.State.Downloading -> kokoro.pause()
                else -> kokoro.get()
            }
        },
        leading = { KokoroMark() },
    ) {
        when (state) {
            Kokoro.State.Ready -> Icon(Glyph.NEXT, Muted, 18.dp)
            is Kokoro.State.Downloading -> Icon(Glyph.CLOSE, Muted, 18.dp)
            else -> Icon(Glyph.PLUS, Muted, 18.dp)
        }
    }
}

/** Kokoro has no logo. This is its name, the Japanese word for heart. */
@Composable
private fun KokoroMark() = Text("心", color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)

@Composable
private fun KokoroVoices(center: VoiceCenter, onBack: () -> Unit) {
    val tuning by center.kokoro.tuning.collectAsStateWithLifecycle()
    // Downloaded before the app could do this.
    LaunchedEffect(Unit) { center.kokoro.tune() }
    val sampling by center.sampling.collectAsStateWithLifecycle()
    fun leave() { center.stopPlaying(); onBack() }
    BackHandler { leave() }
    Page(::leave, title = "Kokoro", bottom = { QuietButton("Remove", Bad) { leave(); center.kokoro.remove() } }) {
        Label("Voices")
        CardGroup {
            KokoroSpeech.voices.forEachIndexed { i, v ->
                if (i > 0) RowDivider()
                val now = sampling?.takeIf { it.voice == v.id }
                val detail = when {
                    now == null -> v.note.ifBlank { null }
                    now.problem != null -> now.problem
                    now.sounding -> if (now.muted) "Playing, but the volume is off" else "Playing"
                    else -> "Getting ready…"
                }
                ListRow(v.name, detail, onClick = { center.play(KokoroSpeech, v.id) }, leading = { Icon(Glyph.PLAY, Ink, 20.dp) }) { }
            }
        }
        val context = LocalContext.current
        tuning?.let { t ->
            val best = t.best?.second
            val (text, color) = when {
                t.running -> "Finding the fastest setting, ${t.step} of ${t.of}" to Brand
                best == null -> return@let
                best > 1f -> "Too slow on this phone" to Warn
                else -> "Fast enough on this phone" to Good
            }
            Text(text, color = color, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 14.dp))
            if (!t.running) {
                QuietButton("Copy details", Brand) { 
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Kokoro", center.kokoroDetails()))
                }
                QuietButton("Test again", Brand) { center.kokoro.tune(again = true) }
            }
        }
    }
}

@Composable
private fun VoiceLink(center: VoiceCenter, service: SpeechService, onLinked: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val settings by center.settings.collectAsStateWithLifecycle()
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val own = service.id in settings.keys
    val shown = account(service)

    Page(onBack, title = shown, bottom = {
        BigButton(if (busy) "Checking…" else "Link", enabled = key.isNotBlank() && !busy) {
            busy = true
            error = null
            scope.launch {
                center.link(service, key).onSuccess { onLinked(); onBack() }.onFailure { error = Problems.voice(it.message) }
                busy = false
            }
        }
        if (own) QuietButton("Unlink", Bad) { center.unlink(service); onBack() }
    }) {
        Spacer(Modifier.height(16.dp))
        Heading(if (own) "$shown is linked" else "Link $shown")
        Spacer(Modifier.height(20.dp))
        listOf("Create a key.", "Paste it here.").forEachIndexed { i, s ->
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
            ElevenSpeech -> "Uses your ElevenLabs credits." // has its own page, ElevenConnect
            KokoroSpeech -> "Free."
        }
        Text(bill, color = Muted, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 14.dp))
    }
}

/** The company that gives the key. */
private fun account(service: SpeechService) = if (service == OpenAiSpeech) "OpenAI" else service.name

private fun article(company: String) = if (company.first() in "AEIOU") "an $company" else "a $company"

/** Says so when a voice belongs to another AI, so it isn't taken for this one's own. */
private fun from(service: SpeechService, ai: String) =
    if (service == ElevenSpeech || service == KokoroSpeech || service.id == ai) service.name else "borrowed from ${service.name}"

@Composable
private fun OwnVoicePill(ai: String, used: SpeechService?, ready: Set<String>, checks: Map<String, VoiceCheck>) {
    val own = VoicePlan.ownService(ai)
    val check = own?.let { checks[it.id] }
    val (text, color) = when {
        own == null -> "No own voice" to Muted
        // Names whose key, and only stands out when there's no other good voice.
        own.id !in ready -> "Own voice needs ${article(account(own))} key" to if (used == null) Warn else Muted
        check?.busy == true -> "Testing own voice…" to Brand
        check?.failed == true -> "Own voice isn't working" to Bad
        check?.works == true -> "Own voice works" to Good
        else -> "Own voice not tested" to Brand
    }
    Spacer(Modifier.height(5.dp))
    Pill(text, color)
}

/** "ElevenLabs speaks and listens", or who does which. */
private fun doing(speaker: SpeechService, listener: SpeechService?) = when {
    speaker == listener -> "${speaker.name} speaks and listens"
    listener != null -> "${speaker.name} speaks, ${listener.name} listens"
    else -> "${speaker.name} speaks, the phone listens"
}

/**
 * Does this AI's company offer a voice, and does it work here? While that isn't linked, the same for the service
 * that stands in. [away] = why ElevenLabs, whose key is on the person's server, can't be used right now.
 */
@Composable
private fun VoiceBanner(ai: String, used: SpeechService?, listener: SpeechService?, away: String?, ready: Set<String>, checks: Map<String, VoiceCheck>, onTest: (SpeechService) -> Unit, onLink: (SpeechService) -> Unit) {
    val name = Brands.of(ai).name
    val own = VoicePlan.ownService(ai)
    val about = own?.takeIf { it.id in ready } ?: used ?: own
    val linked = about != null && about.id in ready
    val check = about?.let { checks[it.id] }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(20.dp)).background(Card).padding(16.dp)) {
        Text(
            when {
                own != null && about != own -> "${about?.let { doing(it, listener) }} for $name"
                own != null -> "$name has its own voice"
                ai == "openrouter" -> "OpenRouter voices don't work here yet"
                else -> "$name has no voice for other apps"
            },
            color = Ink, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium,
        )
        Text(
            when {
                own != null && about != own -> "$name also has its own voice. It's optional and needs ${article(account(own))} key."
                away != null && used == null -> "ElevenLabs can't be used right now: $away"
                own != null && !linked -> "To use it, add a key from ${account(own)}."
                own != null && used != own && used != null -> "Right now it uses ${used.name} instead."
                own != null -> "It's in use."
                used != null -> "${doing(used, listener)} for it."
                else -> "It uses the phone's built-in voice."
            },
            color = Muted, fontSize = 13.sp, lineHeight = 18.sp,
        )
        if (about == null) return@Column
        Spacer(Modifier.height(10.dp))
        CheckLine("Talking", linked, check?.talks)
        if (about.listens) CheckLine("Listening", linked, check?.hears)
        when {
            !linked -> {}
            check?.busy == true -> QuietButton("Testing…", Muted) { }
            else -> QuietButton(if (check == null) "Test" else "Test again", Brand) { onTest(about) }
        }
        if (own != null && own.id !in ready) QuietButton("Add ${account(own)} key", Brand) { onLink(own) }
    }
}

@Composable
internal fun CheckLine(what: String, linked: Boolean, part: VoiceCheck.Part?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(what, color = Ink, fontSize = 15.sp)
            if (part is VoiceCheck.Failed) Text(part.why, color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        val (text, color) = when {
            !linked -> "Needs a key" to Warn
            part == null -> "Not tested" to Muted
            part == VoiceCheck.Busy -> "Testing…" to Brand
            part == VoiceCheck.Works -> "Works" to Good
            else -> "Not working" to Bad
        }
        Pill(text, color)
    }
}

@Composable
private fun VoicePick(hub: Hub, center: VoiceCenter, ai: String, onLink: (SpeechService) -> Unit, onBack: () -> Unit) {
    val settings by center.settings.collectAsStateWithLifecycle()
    val connections by hub.connections.collectAsStateWithLifecycle()
    val down by center.passes.down.collectAsStateWithLifecycle()
    val checks by center.checks.collectAsStateWithLifecycle()
    val name = Brands.of(ai).name
    val ready = remember(settings, connections, down) { center.ready() }
    val service = VoicePlan.serviceFor(ai, ready, settings.elevenOn, settings.choices[ai])
    val listener = remember(settings, connections, down) { center.listenerFor(ai) }
    val about = VoicePlan.ownService(ai)?.takeIf { it.id in ready } ?: service
    val away = down?.takeIf { settings.elevenOn && settings.elevenFromComputer && ElevenSpeech.id !in ready }
    // Also after a failure: the computer or the network may be back by now.
    LaunchedEffect(about) { if (about != null && center.checks.value[about.id]?.works != true) center.check(about, ai) }
    Page(onBack = { hub.tts.stop(); onBack() }, title = "$name's voice") {
        VoiceBanner(ai, service, listener, away, ready, checks, onTest = { center.check(it, ai) }, onLink = onLink)
        if (service == null) return@Page
        val options = VoicePlan.options(ready, settings.elevenOn)
        if (options.size > 1) {
            Label("Speak with")
            CardGroup {
                options.forEachIndexed { i, s ->
                    if (i > 0) RowDivider()
                    ListRow(
                        s.name, when (s) { ElevenSpeech -> null; KokoroSpeech -> "On this phone"; else -> if (s.id == ai) "Its own voice" else "Borrowed" },
                        onClick = { hub.tts.stop(); center.chooseService(ai, s) },
                        leading = {
                            if (s == KokoroSpeech) KokoroMark()
                            else AiBadge(Brands.of(s.id), "idle", Modifier.size(52.dp))
                        },
                    ) { Tick(s == service) }
                }
            }
        }
        Label("${service.name} voices")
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
