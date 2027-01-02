package dev.opencoms.wear

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.AiBrand
import dev.opencoms.protocol.Approval
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.launch

/**
 * An agent wants to do something. Who, what, Allow and Deny are on one screen that never scrolls.
 * What doesn't fit is cut off and says so; a tap or the crown shows all of it, with the buttons still in place.
 */
@Composable
internal fun ApprovalPage(a: Approval, brand: AiBrand, note: String?, onAnswer: (Boolean) -> Unit, onPhone: () -> Unit, onLater: () -> Unit) {
    var reading by remember(a.seen) { mutableStateOf(false) }
    var cut by remember(a.seen) { mutableStateOf(false) }
    val scroll = remember(a.seen, reading) { ScrollState(0) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(a.id) { focus.requestFocus() }
    BackHandler(reading) { reading = false }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black)
            .onRotaryScrollEvent { e ->
                if (reading) scope.launch { scroll.scrollBy(e.verticalScrollPixels) } else if (cut) reading = true
                true
            }
            .focusRequester(focus).focusable()
            // Also keeps a touch here from reaching the page underneath, which listens while it's held.
            .clickable(remember { MutableInteractionSource() }, indication = null, enabled = true, onClickLabel = "Read all") { reading = true },
    ) {
        val d = minOf(maxWidth, maxHeight)
        // Both rows are as high as a finger needs.
        val buttons = 48.dp
        val below = 48.dp
        if (reading) {
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = d * 0.11f).padding(top = d * 0.09f, bottom = buttons + below + 34.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(a.title, color = Color.White, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = d * 0.66f))
                recipients(a)?.let { Text(it, color = Color.White, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp)) }
                about(a)?.let { Text(it, color = Muted, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp)) }
                // Before the text: a long one is easier to read there.
                PhoneButton(onPhone)
                Text(a.text ?: a.summary, color = Soft, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.fillMaxWidth())
            }
        } else {
            Column(
                Modifier.fillMaxSize().padding(top = d * 0.04f, bottom = buttons + below),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    Modifier.widthIn(max = d * 0.56f).clearAndSetSemantics { contentDescription = "${a.agentName} needs your OK" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AiBadge(brand, "idle", Modifier.size(20.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(a.agentName, color = Amber, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Request(a, d, cut) { cut = true }
                val line = note ?: if (!a.canAllow) "Can't show all of it" else if (cut) "Read all" else null
                if (line != null) Text(
                    line, color = if (note == null && a.canAllow) Accent else Muted, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .then(if (reading) Modifier.background(Brush.verticalGradient(0f to Color.Transparent, 0.2f to Color.Black)).padding(top = 18.dp) else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val busy = note == SENDING
            Row(Modifier.width(d * 0.77f).height(buttons), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Choice("Deny", Color.White, Color(0xFF2A3342), !busy, left = true, right = !a.canAllow, Modifier.weight(1f)) { onAnswer(false) }
                if (a.canAllow) Choice("Allow", Color(0xFF0E1116), Color(0xFF68D391), !busy, left = false, right = true, Modifier.weight(1f)) { onAnswer(true) }
            }
            Box(
                Modifier.height(below).width(d * 0.44f).clip(RoundedCornerShape(12.dp)).clickable { if (reading) reading = false else onLater() },
                contentAlignment = Alignment.Center,
            ) { Text(if (reading) "Back" else "Later", color = Muted, fontSize = 14.sp) }
        }
        if (reading) PositionIndicator(scroll)
    }
}

/** As much of the request as fits above the buttons. [onCut] when that isn't all of it. */
@Composable
private fun ColumnScope.Request(a: Approval, d: Dp, cut: Boolean, onCut: () -> Unit) {
    val small = d < 205.dp
    val whole: (TextLayoutResult) -> Unit = { if (it.hasVisualOverflow) onCut() }
    Column(Modifier.weight(1f).padding(horizontal = d * 0.09f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(a.title, color = Color.White, fontSize = if (small) 16.sp else 18.sp, lineHeight = if (small) 19.sp else 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = whole)
        val others = maxOf(a.toCount ?: 0, a.to.size) - 1
        if (a.to.isNotEmpty()) Row {
            Text("To: ${a.to.first()}", color = Color.White, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = whole, modifier = Modifier.weight(1f, fill = false))
            // Never cut off: one person or thirty is what matters most.
            if (others > 0) Text(" and $others more", color = Color.White, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 1)
        }
        val about = about(a)
        // A message needs the room for its own words.
        if (a.to.size > 1 || about != null && a.to.isNotEmpty()) SideEffect(onCut)
        else if (about != null) Text(about, color = Muted, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = whole)
        val text = (a.text ?: a.summary).trim().replace(BLANK_LINES, "\n")
        val line = if (small) 16.sp else 18.sp
        Text(
            // Text that is cut off isn't measured with its dots, so in the middle it would run over the edge.
            text, color = Soft, fontSize = if (small) 13.sp else 14.sp, lineHeight = line, textAlign = if (cut || '\n' in text) TextAlign.Start else TextAlign.Center,
            overflow = TextOverflow.Ellipsis, onTextLayout = whole,
            // With large letters there may be no room for a whole line, and half a one can't be read. "Read all" has it.
            modifier = Modifier.weight(1f, fill = false).layout { text, room ->
                val p = text.measure(room)
                if (room.maxHeight < line.roundToPx()) layout(0, 0) {} else layout(p.width, p.height) { p.place(0, 0) }
            },
        )
    }
}

private val BLANK_LINES = Regex("\\n\\s*\\n")

private fun recipients(a: Approval): String? {
    if (a.to.isEmpty()) return null
    val more = (a.toCount ?: 0) - a.to.size
    return "To: " + a.to.joinToString(", ") + if (more > 0) " and $more more" else ""
}

/** The agent's own words for it, unless the request says the same. */
private fun about(a: Approval): String? = a.summary.takeIf { a.text?.contains(it) == false }

internal const val SENDING = "Sending…"

private val Amber = Color(0xFFF6AD55)
private val Soft = Color(0xFFD5DAE2)
private val Accent = Color(0xFF7DD3FC)

/** Two that belong together: round on the outside, close to each other in the middle. */
@Composable
internal fun Choice(text: String, ink: Color, fill: Color, enabled: Boolean, left: Boolean, right: Boolean, modifier: Modifier, onClick: () -> Unit) {
    fun end(outer: Boolean) = if (outer) 26.dp else 10.dp
    Box(
        modifier.fillMaxHeight().clip(RoundedCornerShape(topStart = end(left), bottomStart = end(left), topEnd = end(right), bottomEnd = end(right)))
            .background(if (enabled) fill else fill.copy(alpha = 0.4f)).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
}
