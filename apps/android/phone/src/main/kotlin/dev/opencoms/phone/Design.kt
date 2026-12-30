package dev.opencoms.phone

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** Colours and shared controls for every phone screen. */
internal val Bg = Color(0xFF0E1116)
internal val Card = Color(0xFF181D25)
/** A menu over cards. */
internal val Raised = Color(0xFF222936)
internal val Hairline = Color(0xFF262D38)
internal val Ink = Color(0xFFF3F5F8)
internal val Muted = Color(0xFF9DA7B6)
internal val Good = Color(0xFF68D391)
internal val Warn = Color(0xFFF6AD55)
internal val Bad = Color(0xFFFC8181)
internal val Brand = Color(0xFF7DD3FC)

private val CardShape = RoundedCornerShape(20.dp)

/** "0.1.95-dev" shows as "0.1.95", the same number as in the download's file name. Shown in Settings only. */
internal val versionLabel = BuildConfig.VERSION_NAME.removeSuffix("-dev")

// ---------------------------------------------------------------- layout

/** Space between the edge of the screen and what's on it. */
internal val PageEdge = 20.dp

/**
 * Same bar on every screen: the way back or the menu, the title right after it, and what
 * can be done here at the end. The title wraps before it would touch either side.
 * One that can be changed shows a pencil.
 */
@Composable
internal fun TopBar(title: String, left: @Composable () -> Unit = {}, right: @Composable () -> Unit = {}, onTitle: (() -> Unit)? = null) {
    Layout(
        contents = listOf(
            left,
            {
                Row(
                    if (onTitle == null) Modifier else Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Rename", onClick = onTitle).heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        title, color = Ink, fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.01).em,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                    if (onTitle != null) Icon(Glyph.PENCIL, Muted, 16.dp, Modifier.padding(start = 8.dp).size(16.dp).semantics { contentDescription = "Rename" })
                }
            },
            right,
        ),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    ) { (l, t, r), limits ->
        val loose = limits.copy(minWidth = 0, minHeight = 0)
        val start = l.map { it.measure(loose) }
        val end = r.map { it.measure(loose) }
        val gap = 4.dp.roundToPx()
        val from = (start.maxOfOrNull { it.width } ?: 0).let { if (it > 0) it + gap else 0 }
        val to = limits.maxWidth - (end.maxOfOrNull { it.width } ?: 0).let { if (it > 0) it + gap else 0 }
        val name = t.first().measure(loose.copy(maxWidth = (to - from).coerceAtLeast(0)))
        val height = maxOf(56.dp.roundToPx(), name.height, (start + end).maxOfOrNull { it.height } ?: 0)
        layout(limits.maxWidth, height) {
            start.forEach { it.placeRelative(0, (height - it.height) / 2) }
            end.forEach { it.placeRelative(limits.maxWidth - it.width, (height - it.height) / 2) }
            name.placeRelative(from, (height - name.height) / 2)
        }
    }
}

/** The arrow stands at the screen's edge, outside the column the page's text lines up with. */
@Composable
internal fun BackButton(onBack: () -> Unit) {
    val reach = 56.dp
    Box(
        Modifier.layout { it, limits ->
            val p = it.measure(limits)
            // takes only the room that's left of the page's edge
            layout(p.width - PageEdge.roundToPx(), p.height) { p.placeRelative(-PageEdge.roundToPx(), 0) }
        }.size(reach).clip(CircleShape).clickable(onClickLabel = "Back", onClick = onBack).semantics { contentDescription = "Back" },
        contentAlignment = Alignment.Center,
    ) { Icon(Glyph.BACK, Ink, 30.dp) }
}

/**
 * Top bar, scrolling middle, and the main action pinned at the bottom where a thumb reaches it.
 * [centered] is for a page that says one thing: it stands in the middle of the room there is.
 * Without a [title], the page's own heading says where you are.
 */
@Composable
internal fun Page(
    onBack: (() -> Unit)? = null,
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    title: String = "",
    right: @Composable () -> Unit = {},
    centered: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        TopBar(title, left = { if (onBack != null) BackButton(onBack) }, right = right)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = if (centered) Alignment.Center else Alignment.TopCenter) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), content = content)
        }
        if (bottom != null) {
            Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, content = bottom)
        }
    }
}

