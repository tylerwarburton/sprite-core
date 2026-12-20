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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.scale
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
    val pager = rememberPagerState { contacts.size }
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
                    val target = (pager.currentPage + step).coerceIn(0, (contacts.size - 1).coerceAtLeast(0))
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
            val contact = contacts.getOrNull(page) ?: return@HorizontalPager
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
                contact.isDemo && phone == PhoneLink.NONE -> "Phone not connected. Try me as a demo."
                contact.isDemo -> "Connect your AIs in the OpenComs phone app. I'm a demo until then."
                else -> "Hold the button and talk to ${contact.name}."
            }
            CharacterPage(
                c, contact, emotion, line, st,
                onPressStart = { onPressStart(c.id) },
                onPressEnd = { onPressEnd(c.id) },
                onReplay = { hub.play(c.id) },
                onQuick = { onQuick(c.id, it) },
            )
        }
        if (contacts.size > 1) {
            PageDots(pager.currentPage, contacts.size, Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp))
        }
        if (listening) {
            val cur = contacts.getOrNull(pager.currentPage)
            val accent = Color(Brands.of(cur?.kind, cur?.name).accent)
            ListeningOverlay(heard, level, accent)
        }
    }
}

private const val ROTARY_STEP = 48f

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
                color = Color.White, fontSize = if (heard == null) 16.sp else 15.sp, textAlign = TextAlign.Center,
                maxLines = 5, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Text("Let go to send", color = accent, fontSize = 11.sp)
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
    Column(
        Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("v${BuildConfig.VERSION_NAME}", color = Color(0xFF6B7280), fontSize = 9.sp)
        Text(contact.name, color = Color.White, fontSize = 16.sp)
        AiBadge(brand, emotion, Modifier.size(70.dp).clickable { showQuick = !showQuick })
        if (showQuick) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                QUICK.forEach { q ->
                    Text(
                        q, color = Color.White, fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 2.dp).clip(RoundedCornerShape(10.dp))
                            .background(accent.copy(alpha = 0.3f)).clickable { showQuick = false; onQuick(q) }
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
        } else {
            Text(
                line, color = Color.White, fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().height(48.dp).clickable(enabled = st.last != null, onClick = onReplay),
            )
        }
        Spacer(Modifier.height(4.dp))
        TalkButton(accent, false, 0f, onPressStart, onPressEnd)
    }
}

@Composable
private fun TalkButton(accent: Color, listening: Boolean, level: Float, onPressStart: () -> Unit, onPressEnd: () -> Unit) {
    Box(
        Modifier.size(54.dp)
            .scale(if (listening) 1.1f + level * 0.15f else 1f)
            .clip(CircleShape)
            .background(if (listening) Color.White else accent)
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
        Canvas(Modifier.size(26.dp)) {
            val w = size.width
            drawRoundRect(ink, Offset(w * 0.35f, w * 0.05f), Size(w * 0.3f, w * 0.5f), CornerRadius(w * 0.15f))
            drawArc(ink, 0f, 180f, false, Offset(w * 0.22f, w * 0.25f), Size(w * 0.56f, w * 0.45f), style = Stroke(w * 0.08f, cap = StrokeCap.Round))
            drawLine(ink, Offset(w * 0.5f, w * 0.7f), Offset(w * 0.5f, w * 0.88f), w * 0.08f, StrokeCap.Round)
            drawLine(ink, Offset(w * 0.35f, w * 0.9f), Offset(w * 0.65f, w * 0.9f), w * 0.08f, StrokeCap.Round)
        }
    }
}

@Composable
private fun PageDots(current: Int, count: Int, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(count) { i ->
            Box(
                Modifier.size(if (i == current) 6.dp else 4.dp).clip(CircleShape)
                    .background(if (i == current) Color.White else Color(0xFF555B66)),
            )
        }
    }
}
