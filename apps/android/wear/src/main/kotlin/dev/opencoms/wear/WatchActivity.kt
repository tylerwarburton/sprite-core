package dev.opencoms.wear

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognizerIntent
import dev.opencoms.ui.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import dev.opencoms.ui.PlaceLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.wear.compose.material.MaterialTheme
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.ButtonActions
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.later
import dev.opencoms.protocol.screen

class WatchActivity : ComponentActivity() {
    private val hub get() = (application as WatchApp).hub

    /** Which agent the UI should jump to (from a notification tap). */
    private val requested = mutableStateOf<Pair<String, Long>?>(null)
    private val wanted = mutableStateOf<Pair<String, Long>?>(null)
    private val listening = mutableStateOf(false)
    private val heard = mutableStateOf<String?>(null)
    private val level = mutableStateOf(0f)
    private var currentAgent: String = Contact.NOBODY.id
    /** Whom the words are for, also when another page is on screen by the time they're in. */
    private var talkingTo: String = Contact.NOBODY.id
    /** Words come back while you talk. Without a good connection they come later. */
    private val live = mutableStateOf(true)

    private val buttons get() = (application as WatchApp).buttons
    /** Pages to go forward (or back) because a side button was pressed. */
    private val turns = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    private val byButton = mutableStateOf(false)
    /** The button is up, and the phone is still working out the last words. */
    private val released = mutableStateOf(false)
    /** A request for an OK covers the screen, so the side buttons do what they always do. */
    private var asking = false
    private var tooLong: Job? = null
    private val talkPress = TalkPress(
        // A message on its way out doesn't stand in the way of the next one.
        SystemClock::elapsedRealtime, { listening.value && !released.value },
        start = {
            byButton.value = true
            // From the settings page, back to the agent that's going to hear it.
            requested.value = currentAgent to System.currentTimeMillis()
            startTalking(currentAgent)
            if (!voice.available) stopTalking(currentAgent)
            // A button pressed by accident must not keep the microphone open.
            tooLong?.cancel()
            tooLong = lifecycleScope.launch {
                delay(MAX_TALK_MS)
                if (listening.value) finishTalking()
            }
        },
        send = { stopTalking(currentAgent) },
    )

