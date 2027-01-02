package dev.opencoms.wear

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.AnswerButton
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Fixes
import dev.opencoms.protocol.choices
import dev.opencoms.protocol.hasCards
import dev.opencoms.protocol.stepsBeside
import dev.opencoms.protocol.withWait
import dev.opencoms.protocol.withoutScreen
import dev.opencoms.ui.AiBadge
import dev.opencoms.ui.ScreenFill
import kotlinx.coroutines.delay

internal val Muted = Color(0xFF8B95A5)

/** What fills the screen: the agent's logo, a small one while there are no words yet, what you said, or what the agent (or the app) says back. */
private enum class Stage { LOGO, WAIT, YOU, REPLY }

/**
 * One agent. At the start the whole screen is its logo; press and hold anywhere to talk.
 * Then the conversation takes over, and the logo comes back once it has been quiet for a while.
 */
@Composable
internal fun TalkPage(
    contact: Contact,
    st: AgentState,
    emotion: String,
    playing: Speaker.Playing?,
    listening: Boolean,
    heard: String?,
    level: Float,
    /** The phone's voice failed, so the watch is speaking itself. */
    ownVoice: Boolean,
    pictures: List<Shown>,
    onPressStart: () -> Unit,
    onPressEnd: () -> Unit,
    onTap: () -> Unit,
    /** Started with a side button, so there is no finger to lift. */
    byButton: Boolean = false,
    /** Talking is over, but the last words aren't in yet. */
    released: Boolean = false,
    /** Words come back while you talk. If not, it says that everything is recorded. */
    live: Boolean = true,
    /** How many messages to this agent wait for a signal. */
    unsent: Int = 0,
    /** Opens this chat on the phone. Null = no button for it. */
    onPhone: (() -> Unit)? = null,
    /** Whether the logo fills the screen, for what is drawn on top of it. */
    onFace: (Boolean) -> Unit = {},
    /** How long the answer on screen takes to read, null when there is none. */
    onAnswer: (Long?) -> Unit = {},
    /** The next words answer the message on screen, which came from outside this chat. */
    replying: Boolean = false,
    /** Turns [replying] on and off. Null when the message came from the agent on the computer: it hears everything anyway. */
    onReply: (() -> Unit)? = null,
    /** The button on an error. */
    onFix: Pair<String, () -> Unit>? = null,
    /** A page to fill in that came with the answer, and the pictures it may show. */
    fill: ScreenFill? = null,
    onFilled: (String) -> Unit = {},
    byId: Map<String, ImageBitmap> = emptyMap(),
    /** Ends what the agent is doing. Null when it can't be stopped. */
    onStop: (() -> Unit)? = null,
    /** Puts off the question on screen. */
    onLater: (() -> Unit)? = null,
    /** Covered by the resting screen, so nothing may move. */
    still: Boolean = false,
) {
    val brand = Brands.of(contact.kind, contact.name)
    val accent = Color(brand.accent)

    // Your words stay up from the first one heard until the answer comes.
    var said by remember { mutableStateOf("") }
    if (listening && heard == null && said.isNotEmpty() && !st.thinking) said = ""
    if (listening && !heard.isNullOrBlank() && heard != said) said = heard
    // spoken through the system's own voice screen: the words only arrive with the message
    if (st.thinking && said.isEmpty() && st.status?.startsWith("“") == true) said = st.status.trim('“', '”')
    LaunchedEffect(st.thinking, listening) {
        if (!st.thinking && !listening) {
            delay(600)
            said = ""
        }
    }

    // A new answer (or a problem) shows while it's spoken and long enough to read, then the logo returns.
    val answer: Any? = if (st.thinking) null else st.last ?: st.status
    // What is said out loud comes first, in large type. "More" opens all of it.
    val rest = remember(st.last, fill == null) { if (fill == null) st.last else st.last?.withoutScreen }
    val more = remember(rest) { rest?.let { it.problem == null && (it.hasCards || it.others.isNotEmpty()) } == true }
    val onButton = LocalOnButton.current
    val choices = remember(st.last) { st.last?.choices.orEmpty() }
    var open by remember(answer) { mutableStateOf(false) }
    var filling by remember(answer) { mutableStateOf(false) }
    val viewer = remember(answer) { ViewerState() }
    val spoken = if (st.thinking) "" else st.last?.let { it.spoken.ifBlank { it.summary } } ?: st.status.orEmpty()
    val text = if (open) rest?.text?.ifBlank { null } ?: spoken else spoken
    // A tap brings the answer back, also one that has nothing to say out loud.
    var taps by remember { mutableIntStateOf(0) }
    var viewing by remember { mutableStateOf(false) }
    var height by remember { mutableIntStateOf(0) }
    val tap: () -> Unit = {
        val picture = if (height > 0) (viewer.scroll.value + height / 2) / height else 0
        when {
            // talking with a side button: a tap sends, whatever is on screen
            listening -> onTap()
            // next to a button, not on it
            filling -> {}
            // a picture comes closer, and goes back
            viewing && viewer.zoomed != null -> viewer.look(null)
            viewing && picture < pictures.size -> {
                // One sound at a time.
                if (playing != null && pictures[picture].film != null) onTap()
                viewer.look(picture)
            }
            // back to the short answer
            viewing && open && pictures.isEmpty() -> {
                open = false
            }
            else -> {
                if (playing == null) taps++
                onTap()
            }
        }
    }
    // A picture comes a moment after its message.
    val now = Triple(answer to st.opened, pictures.size, taps)
    // A message that was just opened shows right away, also when it has nothing to say out loud.
    var seen by remember { mutableStateOf<Triple<Any?, Int, Int>?>(now.takeIf { st.opened == null || SystemClock.elapsedRealtime() - st.opened > JUST_OPENED_MS }) }
    var showing by remember { mutableStateOf(false) }
    val moved by remember(viewer) { derivedStateOf { Triple(viewer.scroll.value / 40, viewer.zoomed, viewer.zoom) } }
    // A film runs, or a page is being filled in.
    val watching = filling || viewer.zoomed?.let { pictures.getOrNull(it)?.film } != null
    // Still scrolling or looking closer means still reading.
    LaunchedEffect(now, playing != null || watching, open, moved) {
        if (answer == null) {
            showing = false
            seen = null
            return@LaunchedEffect
        }
        if (playing != null || now != seen) {
            // brought back by a tap: short again
            if (!showing) open = false
            showing = true
        }
        seen = now
        if (playing == null && !watching && showing) {
            delay(if (st.last != null) readingTimeMs(text).coerceAtLeast(QUIET_MS) + pictures.size * 5_000L else readingTimeMs(text))
            showing = false
        }
    }

    // In the middle of a conversation the big logo stays away, also when you press again.
    var chatting by remember { mutableStateOf(false) }
    val stage = when {
        listening -> if (!heard.isNullOrBlank()) Stage.YOU else if (chatting) Stage.WAIT else Stage.LOGO
        st.thinking -> if (said.isEmpty()) Stage.WAIT else Stage.YOU
        showing && text.isNotEmpty() -> Stage.REPLY
        else -> Stage.LOGO
    }

    LaunchedEffect(stage, listening) { if (stage != Stage.LOGO) chatting = true else if (!listening) chatting = false }
    LaunchedEffect(stage == Stage.LOGO) { onFace(stage == Stage.LOGO) }
    val ink = faceInk(brand)
    val toRead = (readingTimeMs(text) + pictures.size * 5_000L).takeIf { stage == Stage.REPLY }
    LaunchedEffect(toRead) { onAnswer(toRead) }
    val letGo = when {
        released -> if (live) "Sending…" else "Weak signal, sending…"
        replying -> "Replying. Let go to send"
        !live -> if (byButton) "Recording. Press to send" else "Recording. Let go to send"
        byButton -> "Press again to send"
        else -> "Let go to send"
    }

    val problem = st.last?.problem
    val body = st.last.takeIf { stage == Stage.REPLY && (open || pictures.isNotEmpty()) }
    viewing = body != null
    // What the person can do right under the answer.
    val asks = choices.isNotEmpty() || fill != null
    // Quick answers need no button to stop them.
    val stoppable by produceState(false, st.asked, st.thinking, onStop != null) {
        value = st.thinking && onStop != null && st.progress != null
        if (st.thinking && onStop != null) {
            delay((STOP_AFTER_MS - (SystemClock.elapsedRealtime() - (st.asked ?: 0))).coerceAtLeast(0))
            value = true
        }
    }
    val canStop = stoppable && !listening && !still
    val bar = remember { mutableStateOf<ScrollState?>(null) }

    BoxWithConstraints(
        Modifier.fillMaxSize().onSizeChanged { height = it.height }.holdToTalk(onPressStart, onPressEnd, tap).semantics(mergeDescendants = false) {
            contentDescription = "${contact.name}. Press and hold to talk"
            onClick("Play the last answer") { tap(); true }
            // screen readers can't hold: one long press starts, the next one sends
            onLongClick(if (listening) "Send" else "Talk") { if (listening) onPressEnd() else onPressStart(); true }
        },
    ) {
        val d = maxHeight
        AnimatedVisibility(
            stage == Stage.LOGO, enter = fadeIn(tween(320)) + scaleIn(tween(320), initialScale = 0.7f), exit = fadeOut(tween(260)) + scaleOut(tween(260), targetScale = 0.6f),
        ) { LogoFace(brand, d) }
        if (listening) LevelRing(level, if (stage == Stage.LOGO) ink else accent)
        AnimatedContent(
            stage, label = "stage",
            transitionSpec = {
                (fadeIn(tween(260, 90)) + scaleIn(tween(320), initialScale = 0.8f)) togetherWith (fadeOut(tween(180)) + scaleOut(tween(260), targetScale = 0.7f))
            },
            modifier = Modifier.fillMaxWidth().height(d * 0.8f).align(Alignment.TopCenter),
        ) { s ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when (s) {
                    Stage.LOGO -> {} // fills the screen, below this
                    Stage.WAIT -> if (!still) AiBadge(brand, emotion, Modifier.padding(top = d * 0.08f, bottom = if (canStop) d * 0.14f else 0.dp).size(d * (if (canStop) 0.44f else 0.6f)))
                    Stage.YOU -> Box(Modifier.fillMaxSize().padding(bottom = if (canStop) d * 0.2f else 0.dp), contentAlignment = Alignment.Center) {
                        Words(AnnotatedString(said), if (listening) Color.White else Color.White.copy(alpha = 0.6f), d, follow = 1f, small = canStop, bar = bar)
                    }
                    Stage.REPLY -> if (problem != null) ErrorWords(spoken, if (onFix != null && (problem.url != null || problem.fix == Fixes.AGENT)) emptyList() else problem.stepsBeside(onFix != null), d, button = onFix != null, bar = bar) else {
                        val n = st.last?.segments?.size ?: 0
                        val at = playing?.takeIf { n > 1 }?.let { it.segment.toFloat() / (n - 1) }
                        Box(Modifier.fillMaxSize().padding(bottom = if (asks) d * 0.25f else if (more || onPhone != null || onReply != null) d * 0.045f else 0.dp), contentAlignment = Alignment.Center) {
                            st.last?.via?.let { Box(Modifier.align(Alignment.TopCenter).padding(top = d * 0.1f).widthIn(max = d * 0.5f)) { Footer(it.replaceFirstChar(Char::uppercase), accent, d) } }
                            Words(AnnotatedString(spoken), Color.White, d, follow = at?.coerceIn(0f, 1f), small = asks, bar = bar)
                        }
                    }
                }
            }
        }
        bar.value?.let { PositionIndicator(it) }
        if (stage == Stage.REPLY && body == null && asks && onButton != null) {
            val under = Modifier.align(Alignment.BottomCenter).padding(bottom = d * 0.225f)
            // The page has room for what the agent asks, so it comes first.
            if (fill != null) Choices(listOf(AnswerButton.Reply(fill.screen.title ?: "Open")), accent, d, under, "Open") { filling = true }
            else Choices(choices, accent, d, under) { onButton(it) }
        }
        if (canStop) {
            st.progress?.let { ProgressRing(it.done.toFloat() / it.total, accent) }
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = d * 0.035f)) { ActionPill("Stop", d, PillGray, Color.White) { onStop?.invoke() } }
        }
        if (stage == Stage.REPLY && problem != null) {
            if (onFix != null) FixButton(onFix.first, d, Modifier.align(Alignment.BottomCenter), onFix.second)
            return@BoxWithConstraints
        }
        val showMore = more && !open
        val actions = stage == Stage.REPLY && body == null && st.last != null && (showMore || onPhone != null || onReply != null) && !(playing != null && ownVoice)
        if (actions) {
            ReplyActions(accent, d, Modifier.align(Alignment.BottomCenter), onMore = if (showMore) ({ open = true }) else null, onPhone = onPhone, onReply = onReply.takeIf { onLater == null }, onLater = onLater, replying = replying)
        } else Box(Modifier.align(Alignment.BottomCenter).padding(bottom = if (canStop) d * 0.175f else 0.dp).lineAtBottom(d), contentAlignment = Alignment.Center) {
            when {
                stage == Stage.LOGO -> if (listening) FaceLine(letGo, ink, d) else CalmLine(contact, unsent, ink, d)
                listening -> Footer(letGo, accent, d)
                st.thinking -> if (!still) Row(verticalAlignment = Alignment.CenterVertically) {
                    if (stage == Stage.YOU) AiBadge(brand, "thinking", Modifier.size(d * 0.12f))
                    Footer(waitingLine(st), Muted, d)
                }
                playing != null && ownVoice -> Footer("Watch's own voice", Color(0xFFF6AD55), d)
                else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Mic(accent, d * 0.062f)
                    Footer("Press and hold to talk", Muted, d)
                }
            }
        }
        AnimatedVisibility(body != null, enter = fadeIn(tween(300)), exit = fadeOut(tween(260))) {
            rest?.let { Viewer(viewer, pictures, it, accent, d, onPhone, onBack = if (open) ({ open = false }) else null) }
        }
        AnimatedVisibility(filling && fill != null && stage == Stage.REPLY, enter = fadeIn(tween(240)) + scaleIn(tween(240), initialScale = 0.85f), exit = fadeOut(tween(200))) {
            fill?.let { ScreenPage(it, byId, accent, d, onSend = onFilled, onBack = { filling = false }) }
        }
    }
}

