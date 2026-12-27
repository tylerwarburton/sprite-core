package dev.opencoms.phone

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentModes
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.FileShelf
import dev.opencoms.protocol.withWait
import kotlinx.coroutines.delay
import dev.opencoms.ui.AiBadge

private fun watchColor(all: List<Watch>?) = when (all?.firstOrNull()?.link) {
    WatchLink.NEARBY, WatchLink.ONLINE -> Good
    WatchLink.NO_APP, WatchLink.LOST -> Warn
    WatchLink.SILENT, WatchLink.CHECKING, null -> Muted
}

@Composable
internal fun HomeScreen(hub: Hub, openChat: String?, onChatOpened: () -> Unit, onInbox: () -> Unit, onSettings: () -> Unit, onAdd: () -> Unit, onWatch: () -> Unit, onVoice: () -> Unit, onView: (Attachment) -> Unit, onAgent: (String) -> Unit = {}, openAsk: String? = null, onAskOpened: () -> Unit = {}, onRecorder: () -> Unit = {}) {
    val items by hub.items.collectAsStateWithLifecycle()
    val messages by hub.inbox.items.collectAsStateWithLifecycle()
    val busy by hub.busy.collectAsStateWithLifecycle()
    val watches by hub.watches.all.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val relayState by hub.relay.state.collectAsStateWithLifecycle()
    val playing by hub.tts.playing.collectAsStateWithLifecycle()
    val recorderOn by hub.recorder.on.collectAsStateWithLifecycle()
    // Its name, and where each agent runs, can arrive after the agents.
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val writers = remember(messages) { messages.map { it.contactId }.toSet() }
    val contacts = remember(conns, agents, relayState, writers, setup) { hub.contacts() }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var reading by rememberSaveable { mutableStateOf<String?>(null) }
    var reporting by remember { mutableStateOf<ChatItem?>(null) }
    LaunchedEffect(openChat) {
        if (openChat != null) {
            selected = openChat
            reading = null
            onChatOpened()
        }
    }
    val contact = contacts.firstOrNull { it.id == selected } ?: contacts.first()
    LifecycleResumeEffect(contact.id) {
        hub.onShown(contact.id)
        onPauseOrDispose { hub.onHidden(contact.id) }
    }
    // Asked when there is a reason for it: the person just sent something and may leave before the answer.
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val unread = remember(messages, contacts) { messages.filterNot { it.read }.map { it.contactId }.toSet().intersect(contacts.map { it.id }.toSet()) }
    val character = Cast.byId(contact.id)
    val brand = Brands.of(contact.kind, contact.name)
    val accent = Color(brand.accent)
    fun mood(id: String) = when {
        playing?.agent == id -> playing?.emotion ?: "talking"
        id in busy -> "thinking"
        else -> "idle"
    }

    val approvals by hub.approvals.state.collectAsStateWithLifecycle()
    val answering by hub.approvals.sending.collectAsStateWithLifecycle()
    LaunchedEffect(openAsk) {
        if (openAsk != null) {
            reading = openAsk
            onAskOpened()
        }
    }
    val asks = approvals?.items.orEmpty()
    val page = asks.firstOrNull { it.id == reading }
    LifecycleResumeEffect(page?.id) {
        hub.approvalAlerts.onShown(page?.id)
        onPauseOrDispose { hub.approvalAlerts.onHidden() }
    }
    page?.let { a ->
        return ApprovalPage(a, answering[a.id], onBack = { reading = null }) { hub.approvals.answer(a, it) }
    }
    /** To the page where it can be told to ask less, if it asks every time now. */
    fun less(a: Approval): (() -> Unit)? {
        val asksAlways = approvals?.modes?.any { it.agent == a.agent && it.mode == AgentModes.ASK && AgentModes.AUTO in it.offers } == true
        val vendor = agents.firstOrNull { it.id == a.agent }?.vendor ?: return null
        return { onAgent(vendor) }.takeIf { asksAlways }
    }
    val (here, elsewhere) = asks.partition { Hub.PC + it.agent == contact.id }

    Column(Modifier.fillMaxSize()) {
        TopBar(
            "OpenComs",
            left = { IconButton(Glyph.MENU, "Settings", onSettings, dot = if (rememberParts(hub).notable) Brand else null) },
            right = {
                Row {
                    if (recorderOn) IconButton(Glyph.RECORD, "Recorder", onRecorder)
                    IconButton(Glyph.INBOX, "Inbox", onInbox, dot = if (unread.isNotEmpty()) Brand else null)
                    IconButton(Glyph.WATCH, "Watch: ${watchLabel(watches)}", onWatch, dot = watchColor(watches))
                }
            },
        )
        RecordingPill(hub.recorder, onRecorder)
        AgentPicker(hub, contacts, contact.id, unread, ::mood, onSelect = { selected = it }, onAdd = onAdd)

        ApprovalBanner(elsewhere.filter { it.isOpen }) { reading = it.id }
        AgentNewsBanner(hub, onAgent, onAdd)

        val thread = items.filter { it.agent == contact.id }
        // the reply shows itself growing, so dots only until its first words arrive
        val doing by hub.doing.collectAsStateWithLifecycle()
        val waiting = contact.id in busy && (thread.lastOrNull()?.fromUser != false || contact.id in doing)
        if (thread.isEmpty() && here.isEmpty() && !waiting) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                AiBadge(brand, mood(contact.id), Modifier.size(208.dp))
                Spacer(Modifier.height(4.dp))
                Text(contact.name, color = Ink, fontSize = 32.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(contact.detail.replaceFirstChar { it.uppercase() }, color = Muted, fontSize = 16.sp, textAlign = TextAlign.Center)
                if (contact.kind == "mock") {
                    Spacer(Modifier.height(20.dp))
                    QuietButton("Connect an agent", Brand, onSettings)
                }
            }
        } else {
            val listState = rememberLazyListState()
            val count = thread.size + here.size + if (waiting) 1 else 0
            LaunchedEffect(contact.id, count) { if (count > 0) listState.animateScrollToItem(count - 1) }
            // The keyboard or picked files take room from below, so what was at the bottom moves up with them.
            LaunchedEffect(listState) {
                var before = 0
                snapshotFlow { listState.layoutInfo.viewportSize.height }.collect { now ->
                    if (now in 1 until before) listState.scrollBy((before - now).toFloat())
                    before = now
                }
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), state = listState,
                contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom),
            ) {
                items(thread, key = { it.id }) { item ->
                    Bubble(item, accent, hub.files, onView, onReport = { reporting = item }.takeIf { contact.id != Hub.DEMO }) { item.reply?.let { hub.tts.speak(it, character, agent = item.agent) } }
                    if (item.ask != null) Choices(hub, item, Modifier.padding(top = 8.dp))
                }
                items(here, key = { "ask:" + it.id }) { a -> ApprovalCard(a, answering[a.id], onRead = { reading = a.id }, onLess = less(a)) { hub.approvals.answer(a, it) } }
                if (waiting) item(key = "typing") { TypingDots(accent, contact.name, doing[contact.id]) }
            }
        }
        if (contact.id != Hub.DEMO) BuiltInVoiceNotice(contact.id, conns, onVoice)
        val context = LocalContext.current
        val talk = {
            hub.tts.stop()
            context.startActivity(Intent(context, TalkActivity::class.java).putExtra(TalkActivity.EXTRA_CONTACT, contact.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        Composer(contact, accent, hub.files, onTalk = talk.takeIf { contact.id != Hub.DEMO }) { text, files ->
            hub.sendFromPhone(contact.id, text, files)
            if (Build.VERSION.SDK_INT >= 33 && !hub.notifier.allowed) askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    reporting?.let { ReportPage(it, contact.kind, contact.name, onBack = { reporting = null }) }
}

/** Says so when replies come in Android's own voice, on the phone or the watch. A tap opens the Voice screen. */
@Composable
private fun BuiltInVoiceNotice(contactId: String, conns: List<Connection>, onFix: () -> Unit) {
    val center = VoiceCenter.get(LocalContext.current)
    val settings by center.settings.collectAsStateWithLifecycle()
    val problem by center.problem.collectAsStateWithLifecycle()
    // conns: a key an AI is connected with also gives it a voice
    val linked = remember(contactId, settings, conns) { center.serviceFor(center.aiFor(contactId)) != null }
    if (linked && problem == null) return
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp)).background(Card)
            .clickable(onClickLabel = "Fix the voice", onClick = onFix).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(if (settings.kokoro) "Using Kokoro" else "Using the built-in voice", color = Warn, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(
                when {
                    linked -> problem.orEmpty()
                    else -> "No voice is linked yet."
                },
                color = Muted, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text("Fix", color = Brand, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Composer(contact: Hub.Contact, accent: Color, files: ChatFiles, onTalk: (() -> Unit)?, onSend: (String, List<Attachment>) -> Unit) {
    val name = contact.name
    var draft by rememberSaveable { mutableStateOf("") }
    var adding by rememberSaveable { mutableStateOf(false) }
    val picked = files.drafts.collectAsStateWithLifecycle().value[contact.id].orEmpty()
    val takesFiles = contact.takes.isNotEmpty()
    val ready = (draft.isNotBlank() || picked.isNotEmpty()) && picked.all { it.files != null }
    val send = {
        if (ready) {
            onSend(draft.trim(), files.take(contact.id))
            draft = ""
            adding = false
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp).clip(RoundedCornerShape(28.dp)).background(Card)) {
        if (picked.isNotEmpty()) {
            LazyRow(contentPadding = PaddingValues(start = 16.dp, end = 10.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(picked, key = { it.key }) { d -> DraftTile(files, d) { files.remove(contact.id, d.key) } }
            }
        }
        AnimatedVisibility(adding && takesFiles) {
            AddRow(files, "file" in contact.takes) { uris ->
                adding = false
                files.add(contact.id, uris, contact.takes)
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = if (takesFiles) 6.dp else 20.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.Bottom) {
            if (takesFiles) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "Add") { adding = !adding }.semantics { contentDescription = "Add picture or file" },
                    contentAlignment = Alignment.Center,
                ) { Icon(if (adding) Glyph.CLOSE else Glyph.PLUS, if (adding) Muted else Ink, if (adding) 16.dp else 22.dp) }
                Spacer(Modifier.width(4.dp))
            }
            BasicTextField(
                value = draft, onValueChange = { draft = it }, maxLines = 5,
                textStyle = TextStyle(color = Ink, fontSize = 16.sp, lineHeight = 22.sp), cursorBrush = SolidColor(Brand),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
                modifier = Modifier.weight(1f).heightIn(min = 44.dp).semantics { contentDescription = "Message $name" },
                decorationBox = { field ->
                    Box(Modifier.padding(vertical = 11.dp), contentAlignment = Alignment.CenterStart) {
                        if (draft.isEmpty()) Text("Message $name", color = Muted, fontSize = 16.sp, lineHeight = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                },
            )
            Spacer(Modifier.width(8.dp))
            if (onTalk != null && draft.isBlank() && picked.isEmpty()) {
                // Nothing to send yet, so the same spot offers to talk instead.
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(Hairline).clickable(onClickLabel = "Talk", onClick = onTalk).semantics { contentDescription = "Talk to $name" },
                    contentAlignment = Alignment.Center,
                ) { Icon(Glyph.MIC, Ink, 22.dp) }
            } else {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(if (ready) accent else Hairline).clickable(enabled = ready, onClickLabel = "Send", onClick = send)
                        .semantics { contentDescription = "Send" },
                    contentAlignment = Alignment.Center,
                ) { Icon(Glyph.SEND, if (ready) Bg else Muted, 20.dp) }
            }
        }
    }
}

/** Where a picture or file can come from. None of these needs a permission: Android's own screens do the picking. */
@Composable
private fun AddRow(files: ChatFiles, takesAny: Boolean, onPicked: (List<Uri>) -> Unit) {
    // kept as text, because Android may close the app while the camera is open
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> target?.let { if (ok) onPicked(listOf(Uri.parse(it))) } }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(FileShelf.MAX_FILES)) { if (it.isNotEmpty()) onPicked(it) }
    val any = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) onPicked(it) }
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        @Composable
        fun choice(glyph: Glyph, label: String, onClick: () -> Unit) {
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).background(Hairline).clickable { runCatching(onClick) }.padding(vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(glyph, Ink, 24.dp)
                Spacer(Modifier.height(6.dp))
                Text(label, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
        choice(Glyph.CAMERA, "Camera") {
            val uri = files.cameraTarget()
            target = uri.toString()
            camera.launch(uri)
        }
        choice(Glyph.PICTURE, "Photos") { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
        if (takesAny) choice(Glyph.FILE, "Files") { any.launch(arrayOf("*/*")) }
    }
}

@Composable
private fun Bubble(item: ChatItem, accent: Color, files: ChatFiles, onView: (Attachment) -> Unit, onReport: (() -> Unit)?, onPlay: () -> Unit) {
    val mine = item.fromUser
    val speaks = item.reply != null && item.reply.spoken.isNotBlank()
    val report = onReport.takeIf { !mine && !item.isPart && item.problem == null }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (mine && item.attachments.isNotEmpty()) Attachments(files, item.attachments, onView)
        if (item.text.isNotBlank()) {
            Column(
                Modifier.widthIn(max = if (mine) 300.dp else 340.dp)
                    .clip(RoundedCornerShape(20.dp, 20.dp, if (mine) 6.dp else 20.dp, if (mine) 20.dp else 6.dp))
                    .background(if (mine) Color(0xFF2A3342) else Card)
                    .then(if (speaks) Modifier.clickable(onClickLabel = "Play aloud", onClick = onPlay) else Modifier)
                    .padding(horizontal = 16.dp, vertical = 11.dp),
            ) {
                if (mine || item.isPart) Text(item.text, color = Ink, fontSize = 16.sp, lineHeight = 22.sp) else RichText(item.text, accent)
                item.problem?.takeIf { it.isNotBlank() }?.let { Details(it) }
                if (speaks || report != null) {
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (speaks) {
                            Icon(Glyph.PLAY, accent, 12.dp)
                            Spacer(Modifier.width(6.dp))
                            Text("Play", color = accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.width(12.dp))
                        }
                        report?.let { ReportLink(it) }
                    }
                }
            }
        }
        if (!mine && item.attachments.isNotEmpty()) Attachments(files, item.attachments, onView)
        if (item.text.isBlank()) report?.let { ReportLink(it) }
        if (item.origin == "watch") {
            Row(Modifier.padding(end = 4.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Glyph.WATCH, Muted, 12.dp)
                Spacer(Modifier.width(4.dp))
                Text("From watch", color = Muted, fontSize = 12.sp)
            }
        }
    }
}

