package dev.opencoms.wear

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.util.Log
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.ButtonActions
import dev.opencoms.protocol.Cast

class WatchActivity : ComponentActivity() {
    private val hub get() = (application as WatchApp).hub

    /** Which agent the UI should jump to (from a notification tap). */
    private val requested = mutableStateOf<Pair<String, Long>?>(null)
    private val wanted = mutableStateOf<Pair<String, Long>?>(null)
    private val listening = mutableStateOf(false)
    private val heard = mutableStateOf<String?>(null)
    private val level = mutableStateOf(0f)
    private var currentAgent: String = "demo"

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
        SystemClock::elapsedRealtime, { listening.value },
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
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val systemVoice = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val text = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (text != null) hub.sendText(currentAgent, text)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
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
                if (text.isNullOrBlank() && why != null) hub.hint(currentAgent, why) else hub.sendText(currentAgent, text.orEmpty())
            },
            onLevel = { level.value = it },
            agent = { currentAgent },
            onProblem = { notHeard = it },
        )
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            MaterialTheme {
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
                    turns = turns,
                    onAsking = { asking = it },
                    onSettings = { hub.updates.check(now = true) },
                )
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent?.getStringExtra(EXTRA_ASK)?.let { wanted.value = it to System.currentTimeMillis() }
        intent?.getStringExtra(EXTRA_ASK_ON_PHONE)?.let { hub.opener.ask(it) }
        intent?.getStringExtra(EXTRA_CHAT_ON_PHONE)?.let { hub.opener.chat(it) }
        val agent = intent?.getStringExtra(EXTRA_AGENT) ?: return
        if (intent.action == WatchHub.ACTION_ANSWER) hub.stopRinging()
        requested.value = agent to System.currentTimeMillis()
        if (intent.getBooleanExtra(EXTRA_PLAY, false)) hub.play(agent)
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

    override fun onResume() {
        super.onResume()
        buttons.onQuick = { down -> if (!asking) press(KnownWatches.QUICK, down) }
        buttons.open(this)
        hub.foreground = true
        hub.lookForPhone()
        hub.updates.check()
    }

    override fun onPause() {
        hub.foreground = false
        hub.stopLooking()
        buttons.onQuick = null
        buttons.giveQuickBack()
        tooLong?.cancel()
        // The screen went off, or another app came up: what was said until now still counts.
        if (listening.value) finishTalking()
        super.onPause()
    }

    override fun onDestroy() {
        voice.cancel()
        super.onDestroy()
    }

    private var pressStartedAt = 0L

    /** A finger on the screen; the side buttons go through [talkPress]. */
    private fun touchTalking(agent: String) {
        // Already listening because of a side button: letting go sends.
        if (listening.value) return
        byButton.value = false
        startTalking(agent)
    }

    private fun startTalking(agent: String) {
        currentAgent = agent
        pressStartedAt = System.currentTimeMillis()
        hub.speaker.stop()
        if (hub.outOfReach(agent)) {
            hub.sayOutOfReach(agent)
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!voice.available) return
        heard.value = null
        notHeard = null
        listening.value = true
        released.value = false
        hub.micOpen = true
        voice.start()
    }

    private fun stopTalking(agent: String) {
        currentAgent = agent
        val held = System.currentTimeMillis() - pressStartedAt
        if (!voice.available) {
            // No on-watch recognizer: tap opens the system voice input screen.
            launchSystemVoice()
            return
        }
        if (!listening.value) return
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

    private fun launchSystemVoice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Talk to ${hub.contacts.value.firstOrNull { it.id == currentAgent }?.name ?: "your AI"}")
        try {
            systemVoice.launch(i)
        } catch (e: Exception) {
            hub.hint(currentAgent, "No voice input on this watch. Type in the phone app instead.")
        }
    }

    companion object {
        const val EXTRA_AGENT = "agent"
        const val EXTRA_PLAY = "play"
        private const val MAX_TALK_MS = 60_000L
        const val ACTION_ON_PHONE = "dev.opencoms.wear.ON_PHONE"
        const val EXTRA_CHAT_ON_PHONE = "chat_on_phone"
        /** a request to show, even one put off with "Later" */
        const val EXTRA_ASK = "ask"
        const val EXTRA_ASK_ON_PHONE = "ask_on_phone"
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
    wanted: Pair<String, Long>? = null,
) {
    val states by hub.states.collectAsStateWithLifecycle()
    val playing by hub.speaker.playing.collectAsStateWithLifecycle()
    val fallback by hub.speaker.fallback.collectAsStateWithLifecycle()
    val phone by hub.phone.collectAsStateWithLifecycle()
    val contacts by hub.contacts.collectAsStateWithLifecycle()
    val approvals by hub.approvals.collectAsStateWithLifecycle()
    val answers by hub.answers.collectAsStateWithLifecycle()
    var later by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(wanted) { wanted?.let { later = later - it.first } }
    // An open request comes before everything else, except while you're talking.
    val ask = approvals.open.filter { it.id !in later && !listening }.let { all -> all.firstOrNull { it.id == wanted?.first } ?: all.firstOrNull() }
    val pictures by hub.pictures.collectAsStateWithLifecycle()
    val onPhone by hub.opener.state.collectAsStateWithLifecycle()
    // one page per AI, then settings
    val pager = rememberPagerState { contacts.size + 1 }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val focus = remember { FocusRequester() }
    var rotaryAccum by remember { mutableFloatStateOf(0f) }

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
    var bezelTurns by remember { mutableIntStateOf(0) }
    /** [up] = part of the whole range. */
    fun changeVolume(up: Float) {
        volumeLevel = (volumeLevel + up).coerceIn(0f, 1f)
        showVolume = true
        if (volume.set(volumeLevel)) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }
    fun goTo(page: Int) {
        val target = page.coerceIn(0, contacts.size)
        if (target == pager.targetPage) return
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        scope.launch { pager.animateScrollToPage(target) }
    }
    LaunchedEffect(dragging, bezelTurns) {
        if (dragging != Side.LEFT) {
            delay(700)
            showVolume = false
        }
    }
    val shown = contacts.getOrNull(pager.currentPage)
    val faces = remember { mutableStateMapOf<String, Boolean>() }
    // Once, on a calm screen, when there is a real AI to talk to.
    val showHint = hintNeeded && shown != null && !shown.isDemo && ask == null && !listening && playing == null &&
        (states[shown.id] ?: AgentState()).let { !it.thinking && it.last == null && it.status == null }

    LaunchedEffect(requested, contacts) {
        val ix = contacts.indexOfFirst { it.id == requested?.first }
        if (ix >= 0) pager.scrollToPage(ix)
    }
    LaunchedEffect(contacts) {
        hub.replies.collect { agent ->
            val ix = contacts.indexOfFirst { it.id == agent }
            if (ix >= 0 && ix != pager.currentPage) pager.animateScrollToPage(ix)
        }
    }
    LaunchedEffect(pager.currentPage, contacts) {
        val contact = contacts.getOrNull(pager.currentPage)
        if (contact != null) onPageAgent(contact.id) else onSettings()
    }
    LaunchedEffect(ask == null) {
        onAsking(ask != null)
        if (ask == null) focus.requestFocus()
    }
    LaunchedEffect(turns, contacts) { turns.collect { goTo(pager.targetPage + it) } }
    // Neither a finger that holds still nor a side button keeps the screen on, and nothing does while you wait for
    // an answer and hear it.
    val thinking = shown != null && states[shown.id]?.thinking == true
    var patient by remember { mutableStateOf(false) }
    LaunchedEffect(thinking) {
        patient = thinking
        if (thinking) delay(SCREEN_WAIT_MS)
        patient = false
    }
    val stayOn = listening || patient || playing != null
    DisposableEffect(stayOn) {
        view.keepScreenOn = stayOn
        onDispose { view.keepScreenOn = false }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            // Turn the crown / bezel to flip between your AIs.
            .onRotaryScrollEvent { e ->
                if (dragging != null || bezel.touching) return@onRotaryScrollEvent true
                val side = bezel.side(SystemClock.uptimeMillis())
                // An open answer scrolls. The left side stays the volume.
                if (side != Side.LEFT && dial.onTurn?.invoke(e.verticalScrollPixels) == true) return@onRotaryScrollEvent true
                rotaryAccum += e.verticalScrollPixels
                val step = when {
                    rotaryAccum > ROTARY_STEP -> 1
                    rotaryAccum < -ROTARY_STEP -> -1
                    else -> 0
                }
                if (step != 0) {
                    rotaryAccum = 0f
                    when (side) {
                        Side.LEFT -> {
                            volumeLevel = volume.level
                            changeVolume(step.toFloat() / volume.steps)
                            bezelTurns++
                        }
                        // On the right, clockwise is down, and dragging down goes back.
                        Side.RIGHT -> goTo(pager.targetPage - step)
                        null -> goTo(pager.targetPage + step)
                    }
                }
                true
            }
            .watchBezel(bezel)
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
            onDrag = { side, up ->
                if (side == Side.LEFT) changeVolume(up / VOLUME_DRAG)
                else {
                    pageDrag += up
                    // The first step comes early, so a short flick is enough.
                    val steps = ((abs(pageDrag) + PAGE_DRAG / 2) / PAGE_DRAG).toInt() * (if (pageDrag < 0) -1 else 1)
                    val target = (pageFrom + steps).coerceIn(0, contacts.size)
                    if (target != pageTo) {
                        pageTo = target
                        goTo(target)
                    }
                }
            },
            onEnd = { dragging = null },
        )
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize().then(sides)) { page ->
            val contact = contacts.getOrNull(page)
            if (contact == null) {
                SettingsPage(phone, fallback, hub.updates, onCheck = { hub.lookForPhone() })
                return@HorizontalPager
            }
            val st = states[contact.id] ?: AgentState()
            val current = page == pager.currentPage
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
            CompositionLocalProvider(LocalOpenOnPhone provides openChat, LocalOpenLink provides hub.opener::link, LocalDial provides dial) {
                TalkPage(
                    contact, st, emotion, speaking,
                    listening = current && listening, heard = heard, level = level,
                    ownVoice = fallback != null,
                    pictures = st.last?.attachments.orEmpty().mapNotNull { pictures[it.id] },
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
                    onFace = { faces[contact.id] = it },
                    onPhone = openChat,
                )
            }
        }
        val onLogo = shown != null && faces[shown.id] != false
        // An open answer has the whole screen.
        if (dial.onTurn == null) PageDots(pager.currentPage, contacts.size + 1, if (shown != null && onLogo) faceInk(Brands.of(shown.kind, shown.name)) else Color.White)
        AnimatedVisibility(showVolume, enter = fadeIn(), exit = fadeOut()) { VolumeArc(volumeLevel) }
        if (showHint && shown != null) {
            LaunchedEffect(Unit) { hintShownAt = SystemClock.uptimeMillis() }
            // Going up is the next AI, going down the one before.
            val others = listOf(1, -1).map { contacts[(pager.currentPage + it).mod(contacts.size)] }.filter { it.id != shown.id }.distinct()
            SideHint(Brands.of(shown.kind, shown.name), others.map { Brands.of(it.kind, it.name) })
        }
        if (ask != null) ApprovalPage(ask, answers[ask.id], onAnswer = { hub.answer(ask, it) }, onPhone = { hub.opener.ask(ask.id) }, onLater = {
            later = later + ask.id
            hub.later(ask)
        })
        onPhone?.let { now ->
            val brand = contacts.firstOrNull { it.id == now.request.chat }?.let { Brands.of(it.kind, it.name) }
            OnPhonePage(now, brand, onApp = { now.request.chat?.let { hub.opener.chat(it, app = true) } }, onClose = hub.opener::close)
        }
    }
}

