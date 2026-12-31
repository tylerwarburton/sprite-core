package dev.opencoms.wear

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.AnswerButton
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.Card
import dev.opencoms.protocol.MdBlock
import dev.opencoms.protocol.MsgAgentBody
import dev.opencoms.protocol.ShortReply
import dev.opencoms.protocol.Span
import dev.opencoms.protocol.WebLink

/** Everything but pictures. These open on the phone, except short videos (see Films.kt). */
internal val MsgAgentBody.others: List<Attachment> get() = attachments.orEmpty().filter { it.kind != "image" }

private fun styled(spans: List<Span>, accent: Color): AnnotatedString = buildAnnotatedString {
    for (s in spans) withStyle(
        SpanStyle(
            color = if (s.link != null) accent else Color.Unspecified,
            fontWeight = if (s.bold) FontWeight.Bold else null,
            fontStyle = if (s.italic) FontStyle.Italic else null,
            fontFamily = if (s.code) FontFamily.Monospace else null,
            textDecoration = if (s.strike) TextDecoration.LineThrough else null,
        ),
    ) { append(if (s.link != null) ShortReply.withoutAddresses(s.text) else s.text) }
}

@Composable
private fun Line(text: AnnotatedString, color: Color = Color.White, size: Int = 16, bold: Boolean = false, center: Boolean = false) {
    Text(
        text, color = color, fontSize = size.sp, lineHeight = (size * 1.28f).sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
        textAlign = if (center) TextAlign.Center else TextAlign.Start,
    )
}

@Composable
internal fun Block(b: MdBlock, accent: Color, center: Boolean = false) {
    when (b) {
        is MdBlock.Heading -> Line(styled(b.spans, accent), size = if (b.level == 1) 19 else 17, bold = true)
        is MdBlock.Paragraph -> if (center) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Line(styled(b.spans, accent), center = true) } else Line(styled(b.spans, accent))
        is MdBlock.Item -> Row(Modifier.padding(start = (b.depth * 8).dp)) {
            Text(b.marker, color = accent, fontSize = 16.sp, lineHeight = 20.sp, modifier = Modifier.width(if (b.marker.length > 1) 20.dp else 13.dp))
            Line(styled(b.spans, accent))
        }
        is MdBlock.Quote -> Line(styled(b.spans, accent), Muted)
        is MdBlock.Code -> CodeLines(b.text)
        // Tables come as cards of their own (Cards).
        is MdBlock.Table -> Unit
        is MdBlock.Buttons -> Unit
        MdBlock.Rule -> Box(Modifier.fillMaxWidth().height(1.dp).background(CardGray))
    }
}

/** The start of it. Nobody reads a program on a watch, so a longer one goes to the phone. */
@Composable
private fun CodeLines(code: String) {
    val lines = remember(code) { code.lines() }
    val open = LocalOpenOnPhone.current?.takeIf { lines.size > CODE_LINES }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CardGray).clickable(enabled = open != null, onClickLabel = "Open on phone") { open?.invoke() }.padding(8.dp)) {
        Text(lines.take(CODE_LINES).joinToString("\n"), color = Color.White, fontSize = 12.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace)
        if (lines.size > CODE_LINES) Text("…", color = Muted, fontSize = 14.sp, lineHeight = 14.sp)
    }
}

private const val CODE_LINES = 8

/** Amounts as bars, so the biggest is clear at a glance. */
@Composable
internal fun Bars(n: Card.Numbers, accent: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (n.title.isNotEmpty()) Text(n.title, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        for (r in n.rows) Column(Modifier.semantics(mergeDescendants = true) {}) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(r.name, Modifier.weight(1f), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(r.shown, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            Box(Modifier.padding(top = 2.dp).fillMaxWidth().height(6.dp).clip(CircleShape).background(CardGray)) {
                Box(Modifier.fillMaxWidth(r.part).height(6.dp).clip(CircleShape).background(accent))
            }
        }
    }
}

/** No room for columns: each row becomes a small card of its own. */
@Composable
internal fun RowCards(t: Card.Rows, accent: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        for (row in t.rows) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardGray).padding(horizontal = 10.dp, vertical = 7.dp)) {
                Line(styled(row[0], accent), bold = true)
                for (c in 1 until row.size) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Line(styled(t.header[c], accent), Muted, 13)
                    Line(styled(row[c], accent), size = 13)
                }
            }
        }
    }
}

