package dev.opencoms.phone

import androidx.compose.foundation.border
import androidx.compose.ui.platform.LocalUriHandler
import dev.opencoms.protocol.Fixes
import dev.opencoms.protocol.Markdown
import dev.opencoms.protocol.Progress
import dev.opencoms.protocol.stepsBeside
import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.AgentModes
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.FileShelf
import dev.opencoms.protocol.NewChat
import dev.opencoms.protocol.withWait
import kotlinx.coroutines.delay
import dev.opencoms.ui.AiBadge

@Composable
internal fun HomeScreen(hub: Hub, openChat: String?, onChatOpened: () -> Unit, onInbox: () -> Unit, onSettings: () -> Unit, onAdd: () -> Unit, onWatch: () -> Unit, onVoice: () -> Unit, onView: (Attachment) -> Unit, onAgent: (String) -> Unit = {}, onSignIn: (String) -> Unit = {}, openAsk: String? = null, onAskOpened: () -> Unit = {}, onRecorder: () -> Unit = {}, onCalls: () -> Unit = {}, replyTo: String? = null, onReplying: () -> Unit = {}, top: TopStyle = TopStyle.MENU, onUpdate: (Boolean) -> Unit = {}) {
    val items by hub.items.collectAsStateWithLifecycle()
    val messages by hub.inbox.items.collectAsStateWithLifecycle()
    val busy by hub.busy.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val relayState by hub.relay.state.collectAsStateWithLifecycle()
    val playing by hub.tts.playing.collectAsStateWithLifecycle()
    val recorderOn by hub.recorder.on.collectAsStateWithLifecycle()
    // Its name, and where each agent runs, can arrive after the agents.
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val writers = remember(messages) { messages.map { it.contactId }.toSet() }
    val order by hub.agentOrder.vendors.collectAsStateWithLifecycle()
    val contacts = remember(conns, agents, relayState, writers, setup, order) { hub.contacts() }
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
    /** the message the person tapped Reply on. Everything else goes to the agent on the computer. */
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(replyTo) {
        if (replyTo != null) {
            chosen = replyTo
            onReplying()
        }
    }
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
        var menu by remember { mutableStateOf(false) }
        val tune = chatModels(hub, contact, look = menu)
        val linked = contact.id != Hub.DEMO && !Hub.isConnector(contact.id.removePrefix(Hub.PC))
        HomeTop(top, messages.count { !it.read && it.contactId in unread }, rememberParts(hub), recorderOn, onInbox, onRecorder, onSettings, onUpdate) { room ->
            AgentPicker(contacts, contact.id, unread, tune?.info?.takeIf { linked }?.line(), ::mood, onSelect = { selected = it }, onMenu = { menu = true }.takeIf { linked }, onAdd = onAdd, modifier = room, onArrange = {
                // Without a choice the first one's chat is open. Moving them must not open another.
                selected = contact.id
                hub.arrange(it)
            })
        }
        RecordingPill(hub.recorder, onRecorder)
        LaunchedEffect(contact.id, relayState) { if (linked && tune == null && relayState == RelayState.ONLINE) hub.models.refresh() }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            // The menu hangs below the row, in the middle, wherever the agent is in the row.
            Box(Modifier.width(MENU_WIDTH)) {
                AgentMenu(
                    hub, pickerGroups(contacts).first { g -> g.any { it.id == contact.id } }, contact, tune, unread, menu, onClose = { menu = false },
                    onPick = {
                        menu = false
                        selected = it
                    },
                    onNewChat = { menu = false; hub.sendFromPhone(contact.id, NewChat.WORDS) },
                    onMore = { menu = false; onAgent(contact.kind) }.takeIf { Vendors.byId(contact.kind) != null },
                )
            }
        }

        ApprovalBanner(elsewhere.filter { it.isOpen }) { reading = it.id }
        AgentNewsBanner(hub, onAgent, onSignIn)
        WatchNotice(hub, onWatch)
        CallsQuestion(hub, onCalls)

        val thread = items.filter { it.agent == contact.id }
        // An AI that is only outside this chat gets everything anyway, so there is nothing to choose.
        val split = !Hub.isConnector(contact.id.removePrefix(Hub.PC))
        val to = thread.firstOrNull { it.id == chosen && it.via != null }?.takeIf { split }
        val said = {
            chosen = null
            if (Build.VERSION.SDK_INT >= 33 && !hub.notifier.allowed) askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val say = { text: String, files: List<Attachment> ->
            hub.sendFromPhone(contact.id, text, files, replyTo = to?.id)
            said()
        }
        // The last words can take a moment. They go where the person was when they tapped Send.
        val sayWhenWritten = { typed: String, files: List<Attachment> ->
            val id = contact.id
            val about = to?.id
            hub.dictation.send(
                nothing = {
                    if (typed.isNotBlank()) hub.dictation.write(typed)
                    hub.files.giveBack(id, files)
                    chosen = about
                },
            ) { words -> hub.sendFromPhone(id, Dictation.join(typed, words), files, replyTo = about) }
            said()
        }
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
                Text(if (contact.kind == "mock") contact.name else "Hi, I'm ${contact.name}", color = Ink, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                Spacer(Modifier.height(4.dp))
                Text(contact.detail.replaceFirstChar { it.uppercase() }, color = Muted, fontSize = 16.sp, textAlign = TextAlign.Center)
                if (contact.kind == "mock") {
                    Spacer(Modifier.height(20.dp))
                    QuietButton("Connect an agent", Brand, onSettings)
                } else {
                    Spacer(Modifier.height(16.dp))
                    for (idea in FIRST_WORDS) {
                        Spacer(Modifier.height(10.dp))
                        SoftButton(idea) { say(idea, emptyList()) }
                    }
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
                    CompositionLocalProvider(LocalReply provides { hub.sendFromPhone(contact.id, it, replyTo = item.id.takeIf { item.via != null }) }) {
                        if (item.problem != null && !item.fromUser) {
                            val again = remember(item.id) { hub.questionOf(item) }
                            ErrorCard(item, contact.name, onAgent = { onAgent(contact.kind) }.takeIf { Vendors.byId(contact.kind) != null }, onAgain = again?.let { q -> { hub.askAgain(q) } })
                        } else Bubble(item, contact.name, accent, hub.files, onView, onReply = { chosen = item.id }.takeIf { split && item.via != null }, onReport = { hub.dictation.stop(); reporting = item }.takeIf { contact.id != Hub.DEMO }) { item.reply?.let { hub.tts.speak(it, character, agent = item.agent) } }
                    }
                    if (item.ask != null) Choices(hub, item, Modifier.padding(top = 8.dp))
                    if (item.newChat != null) NewChatLine()
                }
                items(here, key = { "ask:" + it.id }) { a -> ApprovalCard(a, answering[a.id], onRead = { reading = a.id }, onLess = less(a)) { hub.approvals.answer(a, it) } }
                if (waiting) item(key = "typing") { TypingDots(accent, contact.name, if (here.any { it.isOpen }) "Waiting for you" else doingWords(doing[contact.id]), doing[contact.id]?.progress, doing[contact.id]?.stopId?.let { id -> { hub.stop(id) } }) }
            }
        }
        if (contact.id != Hub.DEMO) BuiltInVoiceNotice(contact.id, conns, onVoice)
        val context = LocalContext.current
        val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) hub.dictation.start(contact.id) else hub.dictation.noMicrophone() }
        val talk = {
            hub.tts.stop()
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) hub.dictation.start(contact.id)
            else askMic.launch(Manifest.permission.RECORD_AUDIO)
        }
        // Only words get there.
        Composer(
            if (to != null) contact.copy(takes = emptyList()) else contact, accent, hub.files, to = to,
            onNotTo = { chosen = null },
            dictation = hub.dictation, onTalk = talk.takeIf { contact.id != Hub.DEMO }, onVoice = onVoice, onSendSpoken = sayWhenWritten, onSend = say,
        )
    }
    reporting?.let {
        Box(Modifier.fillMaxSize()) {
            ReportPage(it, contact.kind, contact.name, onBack = { reporting = null })
            ApprovalBanner(asks.filter { a -> a.isOpen }) { a -> reading = a.id }
        }
    }
}