@Composable
internal fun Heading(title: String, hint: String? = null) {
    Text(
        title, color = Ink, fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.01).em,
        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
    )
    if (!hint.isNullOrEmpty()) {
        Spacer(Modifier.height(6.dp))
        Text(hint, color = Muted, fontSize = 15.sp, lineHeight = 21.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

/** One line of help under the title. */
@Composable
internal fun Lead(text: String) {
    Text(text, color = Muted, fontSize = 16.sp, lineHeight = 23.sp, modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 20.dp))
}

/** Where you are in a flow: short bars, the finished ones filled. */
@Composable
internal fun Progress(index: Int, total: Int, color: Color = Brand) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp).semantics { contentDescription = "Step ${index + 1} of $total" },
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        for (i in 0 until total) {
            val w by animateDpAsState(if (i == index) 28.dp else 14.dp, label = "w")
            val c by animateColorAsState(if (i <= index) color else Hairline, label = "c")
            Box(Modifier.size(w, 4.dp).clip(CircleShape).background(c))
        }
    }
}

// ---------------------------------------------------------------- controls

@Composable
internal fun BigButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp), shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Brand, contentColor = Bg, disabledContainerColor = Card, disabledContentColor = Muted,
        ),
    ) { Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
internal fun QuietButton(text: String, color: Color = Muted, onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text(text, color = color, fontSize = 15.sp, textAlign = TextAlign.Center) }
}

/** Something else that can be done here: quieter than the page's main button, but clearly a button. */
@Composable
internal fun SoftButton(text: String, modifier: Modifier = Modifier, glyph: Glyph? = null, color: Color = Ink, fill: Color = Card, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 48.dp).clip(CircleShape).background(fill).clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (glyph != null) {
            Icon(glyph, color, 18.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = color, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 48dp tap target, 22dp drawing. */
@Composable
internal fun IconButton(glyph: Glyph, label: String, onClick: () -> Unit, dot: Color? = null) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = label, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(glyph, Ink, 22.dp)
        if (dot != null) {
            Box(Modifier.align(Alignment.TopEnd).padding(top = 9.dp, end = 9.dp).size(12.dp).clip(CircleShape).background(Bg).padding(2.dp).clip(CircleShape).background(dot))
        }
    }
}

/** Rows that belong together share one card, split by hairlines. */
@Composable
internal fun CardGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(CardShape).background(Card), content = content)
}

@Composable
internal fun RowDivider(start: Dp = 72.dp) {
    Box(Modifier.fillMaxWidth().padding(start = start).height(1.dp).background(Hairline))
}

@Composable
internal fun ListRow(
    title: String, detail: String? = null, onClick: () -> Unit, highlight: Color? = null,
    leading: (@Composable () -> Unit)? = null, below: (@Composable () -> Unit)? = null, trailing: @Composable RowScope.() -> Unit,
) {
    val bg by animateColorAsState(highlight?.copy(alpha = 0.12f) ?: Color.Transparent, label = "row")
    Row(
        Modifier.fillMaxWidth().background(bg).clickable(onClick = onClick).heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { leading() }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
            below?.invoke()
        }
        Spacer(Modifier.width(8.dp))
        trailing()
    }
}

/** A row's icon. All of them stand on the same small tile, so a list has one clear edge. */
@Composable
internal fun Tile(glyph: Glyph, color: Color = Ink) {
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(if (color == Ink) Hairline else color.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) { Icon(glyph, color, 20.dp) }
}

/** Round tick, filled when chosen. */
@Composable
internal fun Tick(on: Boolean) {
    val fill by animateColorAsState(if (on) Brand else Color.Transparent, label = "tick")
    Box(
        Modifier.size(24.dp).clip(CircleShape).background(fill).border(1.5.dp, if (on) Brand else Muted.copy(alpha = 0.6f), CircleShape),
        contentAlignment = Alignment.Center,
    ) { if (on) Icon(Glyph.CHECK, Bg, 14.dp) }
}

