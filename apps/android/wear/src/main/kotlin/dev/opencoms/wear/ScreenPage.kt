package dev.opencoms.wear

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.Cards
import dev.opencoms.protocol.MdBlock
import dev.opencoms.protocol.Screen
import dev.opencoms.ui.ScreenFill
import dev.opencoms.ui.clockWords
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Only one thing to turn and nothing else to look at: then the dial has the page to itself. */
private fun Screen.onlyDial(): Screen.Field? =
    fields.singleOrNull()?.takeIf { f -> f !is Screen.Tick && buttons.size <= 1 && parts.all { it === f || (it as? Screen.Show)?.block is MdBlock.Heading } }

/** A page an agent put together. The dial scrolls it, or turns the value that is open. */
@Composable
internal fun ScreenPage(fill: ScreenFill, pictures: Map<String, ImageBitmap>, accent: Color, d: Dp, onSend: (String) -> Unit, onBack: () -> Unit) {
    val screen = fill.screen
    val context = LocalContext.current
    val clock = remember(context) { clockWords(context) }
    val only = remember(screen) { screen.onlyDial() }
    var turning by remember(screen) { mutableStateOf<Screen.Field?>(null) }
    val scroll = rememberScrollState()
    BackHandler { if (turning != null) turning = null else onBack() }

    val send: (String?) -> Unit = { onSend(fill.answer(it, clock)) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (only != null) {
            Turn(fill, only, screen.title, screen.buttons.firstOrNull() ?: "Send", accent, d, clock) { send(screen.buttons.firstOrNull()) }
            return@Box
        }
        // The list isn't there behind the dial, for touch and for a screen reader.
        turning?.let {
            Turn(fill, it, it.label, "Set", accent, d, clock) { turning = null }
            return@Box
        }
        DialTo { px ->
            if (scroll.maxValue in 1 until Int.MAX_VALUE) scroll.dispatchRawDelta(px)
            // Never on to the next agent in the middle of filling something in.
            true
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll, enabled = scroll.maxValue > 0).heightIn(min = d).padding(start = d * 0.1f, end = d * 0.1f, top = d * 0.17f, bottom = d * 0.15f),
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            for (p in screen.parts) when (p) {
                is Screen.Show -> if (p.block is MdBlock.Heading) Title(p.block as MdBlock.Heading) else for (c in Cards.of(p.block)) CardView(c, accent, center = true)
                is Screen.Picture -> pictures[p.id]?.let { Image(it, p.name.ifEmpty { "Picture" }, Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.FillWidth) }
                is Screen.Progress -> Bar(p, accent)
                is Screen.Tick -> TickLine(p.label, fill[p] == 1, accent) { fill[p] = if (it) 1 else 0 }
                is Screen.Field -> ValueLine(p.label, p.shown(fill[p], clock), accent) { turning = p }
            }
            val buttons = screen.buttons.ifEmpty { if (screen.fields.isEmpty()) emptyList() else listOf(null) }
            buttons.forEachIndexed { i, b -> ActionPill(b ?: "Send", d, if (i == 0) accent else PillGray, if (i == 0) OnAccent else Color.White) { send(b) } }
        }
        PositionIndicator(scroll)
    }
}

/** Gives the dial to what is open now. */
@Composable
private fun DialTo(onTurn: (Float) -> Boolean) {
    val dial = LocalDial.current
    val now by rememberUpdatedState(onTurn)
    DisposableEffect(dial) {
        val mine: (Float) -> Boolean = { now(it) }
        dial.onTurn = mine
        onDispose { if (dial.onTurn === mine) dial.onTurn = null }
    }
}

/** How far one click goes: a time by five minutes, and faster when there is a lot to go through and the dial turns fast. */
internal fun turned(f: Screen.Field, value: Int, clicks: Int): Int = when (f) {
    is Screen.Time -> {
        val by = (if (kotlin.math.abs(clicks) > 1) 15 else 5) * clicks
        // Around midnight and back. The first click lands on a round time.
        val from = if (value % 5 == 0) value else if (clicks > 0) value - value % 5 else value - value % 5 + 5
        (from + by).mod(f.count)
    }
    else -> (value + clicks * (if (f.count > 60 && kotlin.math.abs(clicks) > 1) 5 else 1)).coerceIn(0, f.count - 1)
}

