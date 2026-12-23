package dev.opencoms.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opencoms.protocol.Markdown
import dev.opencoms.protocol.MdBlock
import dev.opencoms.protocol.Span

private fun styled(spans: List<Span>, accent: Color): AnnotatedString = buildAnnotatedString {
    for (s in spans) {
        val look = SpanStyle(
            fontWeight = if (s.bold) FontWeight.SemiBold else null,
            fontStyle = if (s.italic) FontStyle.Italic else null,
            fontFamily = if (s.code) FontFamily.Monospace else null,
            fontSize = if (s.code) 14.sp else androidx.compose.ui.unit.TextUnit.Unspecified,
            background = if (s.code) Color(0x14FFFFFF) else Color.Unspecified,
            textDecoration = if (s.strike) TextDecoration.LineThrough else null,
        )
        val url = s.link
        if (url == null) withStyle(look) { append(s.text) }
        else withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = accent)))) { withStyle(look) { append(s.text) } }
    }
}

/** Markdown the way a chat shows it. */
@Composable
internal fun RichText(md: String, accent: Color, modifier: Modifier = Modifier) {
    val blocks = remember(md) { Markdown.parse(md) }
    Column(modifier) {
        blocks.forEachIndexed { i, b ->
            val gap = when {
                i == 0 -> 0.dp
                b is MdBlock.Heading -> 14.dp
                b is MdBlock.Item && blocks[i - 1] is MdBlock.Item -> 4.dp
                else -> 8.dp
            }
            Box(Modifier.padding(top = gap)) { Block(b, accent) }
        }
    }
}

@Composable
private fun Words(spans: List<Span>, accent: Color, color: Color = Ink, size: Int = 16, bold: Boolean = false) {
    val text = remember(spans, accent) { styled(spans, accent) }
    Text(text, color = color, fontSize = size.sp, lineHeight = (size * 1.375f).sp, fontWeight = if (bold) FontWeight.SemiBold else null)
}

@Composable
private fun Block(b: MdBlock, accent: Color) {
    when (b) {
        is MdBlock.Heading -> Words(b.spans, accent, size = when (b.level) { 1 -> 21; 2 -> 19; else -> 17 }, bold = true)
        is MdBlock.Paragraph -> Words(b.spans, accent)
        is MdBlock.Item -> Row(Modifier.padding(start = (b.depth * 16).dp)) {
            Text(b.marker, color = Muted, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.width(if (b.marker.length > 2) 30.dp else 20.dp))
            Words(b.spans, accent)
        }
        is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(Hairline))
            Box(Modifier.padding(start = 12.dp)) { Words(b.spans, accent, Muted) }
        }
        is MdBlock.Code -> Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Bg).horizontalScroll(rememberScrollState()).padding(12.dp),
        ) { Text(b.text, color = Ink, fontSize = 13.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace, softWrap = false) }
        is MdBlock.Table -> Grid(b, accent)
        MdBlock.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(Hairline))
    }
}

/** Columns as wide as their words, up to a point; wider than the screen scrolls sideways. */
@Composable
private fun Grid(t: MdBlock.Table, accent: Color) {
    val widths = remember(t) {
        t.rows[0].indices.map { c -> (t.rows.maxOf { r -> r[c].sumOf { it.text.length } } * 8 + 20).coerceIn(44, 190).dp }
    }
    Column(Modifier.horizontalScroll(rememberScrollState())) {
        t.rows.forEachIndexed { i, row ->
            if (i > 0) Box(Modifier.width(widths.fold(0.dp) { a, w -> a + w }).height(1.dp).background(Hairline))
            Row(Modifier.padding(vertical = 7.dp), horizontalArrangement = Arrangement.Start) {
                row.forEachIndexed { c, cell ->
                    Box(Modifier.width(widths[c]).padding(end = 12.dp)) { Words(cell, accent, if (i == 0) Muted else Ink, 14, bold = i == 0) }
                }
            }
        }
    }
}