/** The agent knows nothing from above this line. */
@Composable
private fun NewChatLine() {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f).height(1.dp).background(Hairline))
        Text("New chat", color = Muted, fontSize = 14.sp)
        Box(Modifier.weight(1f).height(1.dp).background(Hairline))
    }
}

/** For a chat nobody has written in yet: something any agent can answer. */
private val FIRST_WORDS = listOf("What can you do?", "Give me an idea for dinner", "Explain black holes in one line")

/** Says so when a linked voice stopped working and another one took over. A tap opens the Voice screen. */
@Composable
private fun BuiltInVoiceNotice(contactId: String, conns: List<Connection>, onFix: () -> Unit) {
    val center = VoiceCenter.get(LocalContext.current)
    val settings by center.settings.collectAsStateWithLifecycle()
    val problem by center.problem.collectAsStateWithLifecycle()
    // conns: a key an AI is connected with also gives it a voice
    val linked = remember(contactId, settings, conns) { center.serviceFor(center.aiFor(contactId)) != null }
    // Never linked is fine. Turned on without a key is left over from a link that no longer works.
    if (if (linked) problem == null else !settings.elevenOn) return
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp)).background(Card)
            .clickable(onClickLabel = "Fix the voice", onClick = onFix).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(if (settings.kokoro) "Using Kokoro" else "Using the built-in voice", color = Warn, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(
                if (linked) problem.orEmpty() else "No voice is linked yet.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text("Fix", color = Brand, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Composer(contact: Hub.Contact, accent: Color, files: ChatFiles, to: ChatItem?, onNotTo: () -> Unit, dictation: Dictation, onTalk: (() -> Unit)?, onVoice: () -> Unit, onSendSpoken: (String, List<Attachment>) -> Unit, onSend: (String, List<Attachment>) -> Unit) {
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
            dictation.clearNote()
        }
    }
    val now by dictation.now.collectAsStateWithLifecycle()
    val note by dictation.note.collectAsStateWithLifecycle()
    val written by dictation.written.collectAsStateWithLifecycle()
    LaunchedEffect(written) {
        written?.let {
            draft = Dictation.join(draft, it)
            dictation.taken()
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp).clip(RoundedCornerShape(28.dp)).background(Card)) {
        if (to != null) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Reply to ${Hub.writer(name, to.via.orEmpty())}", color = accent, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(preview(to.text), color = Muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(
                    Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "Don't reply to it", onClick = onNotTo).semantics { contentDescription = "Don't reply to it" },
                    contentAlignment = Alignment.Center,
                ) { Icon(Glyph.CLOSE, Muted, 14.dp) }
            }
        }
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
        now?.let { n ->
            Talking(dictation, n, draft, accent, canSend = picked.all { it.files != null }) {
                onSendSpoken(draft.trim(), files.take(contact.id))
                draft = ""
                adding = false
            }
            return@Column
        }
        note?.let { DictationNote(it, onAgain = dictation::again, onVoice = onVoice, onRead = dictation::clearNote) }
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
                        if (draft.isEmpty()) Text(if (to != null) "Reply" else "Message $name", color = Muted, fontSize = 16.sp, lineHeight = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                },
            )
            Spacer(Modifier.width(8.dp))
            val empty = draft.isBlank() && picked.isEmpty()
            if (onTalk != null) RoundButton(Glyph.MIC, "Talk to $name", if (empty) Hairline else Color.Transparent, Ink, onClick = onTalk)
            if (onTalk == null || !empty) RoundButton(Glyph.SEND, "Send", if (ready) accent else Hairline, if (ready) Bg else Muted, enabled = ready, onClick = send)
        }
    }
}

