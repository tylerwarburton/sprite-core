package dev.opencoms.phone

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.BasicText
import dev.opencoms.protocol.AiBrand

/**
 * Plain badge for an AI: its initial on its colour, with a ring that shows
 * state (listening / thinking / talking). Same file in phone and wear.
 */
@Composable
fun AiBadge(brand: AiBrand, state: String, modifier: Modifier = Modifier) {
    val accent = Color(brand.accent)
    val t = rememberInfiniteTransition(label = "badge")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "spin")
    val pulse by t.animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "pulse")
    val talk by t.animateFloat(0.96f, 1.06f, infiniteRepeatable(tween(180, easing = LinearEasing), RepeatMode.Reverse), label = "talk")
    var px by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    Box(modifier.onSizeChanged { px = minOf(it.width, it.height) }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize().scale(if (state == "talking") talk else 1f)) {
            val s = size.minDimension
            val r = s * 0.40f
            val c = Offset(size.width / 2, size.height / 2)
            if (state == "listening") {
                drawCircle(accent.copy(alpha = (1f - pulse) * 0.7f), radius = r * (1.05f + 0.2f * pulse), center = c, style = Stroke(s * 0.03f))
            }
            drawCircle(accent.copy(alpha = 0.22f), radius = r, center = c)
            drawCircle(accent, radius = r, center = c, style = Stroke(s * 0.035f))
            if (state == "thinking" || state == "working" || state == "focused") {
                val rr = r * 1.14f
                drawArc(
                    accent, spin, 90f, false, Offset(c.x - rr, c.y - rr), Size(rr * 2, rr * 2),
                    style = Stroke(s * 0.04f, cap = StrokeCap.Round),
                )
            }
        }
        val fontSp = with(density) { (px * 0.30f).toSp() }
        BasicText(brand.initials, style = TextStyle(color = Color.White, fontSize = fontSp, fontWeight = FontWeight.Bold))
    }
}

