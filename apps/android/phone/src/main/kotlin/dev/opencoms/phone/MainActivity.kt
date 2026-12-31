package dev.opencoms.phone

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.OpenRequest

class MainActivity : ComponentActivity() {
    private val pairLink = mutableStateOf<String?>(null)
    /** the AI a tapped notification is about */
    private val openChat = mutableStateOf<String?>(null)
    /** the request for an OK a tapped notification is about */
    private val openAsk = mutableStateOf<String?>(null)
    /** the agent to add a connection for */
    private val openConnect = mutableStateOf<ConnectPage?>(null)
    /** what another app shared */
    private val shared = mutableStateOf<List<Uri>>(emptyList())
    /** the agent whose own app comes next, once this screen is really showing: a locked phone waits */
    private var openApp: String? = null
    /** the notification of a running recording was tapped */
    private val openRecorder = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val hub = (application as OpenComsApp).hub
        pairLink.value = intent?.dataString?.takeIf { it.startsWith("opencoms://pair") }
        // Only when freshly opened: turning the phone must not jump back to it.
        if (savedInstanceState == null) {
            openChat.value = intent?.getStringExtra(Notifier.EXTRA_CONTACT)
            openAsk.value = intent?.getStringExtra(Notifier.EXTRA_ASK)
            openConnect.value = intent?.let(::connectOf)
            shared.value = intent?.let { sharedWithUs(it, packageName) }.orEmpty()
            openRecorder.value = intent?.getBooleanExtra(PhoneRecorderService.EXTRA_OPEN, false) == true
            intent?.let(::openLink)
        }
        setContent { OpenComsTheme { PhoneRoot(hub, pairLink.value, openChat.value, { openChat.value = null }, openAsk.value, { openAsk.value = null }, openRecorder.value, { openRecorder.value = false }, openConnect = openConnect.value, onConnectOpened = { openConnect.value = null }, shared = shared.value, onShared = { shared.value = emptyList() }) { pairLink.value = null } } }
    }

    private fun connectOf(i: Intent) = i.getStringExtra(Notifier.EXTRA_CONNECT)?.let { ConnectPage(it, i.getStringExtra(Notifier.EXTRA_FILLED)) }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.takeIf { it.startsWith("opencoms://pair") }?.let { pairLink.value = it }
        intent.getStringExtra(Notifier.EXTRA_CONTACT)?.let { openChat.value = it }
        intent.getStringExtra(Notifier.EXTRA_ASK)?.let { openAsk.value = it }
        connectOf(intent)?.let { openConnect.value = it }
        sharedWithUs(intent, packageName).takeIf { it.isNotEmpty() }?.let { shared.value = it }
        if (intent.getBooleanExtra(PhoneRecorderService.EXTRA_OPEN, false)) openRecorder.value = true
        openLink(intent)
    }

    /** From the watch. Coming back through the recent apps brings the old link again: that isn't a new wish. */
    private fun openLink(intent: Intent) {
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val r = OpenRequest.fromLink(intent.dataString) ?: return
        r.chat?.let { openChat.value = it }
        r.ask?.let { openAsk.value = it }
        openApp = r.chat.takeIf { r.app }
    }

    override fun onStart() {
        super.onStart()
        (application as OpenComsApp).hub.watches.open()
        (application as OpenComsApp).hub.watchButtons.open()
    }

    override fun onStop() {
        super.onStop()
        (application as OpenComsApp).hub.watches.close()
        (application as OpenComsApp).hub.watchButtons.close()
    }

    override fun onResume() {
        super.onResume()
        (application as OpenComsApp).hub.updates.check()
        (application as OpenComsApp).hub.relay.nudge()
        (application as OpenComsApp).hub.notifier.cancel(OpenFromWatch.NOTIFICATION)
        openApp?.let { id ->
            openApp = null
            val kind = (application as OpenComsApp).hub.contacts().firstOrNull { it.id == id }?.kind
            AgentApps.open(this, kind)?.let(::startActivity)
        }
    }
}

