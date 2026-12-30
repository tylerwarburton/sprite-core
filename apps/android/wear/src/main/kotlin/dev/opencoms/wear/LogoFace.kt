package dev.opencoms.wear

import android.content.res.Resources
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.AiBrand
import dev.opencoms.ui.NameTag
import dev.opencoms.ui.faceRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** The colour for text and dots on top of [LogoFace]. */
internal fun faceInk(brand: AiBrand): Color = brand.mark?.face?.let { Color(it.ink) }
    ?: if (Color(brand.accent).luminance() > 0.35f) Color(0xFF15161A) else Color.White

/** The start screen: the whole watch face is the agent's logo. [d] = the screen's height. */
@Composable
internal fun LogoFace(brand: AiBrand, d: Dp) {
    val round = LocalConfiguration.current.isScreenRound
    val mark = brand.mark
    val image = mark?.let { faceRes(it.id) }
    val shape = if (round) Modifier.clip(CircleShape) else Modifier
    if (mark?.face != null && image != null) {
        Box(Modifier.fillMaxSize().then(shape).background(Color(mark.face!!.surface))) {
            Image(FaceImages.of(LocalContext.current.resources, image), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            // Below this it is a small picture, not the whole screen.
            if (d >= 150.dp) NameTag(brand, d * 0.06f, Modifier.align(Alignment.Center).offset(y = d * 0.265f))
        }
        return
    }
    // No official logo: the name's letters on the agent's own colour.
    val accent = Color(brand.accent)
    val text = brand.badgeText
    Box(Modifier.fillMaxSize().then(shape), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.verticalGradient(listOf(lerp(accent, Color.White, 0.12f), lerp(accent, Color.Black, 0.12f))))
        }
        val part = when (text.length) { 1 -> 0.56f; 2 -> 0.42f; else -> 0.3f }
        Text(
            text, color = faceInk(brand), fontWeight = FontWeight.SemiBold, maxLines = 1,
            fontSize = with(LocalDensity.current) { (d * part).toSp() }, modifier = Modifier.offset(y = -d * 0.06f),
        )
    }
}

/** The logos, ready to draw. Unpacking one takes longer than a frame, so that can't wait until its page comes by. About 1 MB each. */
internal object FaceImages {
    private val ready = ConcurrentHashMap<Int, ImageBitmap>()

    fun of(res: Resources, id: Int): ImageBitmap = ready.getOrPut(id) { ImageBitmap.imageResource(res, id).apply { prepareToDraw() } }

    suspend fun load(res: Resources, brands: List<AiBrand>) = withContext(Dispatchers.Default) {
        val ids = brands.mapNotNull { b -> b.mark?.takeIf { it.face != null }?.let { faceRes(it.id) } }.distinct()
        ready.keys.retainAll(ids.toSet())
        ids.forEach { of(res, it) }
    }
}
