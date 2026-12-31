package dev.opencoms.wear

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.opencoms.protocol.AiBrand
import dev.opencoms.ui.AiBadge
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** The watch's media volume, which is what replies play at. */
internal class Volume(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val min = audio.getStreamMinVolume(AudioManager.STREAM_MUSIC)
    private val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(min + 1)

    val steps: Int get() = max - min

    /** 0 = lowest, 1 = loudest. */
    val level: Float get() = ((audio.getStreamVolume(AudioManager.STREAM_MUSIC) - min).toFloat() / (max - min)).coerceIn(0f, 1f)

    /** Goes to the nearest step. True when that changed the volume. */
    fun set(level: Float): Boolean {
        val step = min + (level.coerceIn(0f, 1f) * (max - min)).roundToInt()
        if (step == audio.getStreamVolume(AudioManager.STREAM_MUSIC)) return false
        return runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0) }.isSuccess
    }
}

internal enum class Side { LEFT, RIGHT }

/** How much of the screen's width belongs to each side. The middle stays free for scrolling. */
private const val SIDE = 0.35f

private val LEFT_SLOP = 8.dp

/**
 * Dragging up or down along a side of the screen, straight or around the rim. [onDrag] gets the way moved clockwise
 * (up on the left, down on the right) since the last call, as a part of the screen's height.
 *
 * The left side always wins. On the right, text that can scroll goes first.
 * Sideways swipes are left to the pager, and nothing here happens while [talking].
 */
@Composable
internal fun Modifier.sideDrags(
    talking: () -> Boolean,
    onStart: (Side) -> Unit,
    onDrag: (Side, Float) -> Unit,
    onEnd: (Side) -> Unit,
): Modifier {
    val isTalking by rememberUpdatedState(talking)
    val start by rememberUpdatedState(onStart)
    val drag by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onEnd)
    val round = LocalConfiguration.current.isScreenRound
    return pointerInput(round) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val side = sideAt(down.position.x, size.width) ?: return@awaitEachGesture
            // Initial = before the page sees it, Main = after the page had its chance.
            val pass = if (side == Side.LEFT) PointerEventPass.Initial else PointerEventPass.Main
            // Nothing competes on the left, so a small move is enough there.
            val slop = if (side == Side.LEFT) minOf(LEFT_SLOP.toPx(), viewConfiguration.touchSlop) else viewConfiguration.touchSlop
            // Near the rim of a round screen the finger follows the edge, elsewhere it goes straight up or down.
            val rim = round && (down.position - middle()).getDistance() > size.width / 2f * RIM
            var last = down.position
            var dragging = false
            try {
                while (true) {
                    val c = awaitPointerEvent(pass).changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) {
                        if (dragging) c.consume()
                        break
                    }
                    if (!dragging) {
                        // a button takes only the touch itself, a scroll takes the movement
                        if (isTalking() || c.isConsumed && c.position != down.position) break
                        val along = abs(wayRound(side, rim, down.position, c.position))
                        val across = if (rim) abs((c.position - middle()).getDistance() - (down.position - middle()).getDistance())
                        else abs(c.position.x - down.position.x)
                        if (across >= along && across > slop) break
                        if (across >= along || along <= slop) continue
                        dragging = true
                        last = c.position
                        start(side)
                    }
                    c.consume()
                    drag(side, wayRound(side, rim, last, c.position) / size.height)
                    last = c.position
                }
            } finally {
                if (dragging) end(side)
            }
        }
    }
}

private fun AwaitPointerEventScope.middle() = Offset(size.width / 2f, size.height / 2f)

/** How far clockwise the finger went, in pixels: along the rim when [rim], else straight up on the left and down on the right. */
private fun AwaitPointerEventScope.wayRound(side: Side, rim: Boolean, from: Offset, to: Offset): Float {
    val a = from - middle()
    val b = to - middle()
    val r = size.width / 2f
    // Too close to the middle a small move is a big turn.
    if (!rim || minOf(a.getDistance(), b.getDistance()) < r * 0.4f) return if (side == Side.LEFT) from.y - to.y else to.y - from.y
    // Between the two directions, so it never jumps when crossing the left end of the circle.
    return atan2(a.x * b.y - a.y * b.x, a.x * b.x + a.y * b.y) * r
}

/** How far out a touch has to start to follow the rim, as a part of the radius. */
private const val RIM = 0.7f

/**
 * Samsung's touch bezel takes over a finger that moves along the rim: the app sees
 * the touch cancelled and gets dial events instead. This remembers which side the
 * finger was on, so the rim keeps doing what that side does.
 */
internal class BezelTouch {
    private var side: Side? = null
    private var down = false
    private var last = 0L

    fun touched(side: Side?) {
        this.side = side
        down = true
    }

    fun lifted(cancelled: Boolean, now: Long) {
        down = false
        last = now
        if (!cancelled) side = null
    }

    /** True while the finger's own movement still arrives. */
    val touching: Boolean get() = down && side != null

    /** For a dial event: the side the finger is on, or null for a real dial. */
    fun side(now: Long): Side? {
        if (now - last > GAP_MS) side = null
        last = now
        return side
    }

    private companion object {
        /** A longer pause than this between dial events means the finger has left. */
        const val GAP_MS = 700L
    }
}

/** Watches touches for [bezel] without taking any. */
internal fun Modifier.watchBezel(bezel: BezelTouch): Modifier = pointerInput(bezel) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        bezel.touched(sideAt(down.position.x, size.width))
        var c = down
        while (c.pressed) c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
        // Nobody has seen the event before this, so one that is already consumed is a cancelled touch.
        bezel.lifted(cancelled = c.isConsumed, now = SystemClock.uptimeMillis())
    }
}