@Composable
fun OpenComsTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(background = Bg, surface = Bg, onSurface = Ink, primary = Brand, onPrimary = Bg, outline = Hairline)) {
        Surface(Modifier.fillMaxSize(), color = Bg, content = content)
    }
}

/** The page to add a connection for this agent. [filled]: where the hub finds what the agent filled in. */
internal data class ConnectPage(val agent: String, val filled: String?)

/** Onboarding: Welcome → Pick → Link (all of them, each with a Setup page of its own if needed) → Watch → Home. */
private sealed interface Screen {
    data object Welcome : Screen
    data object Pick : Screen
    data object Link : Screen
    /** [now]: with the plan, without asking how first. [again]: only sign in again */
    data class Setup(val vendor: String, val from: Screen = Settings, val now: Boolean = false, val again: Boolean = false) : Screen
    data class Add(val from: Screen) : Screen
    data class Reach(val agent: String, val from: Screen) : Screen
    data class Watch(val from: Screen) : Screen
    data class Connect(val page: ConnectPage) : Screen
    data class Share(val uris: List<Uri>) : Screen
    data object Home : Screen
    data object Inbox : Screen
    data object Settings : Screen
    data object Agents : Screen
    data object Answers : Screen
    data class AgentAnswers(val contact: String) : Screen
    data object Devices : Screen
    data object Developer : Screen
    data object Chats : Screen
    data object Unlock : Screen
    data object Details : Screen
    data class Voice(val from: Screen) : Screen
    /** [now]: the update starts by itself */
    data class Updates(val from: Screen, val now: Boolean = false) : Screen
    data class Calls(val from: Screen) : Screen
    data object Privacy : Screen
    data object Debug : Screen
    data class Recorder(val from: Screen, val options: Boolean = false) : Screen
}

private fun settings(p: SettingsPage, from: Screen): Screen = when (p) {
    SettingsPage.AGENTS -> Screen.Agents
    SettingsPage.VOICE -> Screen.Voice(from)
    SettingsPage.CALLS -> Screen.Calls(from)
    SettingsPage.DEVICES -> Screen.Devices
    SettingsPage.RECORDER -> Screen.Recorder(from, options = true)
    SettingsPage.PRIVACY -> Screen.Privacy
    SettingsPage.DEVELOPER -> Screen.Developer
    SettingsPage.UPDATES -> Screen.Updates(from)
    SettingsPage.DETAILS -> Screen.Details
    SettingsPage.DEBUG -> Screen.Debug
    SettingsPage.CHATS -> Screen.Chats
    SettingsPage.UNLOCK -> Screen.Unlock
    SettingsPage.ANSWERS -> Screen.Answers
}

