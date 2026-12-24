package dev.opencoms.wear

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.Markdown
import dev.opencoms.protocol.MdBlock
import dev.opencoms.protocol.MsgAgentBody
import dev.opencoms.protocol.ShortReply
import dev.opencoms.protocol.Span

/** Everything but pictures the watch can show itself; those open on the phone. */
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
private fun Line(text: AnnotatedString, color: Color = Color.White, size: Int = 15, bold: Boolean = false, center: Boolean = false) {
    Text(
        text, color = color, fontSize = size.sp, lineHeight = (size * 1.28f).sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
        textAlign = if (center) TextAlign.Center else TextAlign.Start,
    )
}

/** An answer: a sentence or two big in the middle, anything longer as a page to scroll. */
@Composable
internal fun Reply(body: MsgAgentBody, accent: Color, d: Dp, follow: Float?) {
    val blocks = remember(body.text) { Markdown.parse(body.text) }
    val plain = blocks.singleOrNull() as? MdBlock.Paragraph
    if (plain != null && body.others.isEmpty()) {
        Words(styled(plain.spans, accent), Color.White, d, follow)
        return
    }
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().verticalScroll(scroll, enabled = scroll.maxValue > 0)) {
        ReplyText(blocks, body, accent, Modifier.fillMaxWidth().padding(start = d * 0.12f, end = d * 0.12f, top = d * 0.2f, bottom = d * 0.1f))
    }
}

/** Pictures fill the screen one after the other, then the words. */
@Composable
internal fun PictureReply(pictures: List<ImageBitmap>, body: MsgAgentBody, accent: Color, d: Dp) {
    val blocks = remember(body.text) { Markdown.parse(body.text) }
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().background(Color.Black).verticalScroll(scroll, enabled = scroll.maxValue > 0)) {
        pictures.forEachIndexed { i, p ->
            // Nearly square ones fill the round screen; long ones are shown whole.
            val fills = p.width.toFloat() / p.height in 0.7f..1.5f
            Box(Modifier.fillMaxWidth().height(d), contentAlignment = Alignment.Center) {
                Image(p, "Picture ${i + 1}", Modifier.fillMaxSize(), contentScale = if (fills) ContentScale.Crop else ContentScale.Fit)
            }
        }
        if (blocks.isNotEmpty() || body.others.isNotEmpty()) {
            ReplyText(blocks, body, accent, Modifier.fillMaxWidth().padding(start = d * 0.12f, end = d * 0.12f, top = d * 0.06f, bottom = d * 0.26f))
        }
    }
}

@Composable
private fun ReplyText(blocks: List<MdBlock>, body: MsgAgentBody, accent: Color, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        for (b in blocks) Block(b, accent)
        for (a in body.others) FileLine(a, accent)
    }
}

@Composable
private fun Block(b: MdBlock, accent: Color) {
    when (b) {
        is MdBlock.Heading -> Line(styled(b.spans, accent), size = if (b.level == 1) 18 else 16, bold = true)
        is MdBlock.Paragraph -> Line(styled(b.spans, accent))
        is MdBlock.Item -> Row(Modifier.padding(start = (b.depth * 8).dp)) {
            Text(b.marker, color = accent, fontSize = 15.sp, lineHeight = 19.sp, modifier = Modifier.width(if (b.marker.length > 1) 20.dp else 13.dp))
            Line(styled(b.spans, accent))
        }
        is MdBlock.Quote -> Line(styled(b.spans, accent), Muted)
        is MdBlock.Code -> Text(
            b.text, color = Color.White, fontSize = 12.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Surface).padding(8.dp),
        )
        // No room for columns: each row becomes a small card of its own.
        is MdBlock.Table -> Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            for (row in b.rows.drop(1)) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(horizontal = 10.dp, vertical = 7.dp)) {
                    Line(styled(row[0], accent), bold = true)
                    for (c in 1 until row.size) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Line(styled(b.rows[0][c], accent), Muted, 13)
                        Line(styled(row[c], accent), size = 13)
                    }
                }
            }
        }
        MdBlock.Rule -> Box(Modifier.fillMaxWidth().height(1.dp).background(Surface))
    }
}

@Composable
private fun FileLine(a: Attachment, accent: Color) {
    val label = a.title ?: a.name ?: a.url ?: "File"
    val open = LocalOpenOnPhone.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).clickable(enabled = open != null) { open?.invoke() }.padding(horizontal = 10.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) { contentDescription = "$label. Open on phone" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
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
        Column {
            Text(label, color = Color.White, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Open on phone", color = Muted, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1)
        }
    }
}

private val Surface = Color(0xFF181D25)
