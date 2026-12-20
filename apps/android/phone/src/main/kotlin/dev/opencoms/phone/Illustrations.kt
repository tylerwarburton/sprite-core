package dev.opencoms.phone

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.min

/** Small looping drawings that show each setup step instead of explaining it. */
enum class Scene { TERMINAL, SIGN_IN, SCAN, KEY, PASTE, WATCH, DONE }

private val Line = Color(0xFF3A4250)
private val Screen = Color(0xFF0B0E13)

@Composable
fun Illustration(scene: Scene, accent: Color, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "ill")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "p")
    val blink by t.animateFloat(0f, 1f, infiniteRepeatable(tween(500, easing = LinearEasing), RepeatMode.Reverse), label = "b")
    Canvas(modifier) {
        when (scene) {
            Scene.TERMINAL -> terminal(p, blink, accent)
            Scene.SIGN_IN -> signIn(p, accent)
            Scene.SCAN -> scan(p, accent)
            Scene.KEY -> key(p, accent)
            Scene.PASTE -> paste(p, blink, accent)
            Scene.WATCH -> watch(p, accent)
            Scene.DONE -> done(p, accent)
        }
    }
}

private fun DrawScope.unit() = min(size.width / 1.6f, size.height)

private fun DrawScope.laptop(): Pair<Offset, Size> {
    val u = unit()
    val w = u * 1.3f
    val h = u * 0.78f
    val x = (size.width - w) / 2
    val y = (size.height - u) / 2 + u * 0.04f
    drawRoundRect(Line, Offset(x, y), Size(w, h), CornerRadius(u * 0.05f))
    drawRoundRect(Screen, Offset(x + u * 0.04f, y + u * 0.04f), Size(w - u * 0.08f, h - u * 0.08f), CornerRadius(u * 0.03f))
    drawRoundRect(Line, Offset(x - u * 0.12f, y + h), Size(w + u * 0.24f, u * 0.07f), CornerRadius(u * 0.035f))
    return Offset(x + u * 0.04f, y + u * 0.04f) to Size(w - u * 0.08f, h - u * 0.08f)
}

private fun DrawScope.terminal(p: Float, blink: Float, accent: Color) {
    val (o, s) = laptop()
    val u = unit()
    val lh = u * 0.09f
    // prompt line types out, then two output lines appear
    val typed = (p * 1.6f).coerceAtMost(1f)
    drawRoundRect(accent, Offset(o.x + u * 0.06f, o.y + u * 0.08f), Size(u * 0.05f, lh * 0.6f), CornerRadius(2f))
    val lineW = (s.width - u * 0.2f) * typed
    drawRoundRect(Color.White.copy(alpha = 0.85f), Offset(o.x + u * 0.14f, o.y + u * 0.08f), Size(lineW, lh * 0.6f), CornerRadius(3f))
    if (typed < 1f) {
        drawRect(Color.White.copy(alpha = blink), Offset(o.x + u * 0.15f + lineW, o.y + u * 0.07f), Size(u * 0.03f, lh * 0.8f))
    }
    if (p > 0.7f) drawRoundRect(accent.copy(alpha = 0.7f), Offset(o.x + u * 0.06f, o.y + u * 0.08f + lh * 1.6f), Size(s.width * 0.5f, lh * 0.5f), CornerRadius(3f))
    if (p > 0.85f) drawRoundRect(accent.copy(alpha = 0.5f), Offset(o.x + u * 0.06f, o.y + u * 0.08f + lh * 2.9f), Size(s.width * 0.35f, lh * 0.5f), CornerRadius(3f))
}