/** Takes the place of the message field while the person talks: the words as they come, and below them the voice. */
@Composable
private fun Talking(dictation: Dictation, now: Dictation.Now, typed: String, accent: Color, canSend: Boolean, onSend: () -> Unit) {
    // Leaving in the middle of a message loses nothing: the words wait in the field.
    val screen = LocalContext.current
    val leave = { if (!screen.isTurning()) dictation.stop() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { leave() }
    DisposableEffect(Unit) { onDispose { leave() } }
    val words = Dictation.join(typed, now.words)
    val scroll = rememberScrollState()
    LaunchedEffect(words, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Text(
        words.ifEmpty { "Listening…" }, color = if (words.isEmpty()) Muted else Ink, fontSize = 16.sp, lineHeight = 22.sp,
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp).heightIn(max = 132.dp).verticalScroll(scroll),
    )
    Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (now.writing) {
            Text("Writing it down…", color = Muted, fontSize = 16.sp, modifier = Modifier.weight(1f).heightIn(min = 44.dp).padding(horizontal = 14.dp, vertical = 11.dp))
        } else {
            RoundButton(Glyph.STOP, "Stop", Hairline, Ink, onClick = dictation::stop)
            VoiceWave(dictation, accent, Modifier.weight(1f).height(36.dp).padding(horizontal = 12.dp))
        }
        RoundButton(Glyph.SEND, "Send", if (canSend) accent else Hairline, if (canSend) Bg else Muted, enabled = canSend, onClick = onSend)
    }
}

