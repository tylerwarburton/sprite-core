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
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.Cast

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
            agent = { currentAgent },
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
            hub.hint(agent, "Keep holding while you talk")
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
            hub.hint(currentAgent, "No voice input on this watch. Type in the phone app instead.")
        }
    }

    companion object {
        const val EXTRA_AGENT = "agent"
        const val EXTRA_PLAY = "play"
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
) {
    val states by hub.states.collectAsStateWithLifecycle()
    val playing by hub.speaker.playing.collectAsStateWithLifecycle()
    val fallback by hub.speaker.fallback.collectAsStateWithLifecycle()
    val phone by hub.phone.collectAsStateWithLifecycle()
    val contacts by hub.contacts.collectAsStateWithLifecycle()
    val approvals by hub.approvals.collectAsStateWithLifecycle()
    val answers by hub.answers.collectAsStateWithLifecycle()
    var later by remember { mutableStateOf(emptySet<String>()) }
    // An open request comes before everything else, except while you're talking.
    val ask = approvals.open.firstOrNull { it.id !in later && !listening }
    val pictures by hub.pictures.collectAsStateWithLifecycle()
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
    LaunchedEffect(ask == null) { if (ask == null) focus.requestFocus() }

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
                SettingsPage(phone, fallback, onCheck = { hub.refreshPhone() })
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
            TalkPage(
                contact, st, emotion, speaking,
                listening = current && listening, heard = heard, level = level,
                ownVoice = fallback != null,
                pictures = st.last?.attachments.orEmpty().mapNotNull { pictures[it.id] },
                onPressStart = {
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    onPressStart(contact.id)
                },
                onPressEnd = { onPressEnd(contact.id) },
                // tap = hear the last answer again, or stop it
                onTap = { if (speaking != null) hub.speaker.stop() else hub.play(contact.id) },
            )
        }
        PageDots(pager.currentPage, contacts.size + 1)
        if (ask != null) ApprovalPage(ask, answers[ask.id], onAnswer = { hub.answer(ask, it) }, onLater = { later = later + ask.id })
    }
}

private const val ROTARY_STEP = 48f

/** Last page: is the phone there, and which version is this. */
@Composable
private fun SettingsPage(phone: PhoneLink, fallback: String?, onCheck: () -> Unit) {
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
        if (fallback != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                "Using the watch's voice: $fallback", color = Color(0xFFF6AD55), fontSize = 12.sp, lineHeight = 15.sp,
                textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(14.dp))
        Text("Version ${BuildConfig.VERSION_NAME.removeSuffix("-dev")}", color = Muted, fontSize = 12.sp)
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
