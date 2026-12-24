package dev.opencoms.wear

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material.Text

/**
 * Under an answer: read all of it here, or open it on the phone. Null leaves a button out.
 * The microphone is a reminder that holding anywhere else still talks; two buttons leave no room for it.
 */
@Composable
internal fun ReplyActions(accent: Color, d: Dp, modifier: Modifier, onMore: (() -> Unit)?, onPhone: (() -> Unit)?) {
    val h = d * 0.16f
    Row(
        // the touch areas are taller than the buttons look
        modifier.padding(bottom = (d * 0.075f - (TOUCH - h) / 2).coerceAtLeast(0.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onMore == null || onPhone == null) Mic(accent, d * 0.08f)
        if (onMore != null) {
            Box(Modifier.height(TOUCH).clip(CircleShape).clickable(onClickLabel = "Show all of it", onClick = onMore).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.height(h).clip(CircleShape).background(Pill).padding(horizontal = d * 0.08f), contentAlignment = Alignment.Center) {
                    Text("More", color = Color.White, fontSize = with(LocalDensity.current) { (d * 0.07f).toSp() }, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
        if (onPhone != null) {
            Box(Modifier.size(TOUCH).clip(CircleShape).clickable(onClick = onPhone).semantics { contentDescription = "Open on phone" }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(h).clip(CircleShape).background(Pill), contentAlignment = Alignment.Center) { PhoneIcon(h * 0.55f) }
            }
        }
    }
}

private val TOUCH = 48.dp

@Composable
private fun PhoneIcon(size: Dp) {
    Canvas(Modifier.size(size)) {
        val u = this.size.minDimension / 24f
        drawRoundRect(Color.White, Offset(6.5f * u, 2f * u), Size(11f * u, 20f * u), CornerRadius(2.5f * u), style = Stroke(2f * u))
        drawLine(Color.White, Offset(10.5f * u, 18.5f * u), Offset(13.5f * u, 18.5f * u), 1.8f * u, StrokeCap.Round)
    }
}

private val Pill = Color(0xFF2A3342)
