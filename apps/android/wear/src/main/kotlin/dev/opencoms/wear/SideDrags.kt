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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.AiBrand
import kotlin.math.abs
import kotlin.math.roundToInt

/** The watch's media volume, which is what replies play at. */
internal class Volume(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val min = audio.getStreamMinVolume(AudioManager.STREAM_MUSIC)
    private val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(min + 1)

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
 * Dragging up or down along a side of the screen. [onDrag] gets the way moved up
 * since the last call, as a part of the screen's height.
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
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val side = when {
                down.position.x < size.width * SIDE -> Side.LEFT
                down.position.x > size.width * (1 - SIDE) -> Side.RIGHT
                else -> return@awaitEachGesture
            }
            // Initial = before the page sees it, Main = after the page had its chance.
            val pass = if (side == Side.LEFT) PointerEventPass.Initial else PointerEventPass.Main
            // Nothing competes on the left, so a small move is enough there.
            val slop = if (side == Side.LEFT) minOf(LEFT_SLOP.toPx(), viewConfiguration.touchSlop) else viewConfiguration.touchSlop
            var y = down.position.y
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
                        val moved = c.position - down.position
                        val sideways = abs(moved.x) >= abs(moved.y)
                        if (sideways && abs(moved.x) > slop) break
                        if (sideways || abs(moved.y) <= slop) continue
                        dragging = true
                        y = c.position.y
                        start(side)
                    }
                    c.consume()
                    drag(side, (y - c.position.y) / size.height)
                    y = c.position.y
                }
            } finally {
                if (dragging) end(side)
            }
        }
    }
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

/** Shown once: what dragging along each side does. Touches go through it. */
@Composable
internal fun SideHint(brand: AiBrand) {
    val nudge by rememberInfiniteTransition(label = "hint").animateFloat(
        -1f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "nudge",
    )
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.82f))
            .semantics { contentDescription = "Drag on the left for volume, on the right for your AIs" },
    ) {
        val d = maxHeight
        Hint("Volume", nudge, d, Modifier.align(Alignment.CenterStart).padding(start = d * 0.1f)) { SpeakerIcon(1f, d * 0.14f) }
        Hint("AIs", -nudge, d, Modifier.align(Alignment.CenterEnd).padding(end = d * 0.1f)) { AiBadge(brand, "idle", Modifier.size(d * 0.2f)) }
    }
}

@Composable
private fun Hint(label: String, nudge: Float, d: Dp, modifier: Modifier, icon: @Composable () -> Unit) {
    Column(modifier.size(d * 0.32f, d * 0.6f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceEvenly) {
        Chevron(up = true, d * 0.08f)
        Box(Modifier.size(d * 0.2f).offset(y = d * 0.02f * nudge), contentAlignment = Alignment.Center) { icon() }
        Text(label, color = Color.White, fontSize = 14.sp, maxLines = 1)
        Chevron(up = false, d * 0.08f)
    }
}

@Composable
private fun Chevron(up: Boolean, size: Dp) {
    Canvas(Modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val (edge, tip) = if (up) 16f to 8f else 8f to 16f
        val p = Path().apply { moveTo(4f * u, edge * u); lineTo(12f * u, tip * u); lineTo(20f * u, edge * u) }
        drawPath(p, Color.White, style = Stroke(3f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Whether [SideHint] was seen. A touch in its first moments doesn't count: nobody can have read it yet. */
internal class HintMemory(context: Context) {
    private val prefs = context.getSharedPreferences("opencoms_watch", Context.MODE_PRIVATE)
    val needed: Boolean get() = !prefs.getBoolean(KEY, false)

    fun dismissed(shownAt: Long) {
        if (SystemClock.uptimeMillis() - shownAt >= READ_MS) prefs.edit().putBoolean(KEY, true).apply()
    }

    companion object {
        const val KEY = "side_hint_seen"
        const val READ_MS = 1_500L
    }
}