private fun DrawScope.signIn(p: Float, accent: Color) {
    val (o, s) = laptop()
    val u = unit()
    // browser bar
    drawRect(Line, o, Size(s.width, u * 0.08f))
    for (i in 0..2) drawCircle(Color(0xFF6B7280), u * 0.015f, Offset(o.x + u * (0.05f + i * 0.05f), o.y + u * 0.04f))
    val cx = o.x + s.width / 2
    val by = o.y + s.height * 0.62f
    // fields + button
    drawRoundRect(Color.White.copy(alpha = 0.2f), Offset(cx - s.width * 0.3f, o.y + s.height * 0.25f), Size(s.width * 0.6f, u * 0.07f), CornerRadius(4f))
    val pressed = p in 0.45f..0.55f
    drawRoundRect(accent.copy(alpha = if (pressed) 0.6f else 1f), Offset(cx - s.width * 0.22f, by - u * 0.05f), Size(s.width * 0.44f, u * 0.1f), CornerRadius(u * 0.05f))
    // check pops after the "click"
    if (p > 0.55f) {
        val k = ((p - 0.55f) / 0.15f).coerceAtMost(1f)
        val r = u * 0.13f * k
        val c = Offset(o.x + s.width * 0.82f, o.y + s.height * 0.3f)
        drawCircle(Color(0xFF68D391), r, c)
        checkMark(c, r * 0.6f, Color.White)
    }
    // cursor moving to the button
    val start = Offset(o.x + s.width * 0.9f, o.y + s.height * 0.95f)
    val end = Offset(cx + s.width * 0.05f, by)
    val m = (p / 0.45f).coerceAtMost(1f)
    val cur = Offset(start.x + (end.x - start.x) * m, start.y + (end.y - start.y) * m)
    val path = Path().apply {
        moveTo(cur.x, cur.y); lineTo(cur.x, cur.y + u * 0.12f); lineTo(cur.x + u * 0.035f, cur.y + u * 0.09f); lineTo(cur.x + u * 0.08f, cur.y + u * 0.09f); close()
    }
    drawPath(path, Color.White)
}

private fun DrawScope.phone(): Pair<Offset, Size> {
    val u = unit()
    val w = u * 0.55f
    val h = u * 0.98f
    val x = (size.width - w) / 2
    val y = (size.height - h) / 2
    drawRoundRect(Line, Offset(x, y), Size(w, h), CornerRadius(u * 0.08f))
    drawRoundRect(Screen, Offset(x + u * 0.03f, y + u * 0.05f), Size(w - u * 0.06f, h - u * 0.1f), CornerRadius(u * 0.05f))
    return Offset(x + u * 0.03f, y + u * 0.05f) to Size(w - u * 0.06f, h - u * 0.1f)
}

private fun DrawScope.scan(p: Float, accent: Color) {
    val (o, s) = phone()
    val u = unit()
    val q = s.width * 0.7f
    val qx = o.x + (s.width - q) / 2
    val qy = o.y + (s.height - q) / 2
    // QR-ish pattern
    val cells = 7
    val c = q / cells
    val pattern = listOf(0b1110111, 0b1010101, 0b1110111, 0b0001000, 0b1101011, 0b1010110, 0b1110101)
    for (r in 0 until cells) for (k in 0 until cells) {
        if ((pattern[r] shr (cells - 1 - k)) and 1 == 1) {
            drawRect(Color.White.copy(alpha = 0.85f), Offset(qx + k * c, qy + r * c), Size(c * 0.9f, c * 0.9f))
        }
    }
    // corner brackets
    val b = q * 0.18f
    val sw = u * 0.02f
    for ((ox, oy) in listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)) {
        val px = qx - c * 0.4f + ox * (q + c * 0.8f)
        val py = qy - c * 0.4f + oy * (q + c * 0.8f)
        val dx = if (ox == 0f) b else -b
        val dy = if (oy == 0f) b else -b
        drawLine(accent, Offset(px, py), Offset(px + dx, py), sw, StrokeCap.Round)
        drawLine(accent, Offset(px, py), Offset(px, py + dy), sw, StrokeCap.Round)
    }
    // moving scan line
    val ly = qy + q * (if (p < 0.5f) p * 2 else 2 - p * 2)
    drawLine(accent, Offset(qx - c * 0.3f, ly), Offset(qx + q + c * 0.3f, ly), u * 0.012f, StrokeCap.Round)
}

