package dev.opencoms.wear

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material.PositionIndicator
import dev.opencoms.protocol.AnswerButton
import dev.opencoms.protocol.Card
import dev.opencoms.protocol.Cards
import dev.opencoms.protocol.MsgAgentBody
import kotlin.math.exp
import kotlin.math.hypot

/** Gives the dial to whatever is open. [onTurn] says whether it used the turn; if not, the dial goes to the next agent. */
internal class Dial {
    var onTurn by mutableStateOf<((Float) -> Boolean)?>(null)
}

internal val LocalDial = staticCompositionLocalOf { Dial() }

/** Opens a web page on the phone. */
internal val LocalOpenLink = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Does what a button in an answer offers. */
internal val LocalOnButton = staticCompositionLocalOf<((AnswerButton) -> Unit)?> { null }

/** Where the person is in one answer, and which picture they are looking at closely. */
internal class ViewerState {
    val scroll = ScrollState(0)
    var zoomed by mutableStateOf<Int?>(null)
        private set
    var zoom by mutableFloatStateOf(1f)
        private set
    var pan by mutableStateOf(Offset.Zero)
        private set

    fun look(picture: Int?) {
        zoomed = picture
        zoom = 1f
        pan = Offset.Zero
    }

    /** Half the picture's size on screen before zooming. */
    var half = Offset.Zero

    fun move(by: Offset, zoomBy: Float) {
        val z = (zoom * zoomBy).coerceIn(1f, MAX_ZOOM)
        val p = (pan + by) * (z / zoom)
        // At its first size all of it shows, so there is nowhere to go.
        val far = half * (z - 1f)
        zoom = z
        pan = Offset(p.x.coerceIn(-far.x, far.x), p.y.coerceIn(-far.y, far.y))
    }

    /** False when there is nothing here for the dial to do. */
    fun turn(pixels: Float): Boolean {
        when {
            zoomed != null -> move(Offset.Zero, exp(pixels / 300f))
            scroll.maxValue in 1 until Int.MAX_VALUE -> scroll.dispatchRawDelta(pixels)
            else -> return false
        }
        return true
    }

    companion object {
        const val MAX_ZOOM = 5f
    }
}

/**
 * All of an answer, over the whole screen: pictures first, each filling it, then one card
 * for each thing the agent sent. The dial scrolls, and holding still talks.
 */
@Composable
internal fun Viewer(state: ViewerState, pictures: List<Shown>, body: MsgAgentBody, accent: Color, d: Dp, onPhone: (() -> Unit)?, onBack: (() -> Unit)?) {
    val dial = LocalDial.current
    DisposableEffect(state) {
        val mine: (Float) -> Boolean = state::turn
        dial.onTurn = mine
        onDispose { if (dial.onTurn === mine) dial.onTurn = null }
    }
    BackHandler(state.zoomed != null || onBack != null) { if (state.zoomed != null) state.look(null) else onBack?.invoke() }

    val cards = remember(body.text) { Cards.of(body.text) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize().verticalScroll(state.scroll, enabled = state.scroll.maxValue > 0)) {
            pictures.forEachIndexed { i, shown ->
                val p = shown.image
                // Nearly square ones fill the round screen; long ones are shown whole.
                val fills = p.width.toFloat() / p.height in 0.7f..1.5f
                Box(Modifier.fillMaxWidth().height(d), contentAlignment = Alignment.Center) {
                    Image(p, if (shown.film != null) "Play video" else "Picture ${i + 1}", Modifier.fillMaxSize(), contentScale = if (fills) ContentScale.Crop else ContentScale.Fit)
                    if (shown.film != null) PlayMark(d)
                }
            }
            val others = body.others.filter { a -> pictures.none { it.film != null && it.film == a.id } }
            val words = cards.isNotEmpty() || others.isNotEmpty()
            Column(
                // One short thing sits in the middle of the round screen; more starts below its top edge.
                Modifier.fillMaxWidth().heightIn(min = if (pictures.isEmpty()) d else 0.dp)
                    .padding(start = d * 0.12f, end = d * 0.12f, top = d * (if (pictures.isEmpty()) 0.2f else 0.06f), bottom = d * 0.09f),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            ) {
                if (words) {
                    val alone = cards.size == 1 && others.isEmpty()
                    for (c in cards) CardView(c, accent, center = alone)
                    for (a in others) FileLine(a, accent)
                }
                if (onPhone != null) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { PhoneButton(onPhone) }
            }
        }
        PositionIndicator(state.scroll)
        state.zoomed?.let { pictures.getOrNull(it) }?.let { if (it.film != null) Film(it, accent, d, onPhone) { state.look(null) } else Closer(state, it.image, d) }
    }
}

@Composable
internal fun CardView(c: Card, accent: Color, center: Boolean) = when (c) {
    is Card.Words -> Block(c.block, accent, center)
    is Card.Link -> LinkLine(c.link, accent)
    is Card.Buttons -> ButtonList(c.buttons, accent)
    is Card.Numbers -> Bars(c, accent)
    is Card.Rows -> RowCards(c, accent)
}

/** One picture, all of it at first, corners too. The dial or two fingers zoom, a finger moves it. */
@Composable
private fun Closer(state: ViewerState, p: ImageBitmap, d: Dp) {
    // The circle around its corners is the size of the screen.
    val round = hypot(p.width.toFloat(), p.height.toFloat())
    val w = p.width / round
    val h = p.height / round
    Box(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(p) {
            state.half = Offset(size.width * w / 2, size.height * h / 2)
            detectTransformGestures { _, pan, zoom, _ -> state.move(pan, zoom) }
        },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            p, "Picture, larger",
            Modifier.fillMaxWidth(w).height(d * h).graphicsLayer {
                scaleX = state.zoom
                scaleY = state.zoom
                translationX = state.pan.x
                translationY = state.pan.y
            },
            contentScale = ContentScale.Fit,
        )
    }
}
