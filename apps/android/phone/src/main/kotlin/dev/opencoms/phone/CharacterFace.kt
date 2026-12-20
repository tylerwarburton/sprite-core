package dev.opencoms.phone

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import dev.opencoms.protocol.Character
import dev.opencoms.protocol.SpriteSheet
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Procedural animated face for a character, one look per core emotion.
 * Stand-in until W5 sprite sheets land; same emotion names (SPEC §5).
 * Kept identical in phone and wear modules.
 */
@Composable
fun CharacterFace(character: Character, emotion: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val sheet = remember(character.id) { CharacterAssets.sheet(context, character)?.asImageBitmap() }
    val sprites = character.sprites
    if (sheet != null && sprites != null) {
        SpriteFace(sheet, sprites, emotion, modifier)
    } else {
        ProceduralFace(character, emotion, modifier)
    }
}

/** Plays one row of the character's sprite sheet (SPEC §5). Non-looping states hold the last frame. */
@Composable
private fun SpriteFace(sheet: ImageBitmap, s: SpriteSheet, emotion: String, modifier: Modifier) {
    val st = s.states[emotion] ?: s.states["idle"]
    val frame by produceState(0, emotion) {
        var i = 0
        val fps = (st?.fps ?: s.fps).coerceIn(1, 30)
        while (true) {
            value = i++
            delay(1000L / fps)
        }
    }
    Canvas(modifier) {
        if (st == null) return@Canvas
        val ix = if (st.loop) frame % st.frames else min(frame, st.frames - 1)
        val d = min(size.width, size.height).toInt()
        drawImage(
            image = sheet,
            srcOffset = IntOffset(ix * s.frameW, st.row * s.frameH),
            srcSize = IntSize(s.frameW, s.frameH),
            dstOffset = IntOffset(((size.width - d) / 2).toInt(), ((size.height - d) / 2).toInt()),
            dstSize = IntSize(d, d),
            filterQuality = FilterQuality.Medium,
        )
    }
}