    private lateinit var voice: VoiceInput
    /** Why the last press gave no words, until it has been shown. */
    private var notHeard: String? = null

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val recordPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        when {
            got[Manifest.permission.RECORD_AUDIO] != false -> startRecording()
            // Refused for good: Android doesn't ask again, so go to where it can be allowed.
            !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) ->
                runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))) }
        }
    }
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok && hub.open) StayOpen.start(this) }

    /** The wrist is turned away: the app stays, on a dark screen that changes once a minute. */
    private val resting = mutableStateOf(false)
    private val front = mutableStateOf(true)
    private val minute = mutableIntStateOf(0)

    /** Goes up when the person opens the app without saying where to: then what waits for them comes first. */
    private val entered = mutableIntStateOf(0)
    private var entering = false
    private var opened = false
    /** Another screen of our own is on top, so coming back isn't opening the app. */
    private var backSoon = false

    private val systemVoice = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val text = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (text != null) hub.sendText(currentAgent, text)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        voice = VoiceInput(
            this,
            onPartial = { heard.value = it },
            onFinal = { text ->
                listening.value = false
                hub.micOpen = false
                tooLong?.cancel()
                level.value = 0f
                heard.value = null
                val why = notHeard
                notHeard = null
                if (text.isNullOrBlank() && why != null) hub.hint(talkingTo, why) else hub.sendText(talkingTo, text.orEmpty())
            },
            onLevel = { level.value = it },
            agent = { talkingTo },
            onProblem = { notHeard = it },
            onLive = { live.value = it },
            onKept = hub::keep,
        )
        try {
            lifecycle.addObserver(AmbientLifecycleObserver(this, object : AmbientLifecycleObserver.AmbientLifecycleCallback {
                override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
                    resting.value = true
                    rest()
                }
                override fun onUpdateAmbient() { minute.intValue++ }
                override fun onExitAmbient() {
                    resting.value = false
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) wake()
                }
            }))
        } catch (e: NoClassDefFoundError) {
            // The manifest doesn't insist on the watch's own library. Without it the screen just goes dark.
            Log.w(WatchHub.TAG, "no always-on screen here", e)
        }
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            MaterialTheme {
                Upright {
                    WatchScreen(
                        hub = hub,
                        requested = requested.value,
                        wanted = wanted.value,
                        listening = listening.value,
                        heard = heard.value,
                        level = level.value,
                        onPageAgent = { currentAgent = it },
                        onPressStart = ::touchTalking,
                        onPressEnd = ::stopTalking,
                        byButton = byButton.value,
                        released = released.value,
                        live = live.value,
                        turns = turns,
                        onAsking = { asking = it },
                        onSettings = {
                            hub.updates.check(now = true)
                            hub.finder.refresh()
                        },
                        onRecord = ::record,
                        onRecording = ::showRecording,
                        resting = resting.value,
                        front = front.value,
                        minute = minute.intValue,
                        entered = entered.intValue,
                    )
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The icon on the watch face or in the list of apps. The app may still count as open since the wrist turned away.
        if (TARGETS.none(intent::hasExtra)) entering = true
        handleIntent(intent)
    }

    /** A notification said which page to open. */
    private var sentTo = false

    private fun handleIntent(intent: Intent?) {
        if (intent != null && TARGETS.any(intent::hasExtra)) sentTo = true
        intent?.getStringExtra(EXTRA_ASK)?.let { wanted.value = it to System.currentTimeMillis() }
        intent?.getStringExtra(EXTRA_ASK_ON_PHONE)?.let { hub.opener.ask(it) }
        intent?.getStringExtra(EXTRA_CHAT_ON_PHONE)?.let { hub.opener.chat(it) }
        val agent = intent?.getStringExtra(EXTRA_AGENT) ?: return
        if (intent.action == WatchHub.ACTION_ANSWER) hub.stopRinging()
        requested.value = agent to System.currentTimeMillis()
        if (intent.getBooleanExtra(EXTRA_PLAY, false)) hub.openMessage(agent, intent.getStringExtra(EXTRA_MESSAGE))
    }

    /** Samsung's touch bezel: whether touches come along with its dial events differs by watch, so leave a trace. */
    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            Log.d("OpenComsBezel", "dial ${ev.getAxisValue(MotionEvent.AXIS_SCROLL)} orientation ${ev.orientation}")
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked != MotionEvent.ACTION_MOVE) Log.d("OpenComsBezel", "${MotionEvent.actionToString(ev.actionMasked)} ${ev.x.toInt()},${ev.y.toInt()}")
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = sideButton(event) || super.dispatchKeyEvent(event)

    /** True if OpenComs used the press. Swiping back sends the same key as a button, but marked as not coming from one. */
    internal fun sideButton(event: KeyEvent): Boolean {
        val id = KnownWatches.idOf(event.keyCode, buttons.all)
        Log.i(SideButtons.TAG, "key ${event.keyCode} action ${event.action} flags ${event.flags} device ${event.deviceId} scan ${event.scanCode} -> $id")
        if (id == null || event.flags and KeyEvent.FLAG_VIRTUAL_HARD_KEY != 0) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        if (id == KnownWatches.QUICK) buttons.quickIsKey = true
        // A press belongs to whoever got its start.
        if (down && event.repeatCount == 0) taken = if (asking || buttons.action(id) == ButtonActions.NORMAL) null else id
        if (taken != id) return false
        if (event.repeatCount == 0) press(id, down)
        return true
    }

    private var taken: String? = null

    private fun press(id: String, down: Boolean) {
        val action = buttons.action(id)
        if (action == ButtonActions.TALK) {
            if (down) talkPress.down() else talkPress.up()
            return
        }
        if (!down) return
        when (action) {
            ButtonActions.REPLAY -> if (hub.speaker.playing.value != null) hub.speaker.stop() else hub.play(currentAgent)
            ButtonActions.NEXT -> turns.tryEmit(1)
            ButtonActions.PREVIOUS -> turns.tryEmit(-1)
            ButtonActions.PHONE -> hub.opener.chat(currentAgent)
        }
    }

    override fun onStart() {
        super.onStart()
        stopWatchingScreen()
        if (!hub.open && !backSoon) entering = true
        backSoon = false
        hub.open = true
        StayOpen.start(this)
    }

    override fun onStop() {
        // With the screen off the person hasn't left. Going home, swiping it away or opening another app is leaving.
        if (!isChangingConfigurations && (isFinishing || getSystemService(PowerManager::class.java).isInteractive)) {
            leave()
        } else if (!isChangingConfigurations) {
            StayOpen.start(this, away = true)
            watchScreen()
        }
        super.onStop()
    }

    private fun leave() {
        hub.open = false
        StayOpen.stop(this)
    }

    private var screenOn: BroadcastReceiver? = null
    private var leaving: Job? = null

    /**
     * Some watches go back to the watch face while the wrist is turned away. Once the screen is on and the app
     * doesn't come back with it, the person has left, and an icon on the watch face would look like news.
     */
    private fun watchScreen() {
        if (screenOn != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // It was already on its way when the app came back.
                if (screenOn !== this) return
                leaving?.cancel()
                leaving = lifecycleScope.launch {
                    delay(BACK_MS)
                    if (getSystemService(PowerManager::class.java).isInteractive) {
                        stopWatchingScreen()
                        leave()
                    }
                }
            }
        }
        screenOn = receiver
        ContextCompat.registerReceiver(this, receiver, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun stopWatchingScreen() {
        leaving?.cancel()
        screenOn?.let(::unregisterReceiver)
        screenOn = null
    }

    override fun onResume() {
        super.onResume()
        front.value = true
        opened = entering && !sentTo
        if (opened) entered.intValue++
        entering = false
        sentTo = false
        if (!resting.value) wake()
    }

    override fun onPause() {
        front.value = false
        rest()
        super.onPause()
    }

    /** In front with the screen on. */
    private fun wake() {
        if (hub.foreground) return
        buttons.onQuick = { down -> if (!asking) press(KnownWatches.QUICK, down) }
        buttons.open(this)
        if (buttons.talkNow()) window.decorView.post { if (!asking) talkPress.down() }
        hub.foreground = true
        // Someone who opens the app gets it on the first page instead.
        if (!opened) {
            hub.seeShown()
            hub.looked()
        }
        opened = false
        hub.lookForPhone()
        hub.unsent.kick(here = true)
        hub.updates.check()
    }

    private fun rest() {
        if (!hub.foreground) return
        hub.foreground = false
        hub.stopLooking()
        buttons.onQuick = null
        buttons.route()
        tooLong?.cancel()
        // The screen went off, or another app came up: what was said until now still counts.
        if (listening.value) finishTalking()
    }

    override fun onDestroy() {
        stopWatchingScreen()
        // Swiped away while the screen was already dark.
        if (isFinishing) leave()
        voice.cancel()
        hub.micOpen = false
        super.onDestroy()
    }

    private var pressStartedAt = 0L

    /** A finger on the screen; the side buttons go through [talkPress]. */
    private fun touchTalking(agent: String) {
        // Already listening because of a side button: letting go sends.
        if (listening.value && !released.value) return
        byButton.value = false
        startTalking(agent)
    }

    private fun startTalking(agent: String) {
        if (!hub.hasAgent) return
        // The last message is still looking for a signal: it goes on by itself.
        if (listening.value) {
            Log.i("OpenComsVoice", "pressed again while the last message was on its way")
            tooLong?.cancel()
            voice.setAside()
            hub.micOpen = false
        }
        currentAgent = agent
        talkingTo = agent
        pressStartedAt = System.currentTimeMillis()
        hub.speaker.stop()
        hub.startTalking(agent)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!voice.available) return
        heard.value = null
        notHeard = null
        listening.value = true
        released.value = false
        live.value = true
        hub.micOpen = true
        voice.start()
    }

    private fun stopTalking(agent: String) {
        if (!hub.hasAgent) return
        currentAgent = agent
        val held = System.currentTimeMillis() - pressStartedAt
        if (!voice.available) {
            // No on-watch recognizer: tap opens the system voice input screen.
            launchSystemVoice()
            return
        }
        if (!listening.value || released.value) return
        Log.i("OpenComsVoice", "let go after $held ms, live words=${live.value}")
        if (held < 350) {
            voice.cancel()
            listening.value = false
            hub.micOpen = false
            hub.hint(agent, "Keep holding while you talk")
            return
        }
        finishTalking()
    }

    private fun finishTalking() {
        released.value = true
        voice.stop()
    }

    /** The microphone is a must. Without notifications there is no chip on the watch face to come back with. */
    private fun record() {
        val missing = listOfNotNull(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 })
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        // Without the place it records just the same. Android stops asking by itself after a second no.
        val where = hub.recorder.let { if (it.placesOk == true) it.placesToAsk else emptyList() }
        if (missing.isEmpty() && where.isEmpty()) startRecording() else recordPermission.launch((missing + where).toTypedArray())
    }

    private fun startRecording() {
        hub.speaker.stop()
        hub.recorder.start()
        if (hub.recorder.problem.value == null) showRecording()
    }

    private fun showRecording() {
        backSoon = true
        startActivity(Intent(this, RecordingActivity::class.java))
    }

    private fun launchSystemVoice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Talk to ${hub.contacts.value.firstOrNull { it.id == currentAgent }?.name ?: "your agent"}")
        try {
            systemVoice.launch(i)
            backSoon = true
        } catch (e: Exception) {
            hub.hint(currentAgent, "No voice input on this watch. Type in the phone app instead.")
        }
    }

    companion object {
        const val EXTRA_AGENT = "agent"
        const val EXTRA_PLAY = "play"
        /** the message itself, as JSON */
        const val EXTRA_MESSAGE = "message"
        private const val MAX_TALK_MS = 60_000L
        const val ACTION_ON_PHONE = "dev.opencoms.wear.ON_PHONE"
        const val EXTRA_CHAT_ON_PHONE = "chat_on_phone"
        /** a request to show, even one put off with "Later" */
        const val EXTRA_ASK = "ask"
        const val EXTRA_ASK_ON_PHONE = "ask_on_phone"
        /** With one of these, whoever started the app said where to go. */
        private val TARGETS = listOf(EXTRA_AGENT, EXTRA_ASK, EXTRA_ASK_ON_PHONE, EXTRA_CHAT_ON_PHONE)
        /** The app comes back within this time after the screen goes on, if it comes back at all. */
        private const val BACK_MS = 2_000L
    }
}