/** A slower answer still comes, with the screen off ([Waiting]). */
private const val SCREEN_WAIT_MS = 60_000L

private const val ROTARY_STEP = 48f

/** Dragging this much of the screen's height goes from silent to loudest. */
private const val VOLUME_DRAG = 0.6f

/** Dragging this much of the screen's height is one AI further. */
private const val PAGE_DRAG = 0.24f

/** Last page: is the phone there, and which version is this. */
@Composable
private fun SettingsPage(phone: PhoneLink, fallback: String?, updates: WatchUpdates, onCheck: () -> Unit) {
    val release by updates.release.collectAsStateWithLifecycle()
    val step by updates.step.collectAsStateWithLifecycle()
    val busy = step is UpdateStep.Downloading || step == UpdateStep.Installing
    val view = LocalView.current
    // A watch that goes to sleep would stop the download.
    DisposableEffect(busy) {
        if (busy) view.keepScreenOn = true
        onDispose { if (busy) view.keepScreenOn = false }
    }
    val (label, color) = when (phone) {
        PhoneLink.CONNECTED -> "Phone connected" to Color(0xFF68D391)
        PhoneLink.NONE -> "Phone not connected" to Color(0xFFF6AD55)
        PhoneLink.UNKNOWN -> "Looking for phone…" to Muted
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Settings", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier.clip(CircleShape).background(Color(0xFF181D25)).clickable(onClickLabel = "Check again", onClick = onCheck)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(8.dp))
            Text(label, color = Color.White, fontSize = 14.sp)
        }
        val offer = updateLabel(step, release, BuildConfig.BUILD)
        if (offer != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                offer, color = if (busy) Color.White else Color.Black, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(CircleShape).background(if (busy) Color(0xFF181D25) else Color(0xFF7DD3FC))
                    .clickable(enabled = !busy, onClick = updates::install).padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        val problem = (step as? UpdateStep.Failed)?.note ?: fallback?.takeIf { offer == null }?.let { "Using the watch's voice: $it" }
        if (problem != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                problem, color = Color(0xFFF6AD55), fontSize = 12.sp, lineHeight = 15.sp,
                textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(14.dp))
        Text("Version ${BuildConfig.VERSION_NAME.removeSuffix("-dev")}", color = Muted, fontSize = 12.sp)
    }
}

/** Dots that follow the bottom curve of the round screen. */
@Composable
private fun PageDots(current: Int, count: Int, color: Color) {
    Canvas(Modifier.fillMaxSize()) {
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