/** One value over the whole screen. The dial or the two signs change it. */
@Composable
private fun Turn(fill: ScreenFill, f: Screen.Field, label: String?, done: String, accent: Color, d: Dp, clock: (Int) -> String, onDone: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val steps = remember(f) { DialSteps(context) }
    fun move(clicks: Int) {
        val to = turned(f, fill[f], clicks)
        if (to == fill[f]) return
        fill[f] = to
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }
    DialTo {
        val n = steps.add(it)
        if (n != 0) move(n)
        true
    }
    val shown = f.shown(fill[f], clock)
    fun size(part: Float) = d * part
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Ticks(f, fill[f], accent)
        Column(Modifier.fillMaxSize().padding(top = size(0.17f), bottom = size(0.08f)), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                label ?: f.label, color = Color.White, fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = size(0.6f)),
            )
            Row(Modifier.weight(1f).fillMaxWidth().padding(horizontal = size(0.05f)), verticalAlignment = Alignment.CenterVertically) {
                StepSign("Less", false, d) { move(-1) }
                // The number big, its unit or "PM" small below it. An answer to pick may take two lines.
                val pick = f is Screen.Pick
                val big = if (pick) shown else shown.substringBefore(' ')
                val under = if (pick) "" else shown.substringAfter(' ', "")
                val letters = if (pick) maxOf(big.split(' ').maxOf { it.length }, minOf(big.length, 9)) else big.length
                val high = minOf(size(if (under.isEmpty()) 0.27f else 0.23f), (size(0.9f) - 96.dp) / (letters * 0.6f))
                Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = shown }, horizontalAlignment = Alignment.CenterHorizontally) {
                    val text = with(LocalDensity.current) { high.toSp() }
                    Text(big, color = Color.White, fontSize = text, lineHeight = text * 1.1f, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = if (pick) 3 else 1, overflow = TextOverflow.Ellipsis)
                    if (under.isNotEmpty()) Text(under, color = Muted, fontSize = 16.sp, lineHeight = 19.sp, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                StepSign("More", true, d) { move(1) }
            }
            ActionPill(done, d, accent, OnAccent, onDone)
        }
    }
}

/** Marks around the edge, lit up to the value. A time lights them like the hour hand. */
@Composable
private fun Ticks(f: Screen.Field, value: Int, accent: Color) {
    val n = if (f is Screen.Time) 12 else f.count.coerceIn(2, 48)
    val lit = when {
        f is Screen.Time -> (value % 720) / 60 + 1
        f.count <= n -> value + 1
        else -> (value * (n - 1) / (f.count - 1)) + 1
    }
    Canvas(Modifier.fillMaxSize()) {
        val r = size.minDimension / 2
        for (i in 0 until n) {
            val a = 2 * PI * i / n
            val at = { part: Float -> Offset(center.x + r * part * sin(a).toFloat(), center.y - r * part * cos(a).toFloat()) }
            drawLine(if (if (f is Screen.Pick) i == value else i < lit) accent else PillGray, at(0.9f), at(0.97f), 4.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
private fun StepSign(name: String, plus: Boolean, d: Dp, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick).semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(d * 0.07f)) {
            val w = 2.5.dp.toPx()
            drawLine(Muted, Offset(0f, center.y), Offset(size.width, center.y), w, StrokeCap.Round)
            if (plus) drawLine(Muted, Offset(center.x, 0f), Offset(center.x, size.height), w, StrokeCap.Round)
        }
    }
}

@Composable
private fun Title(h: MdBlock.Heading) {
    Text(
        h.spans.joinToString("") { it.text }, color = Color.White, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 22.dp).padding(bottom = 2.dp),
    )
}

@Composable
private fun ValueLine(label: String, value: String, accent: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(18.dp)).background(CardGray).clickable(onClickLabel = "Change", onClick = onClick).padding(horizontal = 14.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, Modifier.weight(1f), color = Color.White, fontSize = 15.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(value, Modifier.widthIn(max = 110.dp), color = accent, fontSize = 16.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, textAlign = TextAlign.End, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TickLine(label: String, on: Boolean, accent: Color, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(18.dp)).background(CardGray).toggleable(on, role = Role.Checkbox, onValueChange = onChange).padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) { stateDescription = if (on) "Done" else "Not done" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Canvas(Modifier.size(20.dp)) {
            val w = 2.dp.toPx()
            if (!on) return@Canvas drawCircle(accent, size.minDimension / 2 - w / 2, style = androidx.compose.ui.graphics.drawscope.Stroke(w))
            drawCircle(accent)
            val u = size.width / 20f
            drawLine(OnAccent, Offset(6f * u, 10.5f * u), Offset(9f * u, 13.5f * u), w, StrokeCap.Round)
            drawLine(OnAccent, Offset(9f * u, 13.5f * u), Offset(14.5f * u, 7f * u), w, StrokeCap.Round)
        }
        Text(
            label, color = if (on) Muted else Color.White, fontSize = 15.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            textDecoration = if (on) TextDecoration.LineThrough else null,
        )
    }
}

@Composable
private fun Bar(p: Screen.Progress, accent: Color) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(p.label, Modifier.weight(1f), color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${p.percent}%", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        Box(Modifier.padding(top = 3.dp).fillMaxWidth().height(8.dp).clip(CircleShape).background(CardGray)) {
            Box(Modifier.fillMaxWidth(p.percent / 100f).height(8.dp).clip(CircleShape).background(accent))
        }
    }
}

/** A button of the size of a thumb. */
@Composable
internal fun ActionPill(label: String, d: Dp, color: Color, ink: Color, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.heightIn(min = 38.dp).widthIn(min = d * 0.34f, max = d * 0.7f).clip(CircleShape).background(color).padding(horizontal = 16.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
            Text(label, color = ink, fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        }
    }
}