@Composable
fun WatchScreen(
    hub: WatchHub,
    requested: Pair<String, Long>?,
    listening: Boolean,
    heard: String?,
    level: Float,
    onPageAgent: (String) -> Unit,
    onPressStart: (String) -> Unit,
    onPressEnd: (String) -> Unit,
    byButton: Boolean = false,
    released: Boolean = false,
    turns: Flow<Int> = emptyFlow(),
    onAsking: (Boolean) -> Unit = {},
    onSettings: () -> Unit = {},
    onRecord: () -> Unit = {},
    onRecording: () -> Unit = {},
    wanted: Pair<String, Long>? = null,
    /** The wrist is turned away. */
    resting: Boolean = false,
    /** Nothing else is on top. */
    front: Boolean = true,
    minute: Int = 0,
    /** Changes when the person opens the app. */
    entered: Int = 0,
    /** Words come back while the person talks. */
    live: Boolean = true,
) {
    val states by hub.states.collectAsStateWithLifecycle()
    val playing by hub.speaker.playing.collectAsStateWithLifecycle()
    val fallback by hub.speaker.fallback.collectAsStateWithLifecycle()
    val phone by hub.phone.collectAsStateWithLifecycle()
    val contacts by hub.contacts.collectAsStateWithLifecycle()
    val approvals by hub.approvals.collectAsStateWithLifecycle()
    val call by hub.ringing.collectAsStateWithLifecycle()
    val answers by hub.answers.collectAsStateWithLifecycle()
    var later by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(wanted) { wanted?.let { later = later - it.first } }
    // An open request comes before everything else, except while you're talking.
    val ask = approvals.open.filter { it.id !in later && !listening }.let { all -> all.firstOrNull { it.id == wanted?.first } ?: all.firstOrNull() }
    val pictures by hub.pictures.collectAsStateWithLifecycle()
    val onPhone by hub.opener.state.collectAsStateWithLifecycle()
    val messages by hub.messages.collectAsStateWithLifecycle()
    val unsent by hub.unsent.waiting.collectAsStateWithLifecycle()
    val senders = remember(messages, contacts) { messages.asReversed().map { it.agent }.distinct().mapNotNull { id -> contacts.firstOrNull { it.id == id } } }
    var hasMessages by remember { mutableStateOf(senders.isNotEmpty()) }
    var news by remember { mutableStateOf(false) }
    var known by remember { mutableIntStateOf(messages.size) }
    LaunchedEffect(messages) {
        news = messages.size > known
        known = messages.size
        if (news) delay(NEWS_MS)
        news = false
    }
    // what waits for you if anything does, one page per AI, then the recorder if it's switched on (or still running), then settings
    val recorderOn by hub.recorder.on.collectAsStateWithLifecycle()
    val recording by hub.recorder.now.collectAsStateWithLifecycle()
    val hasRecorder = recorderOn || recording != null
    val pages = remember(hasMessages, contacts, hasRecorder) {
        listOfNotNull(MESSAGES_PAGE.takeIf { hasMessages }) + contacts.map { it.id } + listOfNotNull(RECORDER_PAGE.takeIf { hasRecorder }) + SETTINGS_PAGE
    }
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val focus = remember { FocusRequester() }
    val turner = remember { PageTurner(pager, scope) }
    SideEffect { turner.pages = pages }

    // Dragging along the left side changes the volume, along the right side the AI.
    val context = LocalContext.current
    val volume = remember { Volume(context) }
    val hint = remember { HintMemory(context) }
    var pressing by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf<Side?>(null) }
    var showVolume by remember { mutableStateOf(false) }
    var volumeLevel by remember { mutableFloatStateOf(0f) }
    var pageDrag by remember { mutableFloatStateOf(0f) }
    var pageFrom by remember { mutableIntStateOf(0) }
    var pageTo by remember { mutableIntStateOf(0) }
    var hintShownAt by remember { mutableLongStateOf(0L) }
    var hintNeeded by remember { mutableStateOf(hint.needed) }
    val bezel = remember { BezelTouch() }
    val dial = remember { Dial() }
    val dialSteps = remember { DialSteps(context) }
    var bezelTurns by remember { mutableIntStateOf(0) }
    /** [up] = part of the whole range. */
    fun changeVolume(up: Float) {
        volumeLevel = (volumeLevel + up).coerceIn(0f, 1f)
        showVolume = true
        if (volume.set(volumeLevel)) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }
    fun goTo(page: Int) {
        if (!turner.to(page)) return
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        // A side button pressed before the page has arrived talks to where it's going.
        pages.getOrNull(turner.target)?.let { id -> if (contacts.any { it.id == id }) onPageAgent(id) }
    }
    LaunchedEffect(dragging, bezelTurns) {
        if (dragging != Side.LEFT) {
            delay(700)
            showVolume = false
        }
    }
    // The first page comes and goes only while nothing moves and nobody talks. The page on screen stays where it is.
    val still = !listening && !pressing && dragging == null && !pager.isScrollInProgress
    LaunchedEffect(senders.isNotEmpty(), still) { if (still) hasMessages = senders.isNotEmpty() }
    // While the pages turn, everything around them stays as it was: working it out again for each one that goes by makes it stutter.
    val at by remember { derivedStateOf { if (turner.from == null) pager.currentPage else -1 } }
    val here = turner.from ?: pages.getOrNull(at)
    val shown = contacts.firstOrNull { it.id == here }
    val faces = remember { mutableStateMapOf<String, Boolean>() }
    // Once, on a calm screen, when there is a real AI to talk to.
    val showHint = hintNeeded && shown != null && !shown.isNobody && ask == null && !listening && playing == null &&
        (states[shown.id] ?: AgentState()).let { !it.thinking && it.last == null && it.status == null }

    LaunchedEffect(contacts) { FaceImages.load(context.resources, contacts.map { Brands.of(it.kind, it.name) }) }

    val first by rememberUpdatedState(pages.first())
    LaunchedEffect(entered) {
        // What came while the app was away reaches the pages only a few frames after it's back.
        if (entered > 0 && withTimeoutOrNull(ENTER_MS) { snapshotFlow { first }.first { it == MESSAGES_PAGE } } != null) pager.scrollToPage(0)
    }
    LaunchedEffect(requested, contacts) {
        val ix = pages.indexOf(requested?.first)
        if (ix >= 0) pager.scrollToPage(ix)
    }
    var talkedTo by remember { mutableStateOf(false) }
    LaunchedEffect(here, pages, turner.from == null) {
        // When a page comes or goes in front of this one, the pager finds its place again in the next frame.
        withFrameNanos {}
        if (turner.from != null) return@LaunchedEffect
        val page = pages.getOrNull(pager.currentPage)
        val contact = contacts.firstOrNull { it.id == page }
        hub.shown = contact?.id
        // A side button needs someone to talk to on the other pages too.
        (contact ?: contacts.firstOrNull().takeIf { !talkedTo })?.let {
            talkedTo = true
            onPageAgent(it.id)
        }
        if (page == SETTINGS_PAGE) onSettings()
    }
    LaunchedEffect(ask == null, call == null) {
        onAsking(ask != null || call != null)
        if (ask == null) focus.requestFocus()
    }
    LaunchedEffect(turns, pages) { turns.collect { goTo(turner.target + it) } }
    // The screen takes more battery than anything else here. It stays on while you talk, wait for an answer, hear it or
    // read it, and for a moment after a touch. Then the watch's own time begins.
    val thinking = shown != null && states[shown.id]?.thinking == true
    var patient by remember { mutableStateOf(false) }
    LaunchedEffect(thinking) {
        patient = thinking
        if (thinking) delay(SCREEN_WAIT_MS)
        patient = false
    }
    // Only a touch or a turn counts, not every raise of the wrist. Also after the last spoken word.
    var touches by remember { mutableIntStateOf(0) }
    var inUse by remember { mutableStateOf(false) }
    LaunchedEffect(touches, entered, playing == null) {
        inUse = true
        delay(SCREEN_TOUCH_MS)
        inUse = false
    }
    // Which agent's answer is on screen, and how long it takes to read. A touch means still reading.
    var answerTime by remember { mutableStateOf<Pair<String, Long>?>(null) }
    val toRead = if (ask != null) SCREEN_ASK_MS else answerTime?.takeIf { it.first == shown?.id }?.second ?: 0L
    var reading by remember { mutableStateOf(false) }
    LaunchedEffect(touches, toRead, ask?.id) {
        reading = toRead > 0
        delay(toRead)
        reading = false
    }
    // Coming back begins anew.
    LaunchedEffect(resting, front) {
        if (resting || !front) {
            inUse = false
            reading = false
        }
    }
    val update by hub.updates.step.collectAsStateWithLifecycle()
    // A watch that goes to sleep would stop the download.
    val updating = here == SETTINGS_PAGE && update.busy
    val stayOn = front && !resting && (listening || patient || playing != null || call != null || inUse || reading || updating)
    DisposableEffect(stayOn) {
        view.keepScreenOn = stayOn
        onDispose { view.keepScreenOn = false }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            // Turn the crown / bezel to flip between your AIs.
            .onRotaryScrollEvent { e ->
                touches++
                if (dragging != null || bezel.touching) return@onRotaryScrollEvent true
                val side = bezel.side(SystemClock.uptimeMillis())
                // An open answer scrolls. The left side stays the volume.
                if (side != Side.LEFT && dial.onTurn?.invoke(e.verticalScrollPixels) == true) return@onRotaryScrollEvent true
                val step = dialSteps.add(e.verticalScrollPixels)
                if (step != 0) {
                    when (side) {
                        Side.LEFT -> {
                            volumeLevel = volume.level
                            changeVolume(step.toFloat() / volume.steps)
                            bezelTurns++
                        }
                        // Clockwise is the next one, on the right edge as on a real dial.
                        else -> goTo(turner.target + step)
                    }
                }
                true
            }
            .watchBezel(bezel)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    touches++
                    // The time counts from the end of a long scroll, not from its start.
                    do { val e = awaitPointerEvent(PointerEventPass.Final) } while (e.changes.any { it.pressed })
                    touches++
                }
            }
            // Any touch puts the hint away and still does what it normally does.
            .pointerInput(showHint) {
                if (!showHint) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    hint.dismissed(hintShownAt)
                    hintNeeded = false
                }
            }
            .focusRequester(focus)
            .focusable(),
    ) {
        val sides = Modifier.sideDrags(
            talking = { pressing },
            onStart = { side ->
                dragging = side
                if (side == Side.LEFT) {
                    volumeLevel = volume.level
                } else {
                    pageDrag = 0f
                    pageFrom = pager.currentPage
                    pageTo = pageFrom
                }
            },
            onDrag = { side, clockwise ->
                if (side == Side.LEFT) changeVolume(clockwise / VOLUME_DRAG)
                else {
                    pageDrag += clockwise
                    // The first step comes early, so a short flick is enough.
                    val steps = ((abs(pageDrag) + PAGE_DRAG / 2) / PAGE_DRAG).toInt() * (if (pageDrag < 0) -1 else 1)
                    val target = (pageFrom + steps).coerceIn(0, pages.lastIndex)
                    if (target != pageTo) {
                        pageTo = target
                        goTo(target)
                    }
                }
            },
            onEnd = { dragging = null },
        )
        /** To the agent first, so that it's on screen when it starts to talk. */
        fun openMessage(id: String) {
            scope.launch {
                val ix = pages.indexOf(id)
                if (ix >= 0) pager.scrollToPage(ix)
                hub.openMessage(id)
            }
        }
        HorizontalPager(state = pager, key = { pages.getOrElse(it) { _ -> it } }, modifier = Modifier.fillMaxSize().then(sides)) { page ->
            val contact = contacts.firstOrNull { it.id == pages.getOrNull(page) }
            if (pages.getOrNull(page) == MESSAGES_PAGE) {
                MessagesPage(senders.map { s -> s to messages.count { it.agent == s.id } }, onOpen = { openMessage(it.id) })
                return@HorizontalPager
            }
            if (pages.getOrNull(page) == RECORDER_PAGE) {
                RecorderPage(hub.recorder, onStart = onRecord, onOpen = onRecording)
                return@HorizontalPager
            }
            if (contact == null) {
                SettingsPage(phone, fallback, hub.updates, unsent.size, onCheck = hub.finder::check)
                return@HorizontalPager
            }
            if (contact.isNobody) {
                // No logo here that the dots and messages have to match.
                LaunchedEffect(contact.id) { faces[contact.id] = false }
                SetupPage(phone, onGetApp = hub.opener::getApp, onOpenPhone = { hub.opener.chat(contact.id) })
                return@HorizontalPager
            }
            val st = states[contact.id] ?: AgentState()
            // One that only goes by is just its logo. It's the same picture, so the rest can come once nothing moves.
            var whole by remember(contact.id) { mutableStateOf(turner.from == null || st.thinking) }
            if (!whole) {
                LaunchedEffect(contact.id) {
                    snapshotFlow { turner.from }.first { it == null }
                    whole = true
                }
                PassingPage(contact, unsent.count { it.agent == contact.id })
                return@HorizontalPager
            }
            val current = contact.id == here
            // The speaker reports its character's id, which AIs without their own character share.
            val speaking = playing?.takeIf { it.agent == contact.id || (current && it.agent == Cast.byId(contact.id).id) }
            val emotion: String = when {
                speaking != null -> speaking.emotion ?: "talking"
                current && listening -> "listening"
                st.thinking -> "thinking"
                st.mood != null -> st.mood
                else -> "idle"
            }
            val openChat = { hub.opener.chat(contact.id) }
            val fill = remember(st.last) { st.last?.screen?.let { hub.screens.open(st.lastId, it) } }
            val putOff = remember(st.last) { st.last?.later }
            val replying by hub.replying.collectAsStateWithLifecycle()
            CompositionLocalProvider(LocalOpenOnPhone provides openChat, LocalOpenLink provides hub.opener::link, LocalDial provides dial, LocalGetFilm provides hub.getFilm, LocalOnButton provides { hub.press(contact.id, it, context) }) {
                TalkPage(
                    contact, st, emotion, speaking,
                    listening = current && listening, heard = heard, level = level,
                    ownVoice = fallback != null,
                    pictures = st.last?.attachments.orEmpty().mapNotNull { a -> pictures[a.id]?.let { Shown(it, a.id.takeIf { a.kind == "video" }) } },
                    onPressStart = {
                        pressing = true
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        onPressStart(contact.id)
                    },
                    onPressEnd = {
                        pressing = false
                        onPressEnd(contact.id)
                    },
                    // tap = hear the last answer again, or stop it
                    onTap = {
                        when {
                            current && listening -> onPressEnd(contact.id)
                            speaking != null -> hub.speaker.stop()
                            else -> hub.play(contact.id)
                        }
                    },
                    byButton = byButton,
                    released = released,
                    live = live,
                    unsent = unsent.count { it.agent == contact.id },
                    onFace = { faces[contact.id] = it },
                    onAnswer = { ms ->
                        if (ms != null) {
                            hub.reading = contact.id
                            answerTime = contact.id to ms
                        } else {
                            if (hub.reading == contact.id) hub.reading = null
                            if (answerTime?.first == contact.id) answerTime = null
                        }
                    },
                    replying = replying?.let { it.agent == contact.id && it.id == st.lastId } == true,
                    onReply = { hub.replyToThis(contact.id, toggle = true) }.takeIf { st.last?.via != null && st.lastId != null },
                    onPhone = openChat,
                    onFix = hub.fixFor(contact.id, st.last),
                    fill = fill,
                    onFilled = { hub.sendFilled(contact.id, it) },
                    byId = pictures,
                    onStop = st.stopId?.let { id -> { hub.stop(contact.id, id) } },
                    onLater = putOff?.let { b -> { hub.press(contact.id, b, context) } },
                    still = resting,
                )
            }
        }
        val onLogo = shown != null && faces[shown.id] != false
        // An open answer has the whole screen.
        if (dial.onTurn == null) PageDots({ pager.currentPage }, pages.size) { page ->
            contacts.firstOrNull { it.id == pages.getOrNull(page) && faces[it.id] != false }?.let { faceInk(Brands.of(it.kind, it.name)) } ?: Color.White
        }
        AnimatedVisibility(showVolume, enter = fadeIn(), exit = fadeOut()) { VolumeArc(volumeLevel) }
        if (showHint && shown != null) {
            LaunchedEffect(Unit) { hintShownAt = SystemClock.uptimeMillis() }
            // Going down, clockwise, is the next AI, going up the one before.
            val others = listOf(1, -1).map { contacts[(contacts.indexOf(shown) + it).mod(contacts.size)] }.filter { it.id != shown.id }.distinct()
            SideHint(Brands.of(shown.kind, shown.name), others.map { Brands.of(it.kind, it.name) })
        }
        val waiting = senders.firstOrNull()
        val onMessages = here == MESSAGES_PAGE
        if (waiting != null && !onMessages && !listening && !resting && dial.onTurn == null) {
            // Who it's from, for a moment. After that, and above words that have to stay readable, only how many there are.
            if (news && (shown == null || onLogo)) {
                ReplyWaiting(waiting, Modifier.align(Alignment.TopCenter).padding(top = 14.dp)) { openMessage(waiting.id) }
            } else {
                MessageCount(messages.size, Modifier.align(Alignment.TopCenter)) {
                    // One opens by itself, among several you choose.
                    if (senders.size > 1 && pages.first() == MESSAGES_PAGE) goTo(0) else openMessage(waiting.id)
                }
            }
        }
        if (ask != null) {
            val asker = contacts.firstOrNull { it.id == "pc:${ask.agent}" }
            val brand = Brands.of(asker?.kind ?: ask.agent?.substringBefore(':').orEmpty(), ask.agentName)
            ApprovalPage(ask, brand, answers[ask.id], onAnswer = { hub.answer(ask, it) }, onPhone = { hub.opener.ask(ask.id) }, onLater = {
                later = later + ask.id
                hub.later(ask)
            })
        }
        onPhone?.let { now ->
            val brand = contacts.firstOrNull { it.id == now.request.chat }?.let { Brands.of(it.kind, it.name) }
            OnPhonePage(now, brand, onApp = { now.request.chat?.let { hub.opener.chat(it, app = true) } }, onClose = hub.opener::close)
        }
        call?.let { now ->
            CallPage(now, Brands.of(now.kind, now.name), onAnswer = {
                hub.stopRinging()
                openMessage(now.agent)
            }, onLater = { hub.stopRinging() }, onOver = { hub.ringOver(now) })
        }
        // A call shows on the resting screen too.
        if (resting && call == null) {
            val note = waiting?.let { if (senders.size > 1) "${messages.size} messages" else "${it.name} replied" } ?: ask?.let { "${it.agentName} needs your OK" } ?: if (thinking) "Thinking…" else null
            RestingScreen(shown?.takeIf { !it.isNobody }?.let { Brands.of(it.kind, it.name) }, note, minute)
        }
    }
}