/** What [TalkPage] looks like at the start, and nothing else, so that it's quick to draw while the pages turn fast. */
@Composable
internal fun PassingPage(contact: Contact, unsent: Int) {
    val brand = Brands.of(contact.kind, contact.name)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val d = maxHeight
        LogoFace(brand, d)
        Box(Modifier.align(Alignment.BottomCenter).lineAtBottom(d), contentAlignment = Alignment.Center) { CalmLine(contact, unsent, faceInk(brand), d) }
    }
}

private fun Modifier.lineAtBottom(d: Dp) = padding(bottom = d * 0.075f).height(d * 0.12f)

@Composable
private fun CalmLine(contact: Contact, unsent: Int, ink: Color, d: Dp) =
    if (unsent > 0) WaitingToSend(unsent, d) else FaceLine("Hold to talk to ${contact.name}", ink, d)

/** What was said without a connection. Looks like "Claude replied" at the top, but it's on its way out. */
@Composable
internal fun WaitingToSend(count: Int, d: Dp) {
    fun size(part: Float) = d * part
    Row(
        Modifier.clip(CircleShape).background(Color(0xF0222A35)).padding(start = size(0.02f), end = size(0.045f), top = size(0.016f), bottom = size(0.016f)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(size(0.022f)),
    ) {
        Box(Modifier.size(size(0.08f)).clip(CircleShape).background(Color(0xFFF6AD55)), contentAlignment = Alignment.Center) {
            Text(if (count > 9) "9+" else "$count", color = Color.Black, fontSize = with(LocalDensity.current) { size(0.05f).toSp() }, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Text("Waiting to send", color = Color.White, fontSize = with(LocalDensity.current) { size(0.053f).toSp() }, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** An answer stays at least this long, so a conversation isn't cut up by the logo. */
private const val QUIET_MS = 30_000L

private fun readingTimeMs(text: String) = (4_000L + text.length * 60L).coerceAtMost(90_000L)

/**
 * What it is doing, and after a while for how long.
 * Sized from the screen, because the round edge leaves this line no room to grow.
 */
@Composable
private fun waitingLine(st: AgentState): String {
    val what = st.progress?.let { "Step ${(it.done + 1).coerceAtMost(it.total)} of ${it.total}" } ?: st.status?.takeIf { !it.startsWith("“") } ?: "Sending…"
    val asked = st.asked ?: return what
    val waited by produceState(SystemClock.elapsedRealtime() - asked, asked) {
        while (true) {
            delay(1_000)
            value = SystemClock.elapsedRealtime() - asked
        }
    }
    return withWait(what, waited)
}

@Composable
private fun Footer(text: String, color: Color, d: Dp) {
    Text(text, color = color, fontSize = with(LocalDensity.current) { (d * 0.053f).toSp() }, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** The line on top of the logo. The longer it is, the smaller, so the round edge never cuts it. */
@Composable
private fun FaceLine(text: String, color: Color, d: Dp) {
    val size = (1.16f / text.length).coerceIn(0.043f, 0.056f)
    Text(
        text, color = color, fontSize = with(LocalDensity.current) { (d * size).toSp() }, fontWeight = FontWeight.SemiBold,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = d * 0.62f),
    )
}

/** Big when short, smaller when long, scrolls when it doesn't fit. [follow] = how far through to keep in view, [small] = shares the screen with buttons. */
@Composable
internal fun Words(text: AnnotatedString, color: Color, d: Dp, follow: Float?, small: Boolean = false, bar: MutableState<ScrollState?>) {
    val scroll = rememberScrollState()
    ShowBar(scroll, bar)
    LaunchedEffect(text, follow, scroll.maxValue) {
        if (follow != null && scroll.maxValue in 1 until Int.MAX_VALUE) scroll.animateScrollTo((scroll.maxValue * follow).toInt())
    }
    val size = when {
        text.length <= 36 -> 22
        text.length <= 80 && !small -> 18
        else -> 16
    }
    Column(
        Modifier.fillMaxWidth(0.76f).padding(top = d * 0.12f).verticalScroll(scroll, enabled = scroll.maxValue > 0), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Large letters make longer lines, and the round edge would cut the first one.
        Text(text, modifier = Modifier.padding(top = if (LocalDensity.current.fontScale > 1.1f) d * 0.05f else 0.dp), color = color, fontSize = size.sp, lineHeight = (size * 1.28f).sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    }
}

/** Hands [scroll] to the page, which draws its scroll bar along the edge of the whole screen. */
@Composable
internal fun ShowBar(scroll: ScrollState, bar: MutableState<ScrollState?>) = DisposableEffect(scroll) {
    bar.value = scroll
    // The next words may be here already.
    onDispose { if (bar.value === scroll) bar.value = null }
}

/** How far the agent's own plan is, around the edge of the screen. */
@Composable
private fun ProgressRing(part: Float, accent: Color) {
    val p by animateFloatAsState(part.coerceIn(0f, 1f), tween(500), label = "progress")
    Canvas(Modifier.fillMaxSize().semantics { contentDescription = "${(part * 100).toInt()} percent done" }) {
        val w = 5.dp.toPx()
        val at = Offset(w, w)
        val box = Size(size.width - 2 * w, size.height - 2 * w)
        drawArc(PillGray, 0f, 360f, false, at, box, style = Stroke(w))
        if (p > 0f) drawArc(accent, -90f, 360f * p, false, at, box, style = Stroke(w, cap = StrokeCap.Round))
    }
}

/** Your voice level around the edge of the screen. */
@Composable
private fun LevelRing(level: Float, accent: Color) {
    val l by animateFloatAsState(level.coerceIn(0f, 1f), tween(90), label = "level")
    Canvas(Modifier.fillMaxSize()) {
        val w = (3f + 5f * l).dp.toPx()
        drawCircle(accent.copy(alpha = 0.45f + 0.5f * l), radius = (size.minDimension - w) / 2, style = Stroke(w))
    }
}

@Composable
internal fun Mic(color: Color, size: Dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val line = w * 0.1f
        drawRoundRect(color, Offset(w * 0.33f, 0f), Size(w * 0.34f, w * 0.58f), CornerRadius(w * 0.17f))
        drawArc(color, 0f, 180f, false, Offset(w * 0.18f, w * 0.14f), Size(w * 0.64f, w * 0.62f), style = Stroke(line, cap = StrokeCap.Round))
        drawLine(color, Offset(w * 0.5f, w * 0.78f), Offset(w * 0.5f, w * 0.94f), line, StrokeCap.Round)
    }
}

private const val HOLD_MS = 180L

/** So long without an answer, and the person may want to stop it. */
private const val STOP_AFTER_MS = 6_000L

private const val JUST_OPENED_MS = 3_000L

/** How much longer a finger that is already moving gets to become a drag. */
private const val SLOW_DRAG_MS = 250L

/** A finger that went this far isn't resting. Less than any touch slop, which differs by where you ask. */
private val MOVING = 2.dp

/**
 * Hold = talk until released, quick tap = [onTap]. Moving before the hold starts
 * is a swipe or a drag along a side, so it's left alone; once talking, movement is ignored.
 */
@Composable
private fun Modifier.holdToTalk(onStart: () -> Unit, onEnd: () -> Unit, onTap: () -> Unit): Modifier {
    val start by rememberUpdatedState(onStart)
    val end by rememberUpdatedState(onEnd)
    val tap by rememberUpdatedState(onTap)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // a button under the finger
            if (down.isConsumed) return@awaitEachGesture
            var at = down.position
            var up = false
            // Until the finger lifts, or something else takes the touch.
            suspend fun AwaitPointerEventScope.over() {
                while (true) {
                    val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    if (c == null || c.isConsumed) return
                    if (!c.pressed) {
                        up = true
                        return
                    }
                    at = c.position
                    // Main runs from the inside out, so a pager or a scroll shows only now.
                    if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) return
                }
            }
            var over = withTimeoutOrNull(HOLD_MS) { over() } != null
            // Drags along the sides often start slowly: don't take one for a hold.
            if (!over && (at - down.position).getDistance() > MOVING.toPx()) {
                over = withTimeoutOrNull(SLOW_DRAG_MS) { over() } != null
            }
            if (over) {
                if (up) tap()
                return@awaitEachGesture
            }
            start()
            try {
                do {
                    val e = awaitPointerEvent()
                    e.changes.forEach { it.consume() }
                } while (e.changes.any { it.pressed })
            } finally {
                end()
            }
        }
    }
}