@Composable
private fun ProceduralFace(character: Character, emotion: String, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "face")
    val blink by t.animateFloat(
        initialValue = 1f, targetValue = 1f,
        animationSpec = infiniteRepeatable(keyframes {
            durationMillis = 3600
            1f at 0; 1f at 3300; 0.1f at 3420; 1f at 3560
        }),
        label = "blink",
    )
    val bob by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Reverse), label = "bob")
    val talk by t.animateFloat(0f, 1f, infiniteRepeatable(tween(140, easing = LinearEasing), RepeatMode.Reverse), label = "talk")
    val spin by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "spin")
    val pulse by t.animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "pulse")

    val accent = Color(character.accent)
    Canvas(modifier) {
        val s = min(size.width, size.height)
        val cx = size.width / 2
        val bobY = if (emotion == "idle" || emotion == "happy") (bob - 0.5f) * s * 0.03f else 0f
        val cy = size.height / 2 + bobY
        val r = s * 0.40f

        if (emotion == "listening") {
            drawCircle(accent.copy(alpha = (1f - pulse) * 0.6f), radius = r * (1.05f + pulse * 0.2f), center = Offset(cx, cy), style = Stroke(s * 0.02f))
        }
        drawBody(character.face, accent, cx, cy, r)

        val dark = Color(0xFF0E1116)
        val eyeY = cy - r * 0.12f
        val eyeDx = r * 0.36f
        val eyeW = r * 0.22f
        var eyeH = r * 0.30f * blink
        var lookX = 0f
        var lookY = 0f
        when (emotion) {
            "thinking" -> { lookX = eyeW * 0.25f; lookY = -eyeH * 0.25f }
            "surprised" -> eyeH = r * 0.38f * blink
            "focused" -> eyeH = r * 0.14f * blink
        }
        for (sx in listOf(-1f, 1f)) {
            val ex = cx + sx * eyeDx
            if (emotion == "happy") {
                drawArc(dark, 200f, 140f, false, Offset(ex - eyeW, eyeY - eyeW * 0.6f), Size(eyeW * 2, eyeW * 1.6f), style = Stroke(r * 0.09f, cap = StrokeCap.Round))
            } else {
                drawOval(Color.White, Offset(ex - eyeW / 2, eyeY - eyeH / 2), Size(eyeW, eyeH.coerceAtLeast(1f)))
                val pr = min(eyeW, eyeH) * 0.32f
                drawCircle(dark, pr, Offset(ex + lookX, eyeY + lookY))
            }
            if (emotion == "sad") {
                drawLine(dark, Offset(ex - sx * eyeW * 0.7f, eyeY - eyeH * 0.9f), Offset(ex + sx * eyeW * 0.6f, eyeY - eyeH * 0.6f), r * 0.06f, StrokeCap.Round)
            }
            if (emotion == "focused") {
                drawLine(dark, Offset(ex - eyeW * 0.7f, eyeY - eyeH * 1.6f), Offset(ex + eyeW * 0.7f, eyeY - eyeH * 1.6f + sx * r * 0.04f), r * 0.06f, StrokeCap.Round)
            }
        }

        val my = cy + r * 0.38f
        val mw = r * 0.42f
        val stroke = Stroke(r * 0.08f, cap = StrokeCap.Round)
        when (emotion) {
            "talking" -> {
                val open = r * (0.06f + 0.18f * talk)
                drawRoundRect(dark, Offset(cx - mw * 0.45f, my - open / 2), Size(mw * 0.9f, open), CornerRadius(open / 2))
            }
            "happy" -> drawArc(dark, 10f, 160f, true, Offset(cx - mw * 0.6f, my - mw * 0.5f), Size(mw * 1.2f, mw * 0.9f))
            "sad" -> drawArc(dark, 200f, 140f, false, Offset(cx - mw * 0.5f, my - mw * 0.05f), Size(mw, mw * 0.6f), style = stroke)
            "surprised" -> drawOval(dark, Offset(cx - mw * 0.2f, my - mw * 0.25f), Size(mw * 0.4f, mw * 0.5f))
            "thinking" -> drawLine(dark, Offset(cx - mw * 0.3f, my + r * 0.02f), Offset(cx + mw * 0.35f, my - r * 0.04f), stroke.width, StrokeCap.Round)
            "focused" -> drawLine(dark, Offset(cx - mw * 0.35f, my), Offset(cx + mw * 0.35f, my), stroke.width, StrokeCap.Round)
            "listening" -> drawOval(dark, Offset(cx - mw * 0.15f, my - mw * 0.12f), Size(mw * 0.3f, mw * 0.24f))
            else -> drawArc(dark, 20f, 140f, false, Offset(cx - mw * 0.5f, my - mw * 0.45f), Size(mw, mw * 0.6f), style = stroke)
        }

        if (emotion == "thinking") {
            for (i in 0 until 3) {
                val a = (spin + i / 3f) * 2 * PI
                val ox = cx + r * 0.95f + cos(a).toFloat() * r * 0.12f
                val oy = cy - r * 0.95f + sin(a).toFloat() * r * 0.12f
                drawCircle(accent.copy(alpha = 0.5f + 0.5f * i / 2f), r * 0.07f, Offset(ox, oy))
            }
        }
    }
}

private fun DrawScope.drawBody(style: Int, accent: Color, cx: Float, cy: Float, r: Float) {
    when (style) {
        1 -> drawRoundRect(accent, Offset(cx - r, cy - r), Size(2 * r, 2 * r), CornerRadius(r * 0.35f))
        2 -> drawRoundRect(accent, Offset(cx - r * 0.85f, cy - r * 1.05f), Size(1.7f * r, 2.1f * r), CornerRadius(r * 0.8f))
        3 -> drawRoundRect(accent, Offset(cx - r * 1.1f, cy - r * 0.85f), Size(2.2f * r, 1.7f * r), CornerRadius(r * 0.7f))
        else -> drawCircle(accent, r, Offset(cx, cy))
    }
    // antenna, gives every character a bit of "device" personality
    val p = Path().apply {
        moveTo(cx, cy - r * 0.98f)
        lineTo(cx, cy - r * 1.22f)
    }
    drawPath(p, accent, style = Stroke(r * 0.06f, cap = StrokeCap.Round))
    drawCircle(accent, r * 0.09f, Offset(cx, cy - r * 1.25f))
}