private fun DrawScope.key(p: Float, accent: Color) {
    val u = unit()
    val cx = size.width / 2
    val cy = size.height / 2
    val bob = (if (p < 0.5f) p else 1 - p) * u * 0.08f
    val r = u * 0.2f
    val head = Offset(cx - u * 0.3f, cy - bob)
    drawCircle(accent, r, head, style = Stroke(u * 0.07f))
    drawLine(accent, Offset(head.x + r, head.y), Offset(head.x + u * 0.75f, head.y), u * 0.07f, StrokeCap.Round)
    drawLine(accent, Offset(head.x + u * 0.55f, head.y), Offset(head.x + u * 0.55f, head.y + u * 0.14f), u * 0.07f, StrokeCap.Round)
    drawLine(accent, Offset(head.x + u * 0.7f, head.y), Offset(head.x + u * 0.7f, head.y + u * 0.1f), u * 0.07f, StrokeCap.Round)
    // sparkle
    val sp = (p * 3f) % 1f
    drawCircle(Color.White.copy(alpha = 1f - sp), u * 0.03f * (1 + sp), Offset(head.x - r * 0.3f, head.y - r * 0.3f))
}

private fun DrawScope.paste(p: Float, blink: Float, accent: Color) {
    val u = unit()
    val w = u * 1.3f
    val h = u * 0.22f
    val x = (size.width - w) / 2
    val y = (size.height - h) / 2
    drawRoundRect(Line, Offset(x, y), Size(w, h), CornerRadius(h / 2), style = Stroke(u * 0.02f))
    val fill = ((p - 0.2f) / 0.4f).coerceIn(0f, 1f)
    for (i in 0 until (12 * fill).toInt()) drawCircle(Color.White, u * 0.022f, Offset(x + h * 0.6f + i * u * 0.085f, y + h / 2))
    if (fill < 1f) drawRect(Color.White.copy(alpha = blink), Offset(x + h * 0.6f + (12 * fill).toInt() * u * 0.085f - u * 0.03f, y + h * 0.25f), Size(u * 0.02f, h * 0.5f))
    if (p > 0.7f) {
        val k = ((p - 0.7f) / 0.12f).coerceAtMost(1f)
        val c = Offset(x + w + u * 0.0f, y - u * 0.02f)
        drawCircle(Color(0xFF68D391), u * 0.11f * k, c)
        checkMark(c, u * 0.065f * k, Color.White)
    }
    drawRoundRect(accent, Offset(x + w * 0.3f, y + h + u * 0.14f), Size(w * 0.4f, u * 0.14f), CornerRadius(u * 0.07f))
}

private fun DrawScope.watch(p: Float, accent: Color) {
    val u = unit()
    val c = Offset(size.width / 2, size.height / 2)
    val r = u * 0.36f
    drawRoundRect(Line, Offset(c.x - r * 0.55f, c.y - r * 1.55f), Size(r * 1.1f, r * 3.1f), CornerRadius(r * 0.3f))
    drawCircle(Line, r * 1.08f, c)
    drawCircle(Screen, r, c)
    // pulsing talk ring
    val k = p
    drawCircle(accent.copy(alpha = (1f - k) * 0.8f), r * (0.45f + 0.5f * k), c, style = Stroke(u * 0.02f))
    drawCircle(accent, r * 0.32f, c)
}

private fun DrawScope.done(p: Float, accent: Color) {
    val u = unit()
    val c = Offset(size.width / 2, size.height / 2)
    val k = (p / 0.25f).coerceAtMost(1f)
    drawCircle(Color(0xFF68D391).copy(alpha = 0.18f), u * 0.45f, c)
    drawCircle(Color(0xFF68D391), u * 0.32f * k, c)
    checkMark(c, u * 0.18f * k, Color.White)
    val ring = (p * 1.5f) % 1f
    drawCircle(accent.copy(alpha = 1f - ring), u * (0.35f + 0.15f * ring), c, style = Stroke(u * 0.015f))
}

private fun DrawScope.checkMark(c: Offset, r: Float, color: Color) {
    val path = Path().apply {
        moveTo(c.x - r * 0.9f, c.y)
        lineTo(c.x - r * 0.25f, c.y + r * 0.65f)
        lineTo(c.x + r * 0.95f, c.y - r * 0.6f)
    }
    drawPath(path, color, style = Stroke(r * 0.35f, cap = StrokeCap.Round))
}