@Composable
private fun DictationNote(note: Dictation.Note, onAgain: () -> Unit, onVoice: () -> Unit, onRead: () -> Unit) {
    val waiting = note.fix == Dictation.Fix.WAIT
    Text(
        if (note.fix == Dictation.Fix.LINK) "${note.text} Tap to set it up." else note.text,
        color = if (waiting) Muted else Warn, fontSize = 14.sp, lineHeight = 20.sp,
        modifier = Modifier.fillMaxWidth().clickable(enabled = !waiting) {
            when (note.fix) {
                Dictation.Fix.SEND_AGAIN -> onAgain()
                Dictation.Fix.LINK -> { onRead(); onVoice() }
                else -> onRead()
            }
        }.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp),
    )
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
private fun Bubble(item: ChatItem, name: String, accent: Color, files: ChatFiles, onView: (Attachment) -> Unit, onReply: (() -> Unit)?, onReport: (() -> Unit)?, onPlay: () -> Unit) {
    val mine = item.fromUser
    val speaks = item.reply != null && item.reply.spoken.isNotBlank()
    val report = onReport.takeIf { !mine && !item.isPart }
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
                if (mine || item.isPart) Text(item.text, color = Ink, fontSize = 16.sp, lineHeight = 22.sp) else AnswerText(item, accent, files)
                if (speaks || report != null || onReply != null) {
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (speaks) {
                            Icon(Glyph.PLAY, accent, 12.dp)
                            Spacer(Modifier.width(6.dp))
                            Text("Play", color = accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.width(12.dp))
                        }
                        if (!mine && onReply != null) {
                            Text("Reply", color = accent, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clip(CircleShape).clickable(onClickLabel = "Reply to this message", onClick = onReply).padding(horizontal = 10.dp, vertical = 8.dp))
                        }
                        report?.let { ReportLink(it) }
                    }
                }
            }
        }
        if (!mine && item.beside.isNotEmpty()) Attachments(files, item.beside, onView)
        if (item.text.isBlank()) report?.let { ReportLink(it) }
        if (item.origin == "watch") {
            Row(Modifier.padding(end = 4.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Glyph.WATCH, Muted, 12.dp)
                Spacer(Modifier.width(4.dp))
                Text("From watch", color = Muted, fontSize = 12.sp)
            }
        }
        // Nobody is told when it's read there, and that can take hours.
        item.via?.let { Text(if (mine) "Reply to ${Hub.writer(name, it)}. An answer can take a while." else "From ${Hub.writer(name, it)}", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp)) }
    }
}