/** The error in the words of whoever sent it. Closed at first: it's for finding a cause, not for reading. */
@Composable
private fun Details(text: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    Text(
        if (open) "Hide details" else "Details", color = Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 6.dp).clip(CircleShape).clickable { open = !open }.padding(vertical = 8.dp),
    )
    if (open) SelectionContainer { Text(text, color = Muted, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 4.dp)) }
}

@Composable
private fun ReportLink(onClick: () -> Unit) {
    Text("Report", color = Muted, fontSize = 14.sp, modifier = Modifier.clip(CircleShape).clickable(onClickLabel = "Report this answer", onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp))
}

@Composable
internal fun TypingDots(accent: Color, name: String, doing: Hub.Doing? = null) {
    val words = doing?.let {
        val waited by produceState(System.currentTimeMillis() - it.asked, it) {
            while (true) {
                delay(1_000)
                value = System.currentTimeMillis() - it.asked
            }
        }
        withWait(it.what, waited)
    }
    val t = rememberInfiniteTransition(label = "dots")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "p")
    Row(
        Modifier.clip(RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp)).background(Card).padding(horizontal = 18.dp, vertical = 16.dp)
            .semantics { contentDescription = "$name: ${words ?: "Thinking"}" },
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0..2) {
            val d = ((p - i * 0.18f + 1f) % 1f)
            val a = if (d < 0.5f) 1f - kotlin.math.abs(d - 0.25f) * 2.8f else 0.3f
            Box(Modifier.size(8.dp).clip(CircleShape).background(accent.copy(alpha = a.coerceIn(0.3f, 1f))))
        }
        if (words != null) Text(words, color = Muted, fontSize = 14.sp, modifier = Modifier.padding(start = 4.dp).clearAndSetSemantics {})
    }
}

