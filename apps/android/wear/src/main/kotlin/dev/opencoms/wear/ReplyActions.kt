package dev.opencoms.wear

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.AnswerButton

/** Answers to tap, in a row of their own above [ReplyActions]. At most two (MsgAgentBody.choices). */
@Composable
internal fun Choices(choices: List<AnswerButton.Reply>, accent: Color, d: Dp, modifier: Modifier, does: String = "Send", onChoice: (AnswerButton.Reply) -> Unit) {
    val h = d * 0.18f
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        for (c in choices) {
            Box(Modifier.height(TOUCH).clip(CircleShape).clickable(onClickLabel = does) { onChoice(c) }.padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.height(h).widthIn(min = d * 0.3f, max = d * 0.66f).clip(CircleShape).background(accent).padding(horizontal = d * 0.05f), contentAlignment = Alignment.Center) {
                    Text(c.label, color = OnAccent, fontSize = with(LocalDensity.current) { (d * 0.075f).toSp() }, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/**
 * Under an answer: read all of it here, or open it on the phone. Null leaves a button out.
 * The microphone is a reminder that holding anywhere else still talks; two buttons leave no room for it.
 * [onReply]: the next words answer this message instead of going to the agent on the computer. While [replying], only a way back is left.
 */
@Composable
internal fun ReplyActions(accent: Color, d: Dp, modifier: Modifier, onMore: (() -> Unit)?, onPhone: (() -> Unit)?, onReply: (() -> Unit)? = null, replying: Boolean = false, onLater: (() -> Unit)? = null) {
    val h = d * 0.16f
    Row(
        // the touch areas are taller than the buttons look
        modifier.padding(bottom = (d * 0.075f - (TOUCH - h) / 2).coerceAtLeast(0.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!replying && listOfNotNull(onMore, onPhone, onReply, onLater).size < 2) Mic(accent, d * 0.08f)
        if (onReply != null && replying) {
            // Not a button: holding here has to talk, too.
            Text("Hold to reply", color = accent, fontSize = with(LocalDensity.current) { (d * 0.07f).toSp() }, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
            Box(Modifier.size(TOUCH).clip(CircleShape).clickable(onClick = onReply).semantics { contentDescription = "Don't reply to it" }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(h).clip(CircleShape).background(PillGray), contentAlignment = Alignment.Center) { CrossIcon(h * 0.4f) }
            }
            return@Row
        }
        if (onLater != null) {
            Box(Modifier.height(TOUCH).clip(CircleShape).clickable(onClickLabel = "Ask me again in a while", onClick = onLater).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.height(h).clip(CircleShape).background(PillGray).padding(horizontal = d * 0.06f), contentAlignment = Alignment.Center) {
                    Text("Later", color = Color.White, fontSize = with(LocalDensity.current) { (d * 0.07f).toSp() }, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
        if (onReply != null) {
            Box(Modifier.height(TOUCH).clip(CircleShape).clickable(onClickLabel = "Reply to this message", onClick = onReply).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.height(h).clip(CircleShape).background(PillGray).padding(horizontal = d * 0.06f), contentAlignment = Alignment.Center) {
                    Text("Reply", color = Color.White, fontSize = with(LocalDensity.current) { (d * 0.07f).toSp() }, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
        if (onMore != null) {
            Box(Modifier.height(TOUCH).clip(CircleShape).clickable(onClickLabel = "Show all of it", onClick = onMore).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.height(h).clip(CircleShape).background(PillGray).padding(horizontal = d * 0.08f), contentAlignment = Alignment.Center) {
                    Text("More", color = Color.White, fontSize = with(LocalDensity.current) { (d * 0.07f).toSp() }, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
        if (onPhone != null) {
            Box(Modifier.size(TOUCH).clip(CircleShape).clickable(onClick = onPhone).semantics { contentDescription = "Open on phone" }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(h).clip(CircleShape).background(PillGray), contentAlignment = Alignment.Center) { PhoneIcon(h * 0.55f) }
            }
        }
    }
}

private val TOUCH = 48.dp

@Composable
private fun CrossIcon(size: Dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        drawLine(Color.White, Offset(0f, 0f), Offset(w, w), w * 0.16f, StrokeCap.Round)
        drawLine(Color.White, Offset(w, 0f), Offset(0f, w), w * 0.16f, StrokeCap.Round)
    }
}

@Composable
private fun PhoneIcon(size: Dp) {
    Canvas(Modifier.size(size)) {
        val u = this.size.minDimension / 24f
        drawRoundRect(Color.White, Offset(6.5f * u, 2f * u), Size(11f * u, 20f * u), CornerRadius(2.5f * u), style = Stroke(2f * u))
        drawLine(Color.White, Offset(10.5f * u, 18.5f * u), Offset(13.5f * u, 18.5f * u), 1.8f * u, StrokeCap.Round)
    }
}

internal val PillGray = Color(0xFF2A3342)
