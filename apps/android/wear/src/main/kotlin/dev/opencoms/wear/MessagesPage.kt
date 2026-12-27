package dev.opencoms.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.MsgAgentBody
import kotlinx.serialization.Serializable
import kotlin.math.cos
import kotlin.math.sin

/** Something an agent said while the person was elsewhere. It waits on the first page until it's opened. */
@Serializable
data class WaitingMessage(val agent: String, val body: MsgAgentBody)

/** Where a logo's middle goes and how big it is, all as parts of the screen, from its middle. */
internal data class Spot(val x: Float, val y: Float, val size: Float)

/** Round logos close together, like the bubbles of an app grid. The first one is in the middle, or at the top. */
internal fun bubbles(count: Int): List<Spot> = when {
    count <= 0 -> emptyList()
    count == 1 -> listOf(Spot(0f, -0.04f, 0.5f))
    count == 2 -> listOf(Spot(-0.21f, -0.03f, 0.36f), Spot(0.21f, -0.03f, 0.36f))
    count == 3 -> listOf(Spot(0f, -0.24f, 0.3f), Spot(-0.2f, 0.11f, 0.3f), Spot(0.2f, 0.11f, 0.3f))
    count == 4 -> listOf(-0.21f, 0.14f).flatMap { y -> listOf(Spot(-0.17f, y, 0.26f), Spot(0.17f, y, 0.26f)) }
    count <= 7 -> listOf(Spot(0f, 0f, 0.26f)) + ring(count - 1, 0.29f, 0.26f)
    else -> (listOf(Spot(0f, 0f, 0.17f)) + ring(6, 0.19f, 0.17f) + ring((count - 7).coerceAtMost(MOST - 7), 0.375f, 0.17f)).take(count)
}

private const val MOST = 19

private fun ring(n: Int, r: Float, size: Float) = List(n) { i ->
    val a = Math.toRadians(-90.0 + i * 360.0 / n)
    Spot(r * cos(a).toFloat(), r * sin(a).toFloat(), size)
}

/** The first page, only there while something waits: the logo of everyone who left a message and how many, the newest first. */
@Composable
internal fun MessagesPage(from: List<Pair<Contact, Int>>, onOpen: (Contact) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val d = maxHeight
        val spots = bubbles(from.size)
        from.zip(spots).forEach { (sender, spot) ->
            val (contact, count) = sender
            val size = d * spot.size
            Box(Modifier.offset(d * spot.x, d * spot.y), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(size).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Open") { onOpen(contact) }
                        .semantics { contentDescription = "Message from ${contact.name}" },
                ) {
                    Box(Modifier.fillMaxSize().padding(size * 0.03f).clip(CircleShape).background(Color(0xFF181D25))) { LogoFace(Brands.of(contact.kind, contact.name), size) }
                    // keeps dark logos visible on black
                    Box(Modifier.fillMaxSize().padding(size * 0.03f).border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape))
                    Box(Modifier.align(Alignment.TopEnd)) { CountBadge(count, (d * 0.105f).coerceAtMost(size * 0.42f)) }
                }
                // Two agents can share a logo. With more of them there's no room for names.
                if (from.size <= 4) Column(Modifier.offset(y = size / 2 + d * 0.045f)) {
                    Text(
                        contact.name, color = Color.White, fontSize = with(LocalDensity.current) { (d * 0.053f).toSp() }, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = if (from.size == 1) d * 0.6f else d * 0.33f),
                    )
                }
            }
        }
    }
}