/**
 * Something went wrong, so there is no answer. It never looks or sounds like one: a frame across the chat,
 * what happened, and one button for what helps.
 */
@Composable
internal fun ErrorCard(item: ChatItem, name: String, onAgent: (() -> Unit)?, onAgain: (() -> Unit)?) {
    val p = item.reply?.problem
    val web = LocalUriHandler.current
    val url = p?.url?.takeIf(Markdown::safe)
    val fix: Pair<String, () -> Unit>? = when {
        url != null -> (p?.label ?: "Open") to { runCatching { web.openUri(url) } }
        p?.fix == Fixes.AGENT && onAgent != null -> "$name settings" to onAgent
        p?.fix == Fixes.RETRY && onAgain != null -> "Try again" to onAgain
        else -> null
    }
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().clip(shape).border(1.dp, Warn.copy(alpha = 0.45f), shape).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(24.dp).clip(CircleShape).background(Warn), contentAlignment = Alignment.Center) { Text("!", color = Bg, fontSize = 16.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clearAndSetSemantics {}) }
            Spacer(Modifier.width(10.dp))
            Text(item.reply?.summary?.ifBlank { null } ?: "Something went wrong.", color = Ink, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold)
        }
        p?.stepsBeside(fix != null)?.forEach { Text(it, color = Muted, fontSize = 15.sp, lineHeight = 21.sp) }
        if (fix != null) SoftButton(fix.first, Modifier.fillMaxWidth().padding(top = 6.dp), color = Bg, fill = Warn, onClick = fix.second)
        item.problem?.takeIf { it.isNotBlank() }?.let { Details(it) }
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
internal fun doingWords(doing: Hub.Doing?): String? {
    if (doing == null) return null
    val waited by produceState(System.currentTimeMillis() - doing.asked, doing) {
        while (true) {
            delay(1_000)
            value = System.currentTimeMillis() - doing.asked
        }
    }
    val step = doing.progress?.let { "Step ${(it.done + 1).coerceAtMost(it.total)} of ${it.total}" }
    return withWait(step ?: doing.what, waited)
}

@Composable
internal fun TypingDots(accent: Color, name: String, words: String? = null, progress: Progress? = null, onStop: (() -> Unit)? = null) {
    val t = rememberInfiniteTransition(label = "dots")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "p")
    Row(Modifier.clip(RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp)).background(Card).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.padding(start = 18.dp, end = if (onStop == null) 18.dp else 8.dp).semantics { contentDescription = "$name: ${words ?: "Thinking"}" },
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (progress != null && progress.total > 0) Ring(progress.done.toFloat() / progress.total, accent)
            else for (i in 0..2) {
                val d = ((p - i * 0.18f + 1f) % 1f)
                val a = if (d < 0.5f) 1f - kotlin.math.abs(d - 0.25f) * 2.8f else 0.3f
                Box(Modifier.size(8.dp).clip(CircleShape).background(accent.copy(alpha = a.coerceIn(0.3f, 1f))))
            }
            if (words != null) Text(words, color = Muted, fontSize = 14.sp, modifier = Modifier.padding(start = 4.dp).clearAndSetSemantics {})
        }
        if (onStop != null) {
            Row(
                Modifier.heightIn(min = 48.dp).clickable(onClickLabel = "Stop $name", onClick = onStop).padding(start = 10.dp, end = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Glyph.STOP, Ink, 16.dp)
                Text("Stop", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}