private fun sideAt(x: Float, width: Int): Side? = when {
    x < width * SIDE -> Side.LEFT
    x > width * (1 - SIDE) -> Side.RIGHT
    else -> null
}

/** The volume along the left edge, while it's being changed. */
@Composable
internal fun VolumeArc(level: Float) {
    BoxWithConstraints(Modifier.fillMaxSize().semantics { contentDescription = "Volume ${(level * 100).roundToInt()}%" }) {
        val d = maxHeight
        Canvas(Modifier.fillMaxSize()) {
            val w = 7.dp.toPx()
            val inset = w / 2 + 3.dp.toPx()
            val box = Size(size.width - 2 * inset, size.height - 2 * inset)
            val line = Stroke(w, cap = StrokeCap.Round)
            // Dark behind it, so it shows on a light logo too.
            drawArc(Color.Black.copy(alpha = 0.75f), 140f, 80f, false, Offset(inset, inset), box, style = Stroke(w + 6.dp.toPx(), cap = StrokeCap.Round))
            // bottom left, up along the edge
            drawArc(Color(0xFF39414E), 140f, 80f, false, Offset(inset, inset), box, style = line)
            if (level > 0f) drawArc(Color.White, 140f, 80f * level, false, Offset(inset, inset), box, style = line)
        }
        Box(
            Modifier.align(Alignment.CenterStart).padding(start = d * 0.075f).size(d * 0.14f).clip(CircleShape).background(Color.Black.copy(alpha = 0.7f)),
            contentAlignment = Alignment.Center,
        ) { SpeakerIcon(level, d * 0.085f) }
    }
}

@Composable
private fun SpeakerIcon(level: Float, size: Dp) {
    Canvas(Modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val line = Stroke(2.2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val cone = Path().apply {
            moveTo(3f * u, 9f * u)
            for ((x, y) in listOf(7f to 9f, 12f to 5f, 12f to 19f, 7f to 15f, 3f to 15f)) lineTo(x * u, y * u)
            close()
        }
        drawPath(cone, Color.White)
        fun wave(r: Float) = drawArc(Color.White, -45f, 90f, false, Offset((12f - r) * u, (12f - r) * u), Size(2 * r * u, 2 * r * u), style = line)
        if (level > 0f) wave(5f)
        if (level > 0.5f) wave(9f)
    }
}

/**
 * Shown once: what dragging along each side does. Touches go through it.
 * The arrows follow the rim on a round screen. [others] = the AIs you'd get to going down and up.
 */
@Composable
internal fun SideHint(brand: AiBrand, others: List<AiBrand>) {
    val round = LocalConfiguration.current.isScreenRound
    val finger by rememberInfiniteTransition(label = "hint").animateFloat(
        -1f, 1f, infiniteRepeatable(tween(1300), RepeatMode.Reverse), label = "finger",
    )
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.85f))
            .semantics { contentDescription = "Drag along the left edge for volume, along the right edge to switch agent" },
        contentAlignment = Alignment.Center,
    ) {
        val d = maxHeight
        Canvas(Modifier.fillMaxSize()) { for (side in Side.entries) edgeArrow(side, round, finger) }
        Box(Modifier.offset(x = -d * 0.24f)) { SpeakerIcon(1f, d * 0.16f) }
        others.take(2).forEachIndexed { i, b ->
            val y = if (i == 0) d * 0.18f else -d * 0.18f
            AiBadge(b, "idle", Modifier.offset(x = d * 0.2f, y = y).size(d * 0.14f).alpha(0.65f))
        }
        AiBadge(brand, "idle", Modifier.offset(x = d * 0.26f).size(d * 0.22f))
    }
}

/** A line along the edge with an arrow at both ends, and a dot that moves like the finger should. */
private fun DrawScope.edgeArrow(side: Side, round: Boolean, finger: Float) {
    val w = 3.dp.toPx()
    val head = 8.dp.toPx()
    val inset = 14.dp.toPx()
    val out = if (side == Side.LEFT) -1f else 1f
    // t = -1 at the bottom end, 1 at the top end
    fun at(t: Float): Offset {
        if (!round) return Offset(center.x + out * (size.width / 2 - inset), center.y - t * size.height * 0.28f)
        val r = size.minDimension / 2 - inset
        val a = t * EDGE_ARC
        return Offset(center.x + out * r * cos(a), center.y - r * sin(a))
    }
    val steps = 24
    val line = Path().apply {
        for (i in 0..steps) {
            val p = at(-1f + 2f * i / steps)
            if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
        }
        for (end in listOf(-1f, 1f)) {
            val tip = at(end)
            val back = at(end * 0.9f) - tip
            val dir = atan2(back.y, back.x)
            for (turn in listOf(-0.7f, 0.7f)) {
                moveTo(tip.x, tip.y)
                lineTo(tip.x + head * cos(dir + turn), tip.y + head * sin(dir + turn))
            }
        }
    }
    drawPath(line, Color.White, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    // Both go the same way round, like one dial.
    drawCircle(Color.White, 6.dp.toPx(), at(-out * finger * 0.7f))
}

/** Half of the arrow's length along the rim, in radians. */
private const val EDGE_ARC = 0.75f

/** Whether [SideHint] was seen. A touch in its first moments doesn't count: nobody can have read it yet. */
internal class HintMemory(context: Context) {
    private val prefs = context.getSharedPreferences("opencoms_watch", Context.MODE_PRIVATE)
    val needed: Boolean get() = !prefs.getBoolean(KEY, false)

    fun dismissed(shownAt: Long) {
        if (SystemClock.uptimeMillis() - shownAt >= READ_MS) prefs.edit().putBoolean(KEY, true).apply()
    }

    companion object {
        const val KEY = "rim_hint_seen"
        const val READ_MS = 1_500L
    }
}
