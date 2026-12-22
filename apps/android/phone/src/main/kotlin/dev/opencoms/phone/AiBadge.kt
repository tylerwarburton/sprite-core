package dev.opencoms.phone

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale as scaleDraw
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import dev.opencoms.protocol.AiBrand
import dev.opencoms.protocol.BrandMark

/**
 * Badge for an AI. With an official mark (only where the vendor allows it,
 * see characters/logos/) the mark sits unchanged on its own disc; otherwise
 * our monogram: the initial on a soft brand-colour gradient. A ring in the
 * brand colour shows state. Same file in phone and wear.
 *
 * States: idle, listening (two ripples), thinking / working / focused
 * (sweeping arc), talking (gentle pulse + level ring), happy / done (glow),
 * sad / error (red ring).
 */
@Composable
fun AiBadge(brand: AiBrand, state: String, modifier: Modifier = Modifier) {
    val accent = Color(brand.accent)
    val mark = brand.mark
    val paths = remember(mark) { mark?.paths?.map { PathParser().parsePathString(it.d).toPath() to Color(it.fill) } }
    val t = rememberInfiniteTransition(label = "badge")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "spin")
    val ripple by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "ripple")
    val talk by t.animateFloat(0f, 1f, infiniteRepeatable(tween(220, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "talk")
    val breathe by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breathe")
    var px by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val talking = state == "talking"
    Box(modifier.onSizeChanged { px = minOf(it.width, it.height) }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize().scale(if (talking) 1f + 0.035f * talk else 1f)) {
            val s = size.minDimension
            val r = s * 0.38f
            val c = Offset(size.width / 2, size.height / 2)
            stateBehind(state, accent, c, r, s, ripple, breathe)
            if (mark != null && paths != null) {
                drawCircle(Color(mark.surface), radius = r, center = c)
                drawMark(mark, paths, c, r)
            } else {
                drawCircle(
                    Brush.linearGradient(
                        listOf(lerp(accent, Color.White, 0.18f), lerp(accent, Color.Black, 0.28f)),
                        start = Offset(c.x - r, c.y - r), end = Offset(c.x + r, c.y + r),
                    ),
                    radius = r, center = c,
                )
                // soft top highlight so the disc reads as a surface, not a flat dot
                drawCircle(
                    Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.Transparent), startY = c.y - r, endY = c.y),
                    radius = r, center = c,
                )
            }
            // hairline rim keeps dark discs visible on a black watch face
            drawCircle(Color.White.copy(alpha = 0.14f), radius = r, center = c, style = Stroke(s * 0.012f))
            stateFront(state, accent, c, r, s, spin, talk)
        }
        if (mark == null) {
            val text = brand.badgeText
            val scale = when (text.length) { 1 -> 0.32f; 2 -> 0.25f; else -> 0.19f }
            val fontSp = with(density) { (px * scale).toSp() }
            // dark text on light brand colours (Grok's silver), white everywhere else
            val ink = if (accent.luminance() > 0.55f) Color(0xFF15161A) else Color.White
            BasicText(
                text,
                style = TextStyle(color = ink, fontSize = fontSp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.02).em),
            )
        }
    }
}

private fun DrawScope.drawMark(mark: BrandMark, paths: List<Pair<Path, Color>>, c: Offset, r: Float) {
    // vendor files carry their own clear space; 1.15r keeps the mark well inside the disc
    val box = r * 1.15f
    val k = box / mark.viewBox
    translate(c.x - box / 2, c.y - box / 2) {
        scaleDraw(k, k, pivot = Offset.Zero) {
            for ((p, fill) in paths) drawPath(p, fill)
        }
    }
}

private fun DrawScope.stateBehind(state: String, accent: Color, c: Offset, r: Float, s: Float, ripple: Float, breathe: Float) {
    when (state) {
        "listening" -> for (k in 0..1) {
            val p = (ripple + k * 0.5f) % 1f
            drawCircle(accent.copy(alpha = (1f - p) * 0.55f), radius = r * (1.04f + 0.26f * p), center = c, style = Stroke(s * 0.022f))
        }
        "happy", "done" -> drawCircle(
            Brush.radialGradient(listOf(accent.copy(alpha = 0.45f + 0.2f * breathe), Color.Transparent), center = c, radius = r * 1.32f),
            radius = r * 1.32f, center = c,
        )
        "idle" -> drawCircle(
            Brush.radialGradient(listOf(accent.copy(alpha = 0.10f + 0.10f * breathe), Color.Transparent), center = c, radius = r * 1.25f),
            radius = r * 1.25f, center = c,
        )
    }
}

private fun DrawScope.stateFront(state: String, accent: Color, c: Offset, r: Float, s: Float, spin: Float, talk: Float) {
    val ring = r * 1.13f
    val tl = Offset(c.x - ring, c.y - ring)
    val box = Size(ring * 2, ring * 2)
    when (state) {
        "thinking", "working", "focused" -> {
            drawCircle(accent.copy(alpha = 0.18f), radius = ring, center = c, style = Stroke(s * 0.03f))
            rotate(spin, c) {
                drawArc(
                    Brush.sweepGradient(listOf(Color.Transparent, accent), center = c),
                    0f, 300f, false, tl, box, style = Stroke(s * 0.035f, cap = StrokeCap.Round),
                )
            }
        }
        "talking" -> drawCircle(accent.copy(alpha = 0.45f + 0.5f * talk), radius = ring, center = c, style = Stroke(s * (0.022f + 0.02f * talk)))
        "sad", "error" -> drawCircle(Color(0xFFFF5C5C), radius = ring, center = c, style = Stroke(s * 0.035f))
        "surprised" -> drawCircle(accent, radius = ring, center = c, style = Stroke(s * 0.03f))
    }
}
