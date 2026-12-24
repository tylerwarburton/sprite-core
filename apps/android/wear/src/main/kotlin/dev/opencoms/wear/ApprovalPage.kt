package dev.opencoms.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.scrollBy
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.Approval
import kotlinx.coroutines.launch

/**
 * An agent wants to do something. Who it goes to and the whole text come first;
 * the buttons are below them, so nothing is allowed before it has gone by.
 */
@Composable
internal fun ApprovalPage(a: Approval, note: String?, onAnswer: (Boolean) -> Unit, onPhone: () -> Unit, onLater: () -> Unit) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(a.id) {
        scroll.scrollTo(0)
        focus.requestFocus()
    }
    Column(
        Modifier.fillMaxSize().background(Color.Black)
            .onRotaryScrollEvent { e ->
                scope.launch { scroll.scrollBy(e.verticalScrollPixels) }
                true
            }
            .focusRequester(focus).focusable()
            .verticalScroll(scroll).padding(start = 26.dp, end = 26.dp, top = 30.dp, bottom = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("${a.agentName} needs your OK", color = Color(0xFFF6AD55), fontSize = 13.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(a.title, color = Color.White, fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (a.to.isNotEmpty()) {
            val more = (a.toCount ?: 0) - a.to.size
            Spacer(Modifier.height(6.dp))
            Text("To: " + a.to.joinToString(", ") + if (more > 0) " and $more more" else "", color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center)
        }
        // Up here, so a long request can go to the bigger screen before it's read.
        PhoneButton(onPhone)
        if (a.text?.contains(a.summary) == false) {
            Text(a.summary, color = Muted, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
        }
        Text(a.text ?: a.summary, color = Color(0xFFD5DAE2), fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(14.dp))
        if (note != null) {
            Text(note, color = Muted, fontSize = 13.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
        }
        val busy = note == SENDING
        Choice("Deny", Color.White, Color(0xFF2A3342), !busy) { onAnswer(false) }
        if (a.canAllow) {
            Spacer(Modifier.height(8.dp))
            Choice("Allow", Color(0xFF0E1116), Color(0xFF68D391), !busy) { onAnswer(true) }
        }
        Spacer(Modifier.height(4.dp))
        Text("Later", color = Muted, fontSize = 14.sp, modifier = Modifier.clip(CircleShape).clickable(onClick = onLater).padding(horizontal = 20.dp, vertical = 12.dp))
    }
}

internal const val SENDING = "Sending…"

@Composable
private fun Choice(text: String, ink: Color, fill: Color, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(CircleShape).background(if (enabled) fill else fill.copy(alpha = 0.4f)).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
}