/** A slower answer still comes, with the screen off ([Waiting]). */
private const val SCREEN_WAIT_MS = 60_000L

/** After a touch, on top of the watch's own screen timeout. Two minutes was too much: holding the screen on took a tenth of a day's battery. */
internal const val SCREEN_TOUCH_MS = 20_000L

/** To read a request and decide. */
private const val SCREEN_ASK_MS = 45_000L

/** How long after opening the app the messages page may still come up by itself. */
private const val ENTER_MS = 1_000L

/** How long the screen says who a new message is from. */
private const val NEWS_MS = 8_000L

private const val MESSAGES_PAGE = "page:messages"
private const val RECORDER_PAGE = "page:recorder"
private const val SETTINGS_PAGE = "page:settings"

/** Dragging this much of the screen's height goes from silent to loudest. */
private const val VOLUME_DRAG = 0.6f

/** Dragging this much of the screen's height is one AI further. */
private const val PAGE_DRAG = 0.24f

/** Dots that follow the bottom curve of the round screen. Another page only draws them again. */
@Composable
private fun PageDots(page: () -> Int, count: Int, colorOn: (Int) -> Color) {
    Canvas(Modifier.fillMaxSize()) {
        val current = page()
        val color = colorOn(current)
        val r = size.minDimension / 2 - 6.dp.toPx()
        val step = 5.0
        for (i in 0 until count) {
            // first page on the left
            val a = Math.toRadians(90 - (i - (count - 1) / 2.0) * step)
            val p = Offset(center.x + (r * kotlin.math.cos(a)).toFloat(), center.y + (r * kotlin.math.sin(a)).toFloat())
            drawCircle(if (i == current) color else color.copy(alpha = 0.38f), (if (i == current) 3.dp else 2.dp).toPx(), p)
        }
    }
}
