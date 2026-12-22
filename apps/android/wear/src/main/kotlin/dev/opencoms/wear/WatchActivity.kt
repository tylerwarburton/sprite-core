package dev.opencoms.wear

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.platform.LocalView
import android.view.HapticFeedbackConstants
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Character

class WatchActivity : ComponentActivity() {
    private val hub get() = (application as WatchApp).hub

    /** Which agent the UI should jump to (from a notification tap). */
    private val requested = mutableStateOf<Pair<String, Long>?>(null)
    private val listening = mutableStateOf(false)
    private val heard = mutableStateOf<String?>(null)
    private val level = mutableStateOf(0f)
    private var currentAgent: String = "demo"

    private lateinit var voice: VoiceInput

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
                level.value = 0f
                heard.value = null
                hub.sendText(currentAgent, text.orEmpty())
            },
            onLevel = { level.value = it },
        )
        handleIntent(intent)
        setContent {
            MaterialTheme {
                WatchScreen(
                    hub = hub,
                    requested = requested.value,
                    listening = listening.value,
                    heard = heard.value,
                    level = level.value,
                    onPageAgent = { currentAgent = it },
                    onPressStart = ::startTalking,
                    onPressEnd = ::stopTalking,
                    onQuick = { agent, text -> hub.sendText(agent, text) },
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
        val agent = intent?.getStringExtra(EXTRA_AGENT) ?: return
        requested.value = agent to System.currentTimeMillis()
        if (intent.getBooleanExtra(EXTRA_PLAY, false)) hub.play(agent)
    }

    override fun onResume() {
        super.onResume()
        hub.foreground = true
        hub.refreshPhone()
    }

    override fun onPause() {
        hub.foreground = false
        if (listening.value) voice.cancel()
        listening.value = false
        super.onPause()
    }

    override fun onDestroy() {
        voice.cancel()
        super.onDestroy()
    }

    private var pressStartedAt = 0L

    private fun startTalking(agent: String) {
        currentAgent = agent
        pressStartedAt = System.currentTimeMillis()
        hub.speaker.stop()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!voice.available) return
        heard.value = null
        listening.value = true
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
            hub.hint(agent, "Hold the button while you talk")
            return
        }
        voice.stop()
    }

    private fun launchSystemVoice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Talk to ${hub.contacts.value.firstOrNull { it.id == currentAgent }?.name ?: "your AI"}")
        try {
            systemVoice.launch(i)
        } catch (e: Exception) {
            hub.hint(currentAgent, "No voice input on this watch. Tap the face for quick replies.")
        }
    }

    companion object {
        const val EXTRA_AGENT = "agent"
        const val EXTRA_PLAY = "play"
    }
}

private val QUICK = listOf("Hi!", "Tell me a joke", "What time is it?", "Who are you?")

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
    onQuick: (String, String) -> Unit,
) {
    val states by hub.states.collectAsStateWithLifecycle()
    val playing by hub.speaker.playing.collectAsStateWithLifecycle()
    val phone by hub.phone.collectAsStateWithLifecycle()
    val contacts by hub.contacts.collectAsStateWithLifecycle()
    // one page per AI, then settings
    val pager = rememberPagerState { contacts.size + 1 }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val focus = remember { FocusRequester() }
    var rotaryAccum by remember { mutableFloatStateOf(0f) }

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
        contacts.getOrNull(pager.currentPage)?.let { onPageAgent(it.id) }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            // Turn the crown / bezel to flip between your AIs.
            .onRotaryScrollEvent { e ->
                rotaryAccum += e.verticalScrollPixels
                val step = when {
                    rotaryAccum > ROTARY_STEP -> 1
                    rotaryAccum < -ROTARY_STEP -> -1
                    else -> 0
                }
                if (step != 0) {
                    rotaryAccum = 0f
                    val target = (pager.currentPage + step).coerceIn(0, contacts.size)
                    if (target != pager.currentPage) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        scope.launch { pager.animateScrollToPage(target) }
                    }
                }
                true
            }
            .focusRequester(focus)
            .focusable(),
    ) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
            val contact = contacts.getOrNull(page)
            if (contact == null) {
                SettingsPage(phone, onCheck = { hub.refreshPhone() })
                return@HorizontalPager
            }
            val c = Cast.byId(contact.id)
            val st = states[c.id] ?: AgentState()
            val isCurrent = page == pager.currentPage
            val emotion: String = when {
                playing?.agent == c.id -> playing?.emotion ?: "talking"
                isCurrent && listening -> "listening"
                st.mood != null -> st.mood
                st.thinking -> "thinking"
                else -> "idle"
            }
            val line: String = when {
                st.status != null && st.last == null -> st.status
                st.thinking -> st.status ?: "Thinking…"
                st.last != null -> st.last.summary
                contact.isDemo && phone == PhoneLink.NONE -> "Phone not connected"
                contact.isDemo -> "Add your AIs in the phone app"
                else -> "Hold to talk"
            }
            CharacterPage(
                c, contact, emotion, line, st,
                onPressStart = { onPressStart(c.id) },
                onPressEnd = { onPressEnd(c.id) },
                onReplay = { hub.play(c.id) },
                onQuick = { onQuick(c.id, it) },
            )
        }
        PageDots(pager.currentPage, contacts.size + 1)
        if (listening) {
            val cur = contacts.getOrNull(pager.currentPage)
            val accent = Color(Brands.of(cur?.kind, cur?.name).accent)
            ListeningOverlay(heard, level, accent)
        }
    }
}