// ---------------------------------------------------------------- settings

@Composable
internal fun SettingsScreen(hub: Hub, onBack: () -> Unit, onSetup: (String) -> Unit, onAdd: () -> Unit, onDetails: () -> Unit, onWatch: () -> Unit, onVoice: () -> Unit, onUpdates: () -> Unit, onUrgent: () -> Unit, onPrivacy: () -> Unit, onRecorder: () -> Unit, onRestart: () -> Unit) {
    val conns by hub.connections.collectAsStateWithLifecycle()
    val relayState by hub.relay.state.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val watches by hub.watches.all.collectAsStateWithLifecycle()
    val reach by hub.computer.reach.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val trouble by hub.relay.trouble.collectAsStateWithLifecycle()
    val news by hub.agentNews.news.collectAsStateWithLifecycle()
    val (on, off) = remember(conns, relayState, agents, setup) { Vendors.all.partition { hub.isConnected(it.id) } }
    // They stay here until they are back or the person lets them go, so nothing just vanishes.
    val lost = off.filter { news[it.id] == AgentChange.LOST && relayState != RelayState.UNPAIRED }
    val (health, problem) = computerHealth(relayState, reach, trouble)
    KeepAsking(hub, relayState)
    val parts = rememberParts(hub)
    Page(onBack, title = "Settings") {
        Spacer(Modifier.height(12.dp))
        // First when there is something to do, otherwise out of the way at the end.
        if (parts.notable) {
            CardGroup { UpdatesRow(parts, onUpdates) }
            Spacer(Modifier.height(16.dp))
        }
        CardGroup {
            val all = watches.orEmpty()
            if (all.size < 2) {
                ListRow(watchName(all.firstOrNull()), watchLabel(watches), onWatch, leading = { Tile(Glyph.WATCH) }) { RowStatus(all.any { it.link.connected }) }
            } else all.forEachIndexed { i, w ->
                if (i > 0) RowDivider()
                ListRow(w.name, watchLabel(w.link), onWatch, leading = { Tile(Glyph.WATCH) }) { RowStatus(w.link.connected) }
            }
            RowDivider()
            val paired = relayState != RelayState.UNPAIRED
            ListRow(
                setup?.computer?.takeIf { paired } ?: Vendors.computer.name,
                if (!paired) "Not connected" else if (health == Health.GOOD) "Connected to this phone" else problem,
                { onSetup(Vendors.computer.id) }, leading = { Tile(Glyph.COMPUTER) },
            ) { RowStatus(paired && health == Health.GOOD) }
        }
        Spacer(Modifier.height(16.dp))
        CardGroup {
            ListRow("Voice", onClick = onVoice, leading = { Tile(Glyph.PLAY) }) { RowStatus(false) }
            RowDivider()
            ListRow("Recorder", "Experimental", onRecorder, leading = { Tile(Glyph.RECORD) }) { RowStatus(false) }
        }
        if (on.isNotEmpty() || lost.isNotEmpty()) {
            SectionLabel("Your agents")
            CardGroup {
                on.forEachIndexed { i, v ->
                    if (i > 0) RowDivider()
                    val trouble = problem.takeIf { health == Health.BAD && hub.runsOnComputer(v.id) }
                        ?: AgentNews.silent(setup?.vendors?.firstOrNull { it.id == v.id }, setup?.computer)?.let { AgentNews.lost(v, setup) }
                    ListRow(v.name, trouble, onClick = { onSetup(v.id) }, leading = { AiBadge(Brands.of(v.id), "idle", Modifier.size(52.dp)) }) { RowStatus(trouble == null) }
                }
                lost.forEachIndexed { i, v ->
                    if (i > 0 || on.isNotEmpty()) RowDivider()
                    ListRow(v.name, AgentNews.lost(v, setup), onClick = { onSetup(v.id) }, leading = { AiBadge(Brands.of(v.id), "idle", Modifier.size(52.dp)) }) { RowStatus(false) }
                }
                if (off.isNotEmpty()) {
                    RowDivider()
                    AddRow(onAdd)
                }
            }
            Spacer(Modifier.height(16.dp))
            CardGroup {
                ListRow("Urgent calls", "Who may ring you", onUrgent, leading = { Tile(Glyph.PHONE) }) { RowStatus(false) }
                RowDivider()
                ListRow("Connection details", "Where each agent runs, and usage", onDetails, leading = { Tile(Glyph.BARS) }) { RowStatus(false) }
                RowDivider()
                Last(parts, onPrivacy, onUpdates)
            }
        } else {
            Spacer(Modifier.height(12.dp))
            CardGroup { AddRow(onAdd) }
            Spacer(Modifier.height(16.dp))
            CardGroup { Last(parts, onPrivacy, onUpdates) }
        }
        Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            QuietButton("Run setup again", onClick = onRestart)
        }
    }
}

@Composable
private fun UpdatesRow(parts: Parts, onClick: () -> Unit) = ListRow("Updates", parts.summary, onClick, leading = { Tile(Glyph.AGAIN) }) {
    if (parts.notable) Box(Modifier.size(10.dp).clip(CircleShape).background(Brand)) else RowStatus(false)
}

/** What is seldom needed. Updates stand at the top instead while there is one. */
@Composable
private fun Last(parts: Parts, onPrivacy: () -> Unit, onUpdates: () -> Unit) {
    ListRow("Privacy", onClick = onPrivacy, leading = { Tile(Glyph.FILE) }) { RowStatus(false) }
    if (!parts.notable) {
        RowDivider()
        UpdatesRow(parts, onUpdates)
    }
}

@Composable
private fun AddRow(onClick: () -> Unit) = ListRow("Add an agent", onClick = onClick, leading = { Tile(Glyph.PLUS, Brand) }) { RowStatus(false) }

@Composable
internal fun SectionLabel(text: String) {
    Text(text, color = Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp))
}

@Composable
internal fun RowStatus(ok: Boolean) {
    if (ok) Icon(Glyph.CHECK, Good, 18.dp) else Icon(Glyph.NEXT, Muted, 18.dp)
}