@Composable
internal fun Pill(text: String, color: Color) {
    Text(
        text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(CircleShape).background(color.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

// ---------------------------------------------------------------- icons

internal enum class Glyph { BACK, NEXT, CHECK, PLUS, SEND, PLAY, PAUSE, WATCH, PHONE, MENU, COPY, BARS, INBOX, CLOSE, CAMERA, PICTURE, FILE, LINK, SHARE, AGAIN, MIC, COMPUTER, RECORD, PIN, MORE, PENCIL, GRID, CODE, STOP, DRAG, COG }

/** Line icons on a 24-unit grid, one stroke weight. */
@Composable
internal fun Icon(glyph: Glyph, color: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { drawGlyph(glyph, color) }
}

private fun DrawScope.drawGlyph(g: Glyph, color: Color) {
    val u = size.minDimension / 24f
    val line = Stroke(2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun poly(vararg p: Float, close: Boolean = false) = Path().apply {
        moveTo(p[0] * u, p[1] * u)
        for (i in 2 until p.size step 2) lineTo(p[i] * u, p[i + 1] * u)
        if (close) close()
    }
    fun box(x: Float, y: Float, w: Float, h: Float, r: Float) =
        drawRoundRect(color, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(r * u), style = line)
    when (g) {
        Glyph.BACK -> drawPath(poly(15f, 5f, 8f, 12f, 15f, 19f), color, style = line)
        Glyph.NEXT -> drawPath(poly(9f, 5f, 16f, 12f, 9f, 19f), color, style = line)
        Glyph.CHECK -> drawPath(poly(5f, 12.5f, 10f, 17.5f, 19f, 7f), color, style = Stroke(3f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
        Glyph.PLUS -> {
            drawPath(poly(12f, 5f, 12f, 19f), color, style = line)
            drawPath(poly(5f, 12f, 19f, 12f), color, style = line)
        }
        Glyph.SEND -> {
            drawPath(poly(12f, 20f, 12f, 4.5f), color, style = line)
            drawPath(poly(5.5f, 11f, 12f, 4.5f, 18.5f, 11f), color, style = line)
        }
        Glyph.PLAY -> drawPath(poly(7f, 4.5f, 19.5f, 12f, 7f, 19.5f, close = true), color, style = Fill)
        Glyph.STOP -> drawRoundRect(color, Offset(5.5f * u, 5.5f * u), Size(13f * u, 13f * u), CornerRadius(3f * u))
        Glyph.PAUSE -> {
            drawPath(poly(6.5f, 5f, 10f, 5f, 10f, 19f, 6.5f, 19f, close = true), color, style = Fill)
            drawPath(poly(14f, 5f, 17.5f, 5f, 17.5f, 19f, 14f, 19f, close = true), color, style = Fill)
        }
        Glyph.WATCH -> {
            drawCircle(color, 6.5f * u, Offset(12f * u, 12f * u), style = line)
            drawPath(poly(8.6f, 5.8f, 9.4f, 2f, 14.6f, 2f, 15.4f, 5.8f), color, style = line)
            drawPath(poly(8.6f, 18.2f, 9.4f, 22f, 14.6f, 22f, 15.4f, 18.2f), color, style = line)
            drawPath(poly(12f, 9.5f, 12f, 12f, 13.8f, 13.2f), color, style = line)
        }
        Glyph.PHONE -> {
            box(6.5f, 2.5f, 11f, 19f, 2.5f)
            drawPath(poly(11f, 18f, 13f, 18f), color, style = line)
        }
        Glyph.MENU -> for (y in listOf(6f, 12f, 18f)) drawPath(poly(3.5f, y, 20.5f, y), color, style = line)
        Glyph.BARS -> for ((x, y) in listOf(6f to 13f, 12f to 5f, 18f to 9f)) drawPath(poly(x, 19f, x, y), color, style = line)
        Glyph.INBOX -> {
            drawPath(poly(3.5f, 13f, 6.5f, 5f, 17.5f, 5f, 20.5f, 13f, 20.5f, 19f, 3.5f, 19f, close = true), color, style = line)
            drawPath(poly(3.5f, 13f, 8.5f, 13f, 10f, 15.5f, 14f, 15.5f, 15.5f, 13f, 20.5f, 13f), color, style = line)
        }
        Glyph.CLOSE -> {
            drawPath(poly(5.5f, 5.5f, 18.5f, 18.5f), color, style = line)
            drawPath(poly(18.5f, 5.5f, 5.5f, 18.5f), color, style = line)
        }
        Glyph.CAMERA -> {
            drawPath(poly(3f, 7.5f, 7.5f, 7.5f, 9f, 4.5f, 15f, 4.5f, 16.5f, 7.5f, 21f, 7.5f, 21f, 19.5f, 3f, 19.5f, close = true), color, style = line)
            drawCircle(color, 3.5f * u, Offset(12f * u, 13f * u), style = line)
        }
        Glyph.PICTURE -> {
            box(3f, 4.5f, 18f, 15f, 2.5f)
            drawPath(poly(4f, 17.5f, 9f, 11.5f, 13f, 16f, 15.5f, 13.5f, 20f, 17.5f), color, style = line)
            drawCircle(color, 1.4f * u, Offset(15.5f * u, 9f * u))
        }
        Glyph.FILE -> {
            drawPath(poly(5.5f, 3f, 14f, 3f, 18.5f, 7.5f, 18.5f, 21f, 5.5f, 21f, close = true), color, style = line)
            drawPath(poly(9f, 12f, 15f, 12f), color, style = line)
            drawPath(poly(9f, 16f, 13f, 16f), color, style = line)
        }
        Glyph.LINK -> {
            drawPath(poly(7f, 17f, 17f, 7f), color, style = line)
            drawPath(poly(9f, 7f, 17f, 7f, 17f, 15f), color, style = line)
        }
        Glyph.SHARE -> {
            drawPath(poly(12f, 14.5f, 12f, 3f), color, style = line)
            drawPath(poly(7.5f, 7.5f, 12f, 3f, 16.5f, 7.5f), color, style = line)
            drawPath(poly(5f, 12f, 5f, 20.5f, 19f, 20.5f, 19f, 12f), color, style = line)
        }
        Glyph.AGAIN -> {
            drawArc(color, -60f, 300f, false, Offset(4.5f * u, 4.5f * u), Size(15f * u, 15f * u), style = line)
            drawPath(poly(11.5f, 2.5f, 15.8f, 5.6f, 11.8f, 9f), color, style = line)
        }
        Glyph.MIC -> {
            box(8.5f, 2.5f, 7f, 12f, 3.5f)
            drawArc(color, 0f, 180f, false, Offset(5f * u, 4.5f * u), Size(14f * u, 14f * u), style = line)
            drawPath(poly(12f, 18.5f, 12f, 21.5f), color, style = line)
        }
        Glyph.RECORD -> {
            drawCircle(color, 9f * u, Offset(12f * u, 12f * u), style = line)
            drawCircle(color, 4.5f * u, Offset(12f * u, 12f * u))
        }
        Glyph.PIN -> {
            drawArc(color, 150f, 240f, false, Offset(5f * u, 2.5f * u), Size(14f * u, 14f * u), style = line)
            drawPath(poly(5.94f, 13f, 12f, 21.5f, 18.06f, 13f), color, style = line)
            drawCircle(color, 2.2f * u, Offset(12f * u, 9.5f * u))
        }
        Glyph.COG -> {
            drawCircle(color, 3f * u, Offset(12f * u, 12f * u), style = line)
            drawCircle(color, 6.6f * u, Offset(12f * u, 12f * u), style = line)
            for (i in 0..7) {
                val a = Math.toRadians(i * 45.0 + 22.5)
                val (x, y) = kotlin.math.cos(a).toFloat() to kotlin.math.sin(a).toFloat()
                drawLine(color, Offset((12f + 6.8f * x) * u, (12f + 6.8f * y) * u), Offset((12f + 9.4f * x) * u, (12f + 9.4f * y) * u), 3f * u, StrokeCap.Round)
            }
        }
        Glyph.DRAG -> for (x in listOf(8.5f, 15.5f)) for (y in listOf(6f, 12f, 18f)) drawCircle(color, 1.6f * u, Offset(x * u, y * u))
        Glyph.MORE -> for (x in listOf(5f, 12f, 19f)) drawCircle(color, 1.8f * u, Offset(x * u, 12f * u))
        Glyph.GRID -> for (x in listOf(7.5f, 16.5f)) for (y in listOf(7.5f, 16.5f)) drawCircle(color, 3f * u, Offset(x * u, y * u), style = line)
        Glyph.CODE -> {
            drawPath(poly(7.5f, 6.5f, 2.5f, 12f, 7.5f, 17.5f), color, style = line)
            drawPath(poly(16.5f, 6.5f, 21.5f, 12f, 16.5f, 17.5f), color, style = line)
            drawPath(poly(13.5f, 5f, 10.5f, 19f), color, style = line)
        }
        Glyph.PENCIL -> {
            drawPath(poly(4f, 20f, 5f, 15.5f, 16f, 4.5f, 19.5f, 8f, 8.5f, 19f, close = true), color, style = line)
            drawPath(poly(13.5f, 7f, 17f, 10.5f), color, style = line)
        }
        Glyph.COMPUTER -> {
            box(4.5f, 4.5f, 15f, 11f, 2f)
            drawPath(poly(2f, 19.5f, 22f, 19.5f), color, style = line)
        }
        Glyph.COPY -> {
            box(9f, 9f, 11f, 11f, 2.5f)
            drawPath(poly(5f, 15f, 4f, 15f, 4f, 4f, 15f, 4f, 15f, 5f), color, style = line)
        }
    }
}
