package dev.opencoms.phone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.Screen
import dev.opencoms.protocol.screen
import dev.opencoms.protocol.withoutScreen
import dev.opencoms.ui.ScreenFill
import dev.opencoms.ui.clockWords
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** What an agent said, and under it the page it built, if there is one. */
@Composable
internal fun AnswerText(item: ChatItem, accent: Color, files: ChatFiles, modifier: Modifier = Modifier) {
    val reply = item.reply
    val screen = remember(reply) { reply?.screen }
    if (reply == null || screen == null) return RichText(item.text, accent, modifier)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        reply.withoutScreen.text.takeIf { it.isNotBlank() }?.let { RichText(it, accent) }
        ScreenOf(item, accent, files)
    }
}

/** Pictures and files that don't have their place on the page. */
internal val ChatItem.beside: List<Attachment> get() {
    val shown = reply?.screen?.parts?.filterIsInstance<Screen.Picture>()?.mapTo(HashSet()) { it.id }.orEmpty()
    return attachments.filter { it.id !in shown }
}

/** The page in this message. A press sends it to the agent that built it. */
@Composable
internal fun ScreenOf(item: ChatItem, accent: Color, files: ChatFiles) {
    val screen = remember(item.id) { item.reply?.screen } ?: return
    val fill = remember(item.id) { OpenComsApp.instance.hub.filled.open(item.id, screen) }
    ScreenView(fill, item.attachments, accent, files, LocalReply.current)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScreenView(fill: ScreenFill, pictures: List<Attachment>, accent: Color, files: ChatFiles, onSend: ((String) -> Unit)?) {
    val context = LocalContext.current
    val clock = remember(context) { clockWords(context) }
    val screen = fill.screen
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (p in screen.parts) when (p) {
            is Screen.Show -> Block(p.block, accent)
            is Screen.Picture -> pictures.firstOrNull { it.id == p.id }?.let { PictureOf(files, it, Modifier.clip(RoundedCornerShape(16.dp))) }
            is Screen.Progress -> Bar(p, accent)
            is Screen.Tick -> TickRow(p.label, fill[p] == 1, accent) { fill[p] = if (it) 1 else 0 }
            is Screen.Pick -> PickRow(p, fill, accent)
            is Screen.Field -> SlideRow(p, fill, accent, clock)
        }
        val buttons = screen.buttons.ifEmpty { if (screen.fields.isEmpty()) emptyList() else listOf(null) }
        if (buttons.isNotEmpty()) FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            buttons.forEachIndexed { i, b ->
                Box(
                    Modifier.heightIn(min = 48.dp).clip(CircleShape).background(if (i == 0) accent else Hairline)
                        .clickable(enabled = onSend != null) { onSend?.invoke(fill.answer(b, clock)) }.padding(horizontal = 22.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(b ?: "Send", color = if (i == 0) Bg else Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
private fun Labelled(label: String, value: String?, accent: Color, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = Ink, fontSize = 16.sp, lineHeight = 21.sp)
            if (value != null) Text(value, color = accent, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        content()
    }
}

/** A number or a time: slide for far, tap the signs for exact. */
@Composable
private fun SlideRow(f: Screen.Field, fill: ScreenFill, accent: Color, clock: (Int) -> String) {
    // Nobody needs the minutes in between, but one the agent gave stays until it's moved.
    val by = if (f is Screen.Time) 5 else 1
    val value = fill[f]
    val shown = f.shown(value, clock)
    Labelled(f.label, shown, accent) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Sign("−", "${f.label}: less") { fill[f] = value - by }
            Slider(
                value.toFloat(), { fill[f] = (it / by).roundToInt() * by }, valueRange = 0f..(f.count - 1).toFloat(),
                modifier = Modifier.weight(1f).semantics { contentDescription = f.label; stateDescription = shown },
                colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = Hairline),
            )
            Sign("+", "${f.label}: more") { fill[f] = value + by }
        }
    }
}

@Composable
private fun Sign(sign: String, label: String, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Text(sign, color = Ink, fontSize = 24.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickRow(f: Screen.Pick, fill: ScreenFill, accent: Color) {
    Labelled(f.label, null, accent) {
        FlowRow(Modifier.padding(top = 8.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            f.options.forEachIndexed { i, o ->
                val on = fill[f] == i
                Box(
                    Modifier.heightIn(min = 48.dp).clip(CircleShape).background(if (on) accent else Hairline).selectable(on, role = Role.RadioButton) { fill[f] = i }.padding(horizontal = 18.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(o, color = if (on) Bg else Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium) }
            }
        }
    }
}

@Composable
private fun TickRow(label: String, on: Boolean, accent: Color, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).toggleable(on, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(if (on) accent else Hairline), contentAlignment = Alignment.Center) { if (on) Icon(Glyph.CHECK, Bg, 14.dp) }
        Text(label, color = if (on) Muted else Ink, fontSize = 16.sp, lineHeight = 21.sp, textDecoration = if (on) TextDecoration.LineThrough else null)
    }
}

@Composable
private fun Bar(p: Screen.Progress, accent: Color) = Labelled(p.label, "${p.percent}%", accent) {
    Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(8.dp).clip(CircleShape).background(Hairline)) {
        Box(Modifier.fillMaxWidth(p.percent / 100f).height(8.dp).clip(CircleShape).background(accent))
    }
}

/** How far an agent's own plan is. */
@Composable
internal fun Ring(part: Float, accent: Color) {
    Canvas(Modifier.size(20.dp)) {
        val w = 3.dp.toPx()
        val box = Size(size.width - w, size.height - w)
        drawArc(Hairline, 0f, 360f, false, Offset(w / 2, w / 2), box, style = Stroke(w))
        drawArc(accent, -90f, 360f * part.coerceIn(0.04f, 1f), false, Offset(w / 2, w / 2), box, style = Stroke(w, cap = StrokeCap.Round))
    }
}

/** May this agent answer with pages to fill in? With [picture] where it's offered for the first time. */
@Composable
internal fun ScreensCard(hub: Hub, vendor: String, picture: Boolean = false) {
    val set by hub.screens.set.collectAsState()
    val mine = hub.contacts().filter { it.kind == vendor }.map { it.id }
    if (mine.isEmpty() || !ScreenSwitch.fits(vendor)) return
    ScreensChoice(mine.all { set[it] ?: ScreenSwitch.AT_FIRST }, picture) { hub.screens.turn(mine, it) }
}

@Composable
internal fun ScreensChoice(on: Boolean, picture: Boolean, onChange: (Boolean) -> Unit) {
    Spacer(Modifier.height(16.dp))
    CardGroup {
        if (picture) Box(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 4.dp), contentAlignment = Alignment.Center) { LittleWatch() }
        SwitchRow("Interactive screens", "Dials, lists and buttons in its answers", on, onChange = onChange)
    }
}

/** What such a page looks like on a watch. */
@Composable
private fun LittleWatch() {
    Box(Modifier.size(128.dp).clip(CircleShape).background(Color.Black), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(128.dp)) {
            val r = size.minDimension / 2
            for (i in 0 until 12) {
                val a = 2 * PI * i / 12
                fun at(part: Float) = Offset(center.x + r * part * sin(a).toFloat(), center.y - r * part * cos(a).toFloat())
                drawLine(if (i < 4) Brand else Hairline, at(0.84f), at(0.94f), 3.dp.toPx(), StrokeCap.Round)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Guests", color = Ink, fontSize = 12.sp, lineHeight = 14.sp)
            Text("4", color = Ink, fontSize = 38.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Box(Modifier.clip(CircleShape).background(Brand).padding(horizontal = 12.dp, vertical = 2.dp)) { Text("Send", color = Bg, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}