/** A page to open on the phone. Its site always shows, because an agent can call a link anything. */
@Composable
internal fun LinkLine(link: WebLink, accent: Color) {
    val open = LocalOpenLink.current
    Tappable(link.label.ifEmpty { link.site }, link.site.takeIf { link.label.isNotEmpty() }, open?.let { { it(link.url) } }) { PhoneIcon(accent, 18.dp) }
}

@Composable
internal fun FileLine(a: Attachment, accent: Color) {
    Tappable(a.title ?: a.name ?: a.url ?: "File", "Open on phone", LocalOpenOnPhone.current) {
        Canvas(Modifier.size(18.dp)) {
            val u = size.minDimension / 24f
            val line = Stroke(2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val page = Path().apply {
                moveTo(5.5f * u, 3f * u)
                for ((x, y) in listOf(14f to 3f, 18.5f to 7.5f, 18.5f to 21f, 5.5f to 21f)) lineTo(x * u, y * u)
                close()
            }
            drawPath(page, accent, style = line)
        }
    }
}

/** What an answer offers to do: ready answers as pills, the rest with what a tap will really use. */
@Composable
internal fun ButtonList(buttons: List<AnswerButton>, accent: Color) {
    val on = LocalOnButton.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (b in buttons) when (b) {
            is AnswerButton.Reply -> Box(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(accent).clickable(enabled = on != null, onClickLabel = "Send") { on?.invoke(b) }.padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) { Text(b.label, color = OnAccent, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) }
            is AnswerButton.Timer -> Tappable(b.label, b.detail, on?.let { { it(b) } }, "Start timer") { Sign(accent) { clock(it) } }
            is AnswerButton.Call -> Tappable(b.label, b.detail, on?.let { { it(b) } }, "Call") { Sign(accent) { handset(it) } }
            is AnswerButton.Place -> Tappable(b.label, b.detail, on?.let { { it(b) } }, "Open map") { Sign(accent) { pin(it) } }
        }
    }
}

/** Dark words on the agent's color, which is always a light one here. */
internal val OnAccent = Color(0xFF0E1116)

/** A drawing on a 24 by 24 grid. */
@Composable
private fun Sign(color: Color, path: Path.(Float) -> Unit) {
    Canvas(Modifier.size(20.dp)) {
        val u = size.minDimension / 24f
        drawPath(Path().apply { path(u) }, color, style = Stroke(2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private fun Path.clock(u: Float) {
    addOval(Rect(4f * u, 5f * u, 20f * u, 21f * u))
    moveTo(12f * u, 9f * u); lineTo(12f * u, 13f * u); lineTo(14.5f * u, 15f * u)
    moveTo(9.5f * u, 2f * u); lineTo(14.5f * u, 2f * u)
}

private fun Path.pin(u: Float) {
    moveTo(12f * u, 21f * u)
    cubicTo(8f * u, 17f * u, 5f * u, 13.5f * u, 5f * u, 10f * u)
    cubicTo(5f * u, 0.7f * u, 19f * u, 0.7f * u, 19f * u, 10f * u)
    cubicTo(19f * u, 13.5f * u, 16f * u, 17f * u, 12f * u, 21f * u)
    close()
    addOval(Rect(9.7f * u, 7.7f * u, 14.3f * u, 12.3f * u))
}

private fun Path.handset(u: Float) {
    moveTo(5f * u, 4f * u); lineTo(9f * u, 4f * u); lineTo(10.5f * u, 9f * u); lineTo(8f * u, 10.5f * u)
    quadraticTo(9.8f * u, 14.2f * u, 13.5f * u, 16f * u)
    lineTo(15f * u, 13.5f * u); lineTo(20f * u, 15f * u); lineTo(20f * u, 19f * u)
    quadraticTo(20f * u, 21f * u, 18f * u, 21f * u)
    cubicTo(10f * u, 20.5f * u, 3.5f * u, 14f * u, 3f * u, 6f * u)
    quadraticTo(3f * u, 4f * u, 5f * u, 4f * u)
    close()
}

/** Something a tap opens. */
@Composable
private fun Tappable(label: String, under: String?, onClick: (() -> Unit)?, does: String = "Open on phone", icon: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp)).background(CardGray).clickable(enabled = onClick != null) { onClick?.invoke() }.padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) { contentDescription = listOfNotNull(label, under, does).distinct().joinToString(". ") },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        icon()
        Column {
            Text(label, color = Color.White, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (under != null) Text(under, color = Muted, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal val CardGray = Color(0xFF181D25)