private const val ROTARY_STEP = 48f
private val Muted = Color(0xFF8B95A5)

/** Full-screen while holding: your words appear live, release sends. */
@Composable
private fun ListeningOverlay(heard: String?, level: Float, accent: Color) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.88f)), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2
            drawCircle(accent.copy(alpha = 0.35f + 0.5f * level), radius = r - 4f, style = Stroke(6f + 10f * level))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 26.dp)) {
            Text(
                heard ?: "Listening…",
                color = Color.White, fontSize = 17.sp, lineHeight = 22.sp, textAlign = TextAlign.Center,
                maxLines = 5, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Text("Let go to send", color = accent, fontSize = 13.sp)
        }
    }
}

@Composable
private fun CharacterPage(
    c: Character,
    contact: Contact,
    emotion: String,
    line: String,
    st: AgentState,
    onPressStart: () -> Unit,
    onPressEnd: () -> Unit,
    onReplay: () -> Unit,
    onQuick: (String) -> Unit,
) {
    var showQuick by remember { mutableStateOf(false) }
    val brand = Brands.of(contact.kind, contact.name)
    val accent = Color(brand.accent)
    // Before the first message the logo leads; after that the words do.
    val talkingAbout = st.last != null || st.status != null || st.thinking
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val d = maxHeight
        Column(
            Modifier.fillMaxSize().padding(top = d * 0.05f, bottom = d * 0.075f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AiBadge(
                brand, emotion,
                Modifier.size(d * if (talkingAbout) 0.27f else 0.42f).clip(CircleShape).clickable(onClickLabel = "Quick replies") { showQuick = true },
            )
            if (!talkingAbout) Text(contact.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Box(Modifier.weight(1f).fillMaxWidth(if (talkingAbout) 0.84f else 0.7f), contentAlignment = Alignment.Center) {
                Text(
                    line, color = if (talkingAbout) Color.White else Muted, fontSize = if (talkingAbout) 14.sp else 13.sp, lineHeight = 18.sp,
                    textAlign = TextAlign.Center, maxLines = if (talkingAbout) 4 else 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(enabled = st.last != null, onClickLabel = "Play again", onClick = onReplay),
                )
            }
            TalkButton(accent, d * 0.22f, onPressStart, onPressEnd)
        }
        if (showQuick) QuickReplies(accent, onClose = { showQuick = false }) { showQuick = false; onQuick(it) }
    }
}

/** Tap the logo: one-tap messages over a dark screen; tap beside them to close. */
@Composable
private fun QuickReplies(accent: Color, onClose: () -> Unit, onPick: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.94f)).clickable(onClickLabel = "Close", onClick = onClose),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        QUICK.forEach { q ->
            Text(
                q, color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(0.66f).clip(CircleShape).background(accent.copy(alpha = 0.28f)).clickable { onPick(q) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

/** Last page: is the phone there, and which version is this. */
@Composable
private fun SettingsPage(phone: PhoneLink, onCheck: () -> Unit) {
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
        Spacer(Modifier.height(14.dp))
        Text("Version ${BuildConfig.VERSION_NAME.removeSuffix("-dev")}", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun TalkButton(accent: Color, size: Dp, onPressStart: () -> Unit, onPressEnd: () -> Unit) {
    Box(
        Modifier.size(size)
            .clip(CircleShape)
            .background(accent)
            .semantics { contentDescription = "Hold to talk" }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    onPressStart()
                    tryAwaitRelease()
                    onPressEnd()
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        val ink = Color(0xFF0E1116)
        Canvas(Modifier.size(size * 0.48f)) {
            val w = this.size.width
            drawRoundRect(ink, Offset(w * 0.35f, w * 0.05f), Size(w * 0.3f, w * 0.5f), CornerRadius(w * 0.15f))
            drawArc(ink, 0f, 180f, false, Offset(w * 0.22f, w * 0.25f), Size(w * 0.56f, w * 0.45f), style = Stroke(w * 0.08f, cap = StrokeCap.Round))
            drawLine(ink, Offset(w * 0.5f, w * 0.7f), Offset(w * 0.5f, w * 0.88f), w * 0.08f, StrokeCap.Round)
            drawLine(ink, Offset(w * 0.35f, w * 0.9f), Offset(w * 0.65f, w * 0.9f), w * 0.08f, StrokeCap.Round)
        }
    }
}

/** Dots that follow the bottom curve of the round screen. */
@Composable
private fun PageDots(current: Int, count: Int) {
    Canvas(Modifier.fillMaxSize()) {
        val r = size.minDimension / 2 - 6.dp.toPx()
        val step = 5.0
        for (i in 0 until count) {
            // first page on the left
            val a = Math.toRadians(90 - (i - (count - 1) / 2.0) * step)
            val p = Offset(center.x + (r * kotlin.math.cos(a)).toFloat(), center.y + (r * kotlin.math.sin(a)).toFloat())
            drawCircle(if (i == current) Color.White else Color(0xFF555B66), (if (i == current) 3.dp else 2.dp).toPx(), p)
        }
    }
}