@Composable
internal fun PhoneRoot(
    hub: Hub, pairLink: String?, openChat: String? = null, onChatOpened: () -> Unit = {},
    openAsk: String? = null, onAskOpened: () -> Unit = {}, openRecorder: Boolean = false, onRecorderOpened: () -> Unit = {}, top: TopStyle = TopStyle.MENU,
    openConnect: ConnectPage? = null, onConnectOpened: () -> Unit = {}, shared: List<Uri> = emptyList(), onShared: () -> Unit = {}, onPairLinkUsed: () -> Unit,
) {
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

    /** the AI tapped in the inbox */
    var picked by remember { mutableStateOf<String?>(null) }
    /** and the message to answer */
    var replyTo by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(openChat, openAsk) { if ((openChat != null || openAsk != null) && onboarded) screen = Screen.Home }

    LaunchedEffect(openRecorder) {
        if (openRecorder) {
            if (onboarded) screen = Screen.Recorder(Screen.Home)
            onRecorderOpened()
        }
    }

    LaunchedEffect(openConnect) {
        if (openConnect != null) {
            if (onboarded) screen = Screen.Connect(openConnect)
            onConnectOpened()
        }
    }

    fun backFrom(s: Screen): Screen? = when (s) {
        Screen.Welcome, Screen.Home -> null
        Screen.Pick -> Screen.Welcome
        Screen.Link -> Screen.Pick
        is Screen.Setup -> if (onboarded || s.from is Screen.Setup) s.from else Screen.Link
        is Screen.Add -> s.from
        is Screen.Reach -> s.from
        is Screen.Watch -> s.from
        Screen.Settings, Screen.Inbox, is Screen.Connect, is Screen.Share -> Screen.Home
        Screen.Agents, Screen.Devices, Screen.Developer, Screen.Privacy -> Screen.Settings
        Screen.Details, Screen.Debug, Screen.Chats, Screen.Unlock -> Screen.Developer
        Screen.Answers -> Screen.Agents
        is Screen.AgentAnswers -> Screen.Answers
        is Screen.Voice -> s.from
        is Screen.Calls -> s.from
        is Screen.Updates -> s.from
        is Screen.Recorder -> s.from
    }
    BackHandler(enabled = backFrom(screen) != null) { backFrom(screen)?.let { screen = it } }

    val linking = remember { LinkRun() }
    val nextAfterSetup: (Screen.Setup) -> Screen = { s ->
        if (onboarded) {
            // Past the page where one of a family was chosen.
            val from = (s.from as? Screen.Setup)?.from ?: s.from
            (from as? Screen.Add)?.from ?: from
        } else {
            // Back to the list, which goes on with the others.
            if (hub.picked.value.isEmpty()) Screen.Pick else Screen.Link
        }
    }

    /** a picture, video or text opened from a chat */
    var viewing by remember { mutableStateOf<Attachment?>(null) }

    LaunchedEffect(shared) {
        if (shared.isNotEmpty()) {
            viewing = null
            if (onboarded) screen = Screen.Share(shared)
            onShared()
        }
    }

    /** the request tapped above another screen */
    var asked by remember { mutableStateOf<String?>(null) }
    val approvals by hub.approvals.state.collectAsStateWithLifecycle()
    val waiting = approvals?.open.orEmpty().takeIf { onboarded }.orEmpty()
    val onAsk = { a: Approval ->
        asked = a.id
        viewing = null
        screen = Screen.Home
    }

    AnimatedContent(
        screen, label = "screen",
        transitionSpec = {
            (fadeIn(tween(220)) + slideInHorizontally(tween(220)) { it / 12 }) togetherWith fadeOut(tween(120))
        },
        modifier = Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
    ) { s ->
        val back: () -> Unit = { backFrom(s)?.let { screen = it } }
        // The edge is in here and not on the AnimatedContent, which would cut off the back button that reaches into it.
        // The chat shows requests itself.
        BelowRequests(if (s == Screen.Home) emptyList() else waiting, onAsk) {
            when (s) {
                Screen.Welcome -> WelcomeScreen { screen = Screen.Pick }
                Screen.Pick -> PickScreen(hub, back) { screen = Screen.Link }
                Screen.Link -> LinkAllScreen(hub, linking, back, onAgent = { id, now -> screen = Screen.Setup(id, Screen.Link, now) }) { screen = Screen.Watch(Screen.Link) }
                is Screen.Setup -> {
                    val v = Vendors.byId(s.vendor) ?: Vendors.claude
                    if (v.style == ApiStyle.FAMILY) FamilyScreen(hub, v, back) { screen = Screen.Setup(it, s) }
                    else {
                        if (!onboarded) BackWhenLinked(hub, v) { screen = Screen.Link }
                        SetupScreen(hub, v, onBack = back, withPlan = s.now, again = s.again, onSkip = if (onboarded) null else ({
                            // Not this one after all, so the others needn't wait for it.
                            if (hub.computer.state.value?.jobOf(v.id)?.step in RUNNING) hub.computer.cancel(v.id)
                            hub.setPicked(hub.picked.value - v.id - Vendors.familyOf(v.id)?.id.orEmpty())
                            screen = if (hub.picked.value.isEmpty()) Screen.Pick else Screen.Link
                        }), onReach = { id: String -> screen = Screen.Reach(id, s) }.takeIf { onboarded }, onDone = { screen = nextAfterSetup(s) })
                    }
                }
                is Screen.Add -> AddAgentScreen(hub, back) { screen = Screen.Setup(it, s) }
                is Screen.Reach -> {
                    val setup by hub.computer.state.collectAsStateWithLifecycle()
                    val health by hub.computer.reach.collectAsStateWithLifecycle()
                    // One that isn't answering, or is too old for this, isn't offered.
                    val there = setup?.takeIf { it.control == "ok" && health == ComputerReach.READY }
                    val r = Reach.byId(s.agent)
                    val signIns by hub.signIns.list.collectAsStateWithLifecycle()
                    val plain = signIns?.url?.takeIf { r.hosts.isNotEmpty() }
                    val mine = signIns?.connections.orEmpty().filter { it.host in r.hosts }
                    val heard by hub.connectors.heard.collectAsStateWithLifecycle()
                    val tried by hub.connectors.tried.collectAsStateWithLifecycle()
                    ReachScreen(
                        r,
                        { renew ->
                            if (plain != null) Result.success(plain)
                            else hub.relay.agentAddress(renew).onSuccess {
                                if (renew) {
                                    hub.connectors.clear()
                                    hub.computer.addressReplaced()
                                }
                            }
                        },
                        back,
                        onComputer = there?.reach?.let { OnComputer(there.computer ?: "your computer", it.note, screenUrl(there), hub.computer::openPage) },
                        heard = heard[r.brand], tried = r.id in tried, onTried = { hub.connectors.tried(r.id) },
                        plan = there?.vendors?.firstOrNull { it.id == r.brand }?.plan,
                        signsIn = plain != null, signedIn = mine.isNotEmpty(), onRemove = { mine.forEach { hub.signIns.remove(it.id) } },
                    )
                }
                is Screen.Watch -> WatchScreen(hub, back, onboarding = !onboarded) {
                    hub.setOnboarded(true)
                    screen = if (s.from == Screen.Link) Screen.Home else s.from
                }
                Screen.Home -> HomeScreen(hub, top = top, onUpdate = { screen = Screen.Updates(Screen.Home, it) }, openChat = openChat ?: picked, onChatOpened = { viewing = null; onChatOpened(); picked = null }, onInbox = { screen = Screen.Inbox }, onSettings = { screen = Screen.Settings }, onAdd = { screen = Screen.Add(Screen.Home) }, onWatch = { screen = Screen.Watch(Screen.Home) }, onVoice = { screen = Screen.Voice(Screen.Home) }, onCalls = { screen = Screen.Calls(Screen.Home) }, replyTo = replyTo, onReplying = { replyTo = null }, onView = { viewing = it }, onAgent = { screen = Screen.Setup(it, Screen.Home) }, onSignIn = { screen = Screen.Setup(it, Screen.Home, again = true) }, openAsk = openAsk ?: asked, onAskOpened = { viewing = null; asked = null; onAskOpened() }, onRecorder = { screen = Screen.Recorder(Screen.Home) })
                Screen.Inbox -> InboxScreen(hub, back, onView = { viewing = it }) { id, message ->
                    picked = id
                    replyTo = message
                    screen = Screen.Home
                }
                is Screen.Connect -> key(s) { AddConnection(hub, s.page.agent, hub.filledIn(s.page.filled), back) }
                is Screen.Share -> SharePage(hub, back) { to ->
                    hub.files.add(to.id, s.uris, to.takes)
                    picked = to.id
                    screen = Screen.Home
                }
                Screen.Details -> ConnectionDetailsScreen(hub, back)
                is Screen.Voice -> VoiceSettingsScreen(hub, back)
                is Screen.Updates -> UpdateScreen(hub, back, s.now)
                is Screen.Calls -> CallsScreen(hub, back)
                Screen.Privacy -> PrivacyScreen(hub, back)
                Screen.Debug -> DebugScreen(hub.debug, back)
                is Screen.Recorder -> RecorderScreen(hub.recorder, onlyOptions = s.options, linked = hub.recorder.canTranscribe(), agents = hub.askable(), onAsk = { who, question, files ->
                    hub.sendFromPhone(who.id, if (files.isEmpty() || "file" in who.takes) question else question + files.joinToString("") { "\n\n${it.second}" }, if ("file" in who.takes) files.map { (name, text) -> hub.files.offer(name, text) } else emptyList())
                    picked = who.id
                    screen = Screen.Home
                }, onVoice = { screen = Screen.Voice(s) }, onBack = back)
                Screen.Settings -> SettingsScreen(hub, back, onInbox = { screen = Screen.Inbox }.takeIf { top == TopStyle.BUTTONS }) { screen = settings(it, s) }
                Screen.Agents -> AgentsScreen(hub, back, onAgent = { screen = Screen.Setup(it, s) }, onOpen = { screen = settings(it, s) }) { screen = Screen.Add(s) }
                Screen.Devices -> DevicesScreen(hub, back, onWatch = { screen = Screen.Watch(s) }, onComputer = { screen = Screen.Setup(Vendors.computer.id, s) }) { screen = Screen.Updates(s) }
                Screen.Answers -> WishesScreen(hub, back) { screen = Screen.AgentAnswers(it) }
                is Screen.AgentAnswers -> AgentWishesScreen(hub, s.contact, back)
                Screen.Chats -> OtherChatsScreen(hub, back) { screen = Screen.Reach(it, s) }
                Screen.Unlock -> MiddleButtonScreen(hub.watchButtons, hub.watches.all.collectAsStateWithLifecycle().value.orEmpty(), back)
                Screen.Developer -> DeveloperScreen(hub, back, { screen = settings(it, s) }) {
                    hub.setOnboarded(false)
                    screen = Screen.Welcome
                }
            }
        }
    }
    viewing?.let { a ->
        Viewer(hub.files, a) { viewing = null }
        Box(Modifier.safeDrawingPadding().padding(horizontal = PageEdge)) { ApprovalBanner(waiting, onAsk) }
    }

    LifecycleResumeEffect(Unit) {
        hub.signIns.onScreen(true)
        onPauseOrDispose { hub.signIns.onScreen(false) }
    }
    val signIns by hub.signIns.list.collectAsStateWithLifecycle()
    /** the request that is being read; the sign-in waits until it's answered */
    var first by remember { mutableStateOf<String?>(null) }
    if (waiting.none { it.id == first }) {
        signIns?.requests?.firstOrNull()?.let { r ->
            SignInAsk(r, above = { ApprovalBanner(waiting) { first = it.id; onAsk(it) } }) { hub.signIns.answer(r.id, it) }
        }
    }
}

/** An agent stands still until its request is answered, so requests come on top of whatever is open. */
@Composable
private fun BelowRequests(open: List<Approval>, onAsk: (Approval) -> Unit, content: @Composable BoxScope.() -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = PageEdge)) {
        ApprovalBanner(open, onAsk)
        Box(Modifier.weight(1f).fillMaxWidth(), content = content)
    }
}

/** In the first run, an agent's own page closes once it's linked: the list goes on from there. */
@Composable
private fun BackWhenLinked(hub: Hub, v: Vendor, onLinked: () -> Unit) {
    if (v.id == Vendors.computer.id) return
    val conns by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    // Opened to look at one that is linked already: stay.
    val before = remember(v.id) { hub.isConnected(v.id) }
    LaunchedEffect(conns, agents, setup) { if (!before && hub.isConnected(v.id)) onLinked() }
}
