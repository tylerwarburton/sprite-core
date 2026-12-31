package dev.opencoms.phone

import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.FileShelf
import dev.opencoms.protocol.Markdown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal const val TILE_PX = 800
internal const val FULL_PX = 2048

private val Attachment.isVisual get() = kind == "image" || kind == "video"
private val Attachment.label get() = title ?: name ?: url ?: "File"

/** Text that reads better here than in another app. */
internal fun readsHere(a: Attachment): Boolean {
    val mime = a.mime ?: ChatFiles.mimeOf(a.name.orEmpty())
    return (mime == "text/markdown" || mime == "text/plain") && (a.size ?: 0) <= 300 * 1024
}

internal fun sizeLabel(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "${bytes / 1024 / 1024} MB"
}

/** The file once it's here, and how getting it goes. */
@Composable
private fun rememberFile(files: ChatFiles, a: Attachment): Pair<File?, FileShelf.Fetch?> {
    val states by files.shelf.state.collectAsStateWithLifecycle()
    val state = states[a.id]
    return remember(a, state) { files.shelf.file(a) } to state
}

@Composable
private fun rememberPicture(file: File?, side: Int): ImageBitmap? {
    if (file == null) return null
    val got by produceState(Pictures.ready(file, side), file, side) {
        if (value == null) value = withContext(Dispatchers.IO) { Pictures.load(file, side) }
    }
    return got
}

/** One picture, as wide as there is room. Nothing while it isn't here. */
@Composable
internal fun PictureOf(files: ChatFiles, a: Attachment, modifier: Modifier) {
    val (file, _) = rememberFile(files, a)
    LaunchedEffect(a.id) { if (file == null) files.shelf.fetch(a) }
    val shape = ((a.width ?: 4).toFloat() / (a.height ?: 3).coerceAtLeast(1)).coerceIn(0.62f, 3f)
    rememberPicture(file, TILE_PX)?.let { Image(it, a.label, modifier.fillMaxWidth().aspectRatio(shape), contentScale = ContentScale.Crop) }
}

/** Pictures side by side, then a line for each other file. */
@Composable
internal fun Attachments(files: ChatFiles, list: List<Attachment>, onView: (Attachment) -> Unit) {
    val (visual, other) = list.partition { it.isVisual }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (visual.size == 1) {
            val a = visual[0]
            val shape = ((a.width ?: 4).toFloat() / (a.height ?: 3).coerceAtLeast(1)).coerceIn(0.62f, 2f)
            Tile(files, a, Modifier.width(if (shape < 1f) 210.dp else 270.dp).aspectRatio(shape), onView)
        } else {
            val across = if (visual.size == 2 || visual.size == 4) 2 else 3
            for (row in visual.chunked(across)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (a in row) Tile(files, a, Modifier.size(if (across == 2) 133.dp else 87.dp), onView)
                }
            }
        }
        for (a in other) FileLine(files, a, onView)
    }
}

@Composable
private fun Tile(files: ChatFiles, a: Attachment, modifier: Modifier, onView: (Attachment) -> Unit) {
    val (file, state) = rememberFile(files, a)
    LaunchedEffect(a.id) { if (file == null && a.kind == "image") files.shelf.fetch(a) }
    val picture = rememberPicture(file, TILE_PX)
    val label = a.label
    Box(
        modifier.clip(RoundedCornerShape(16.dp)).background(Card)
            .clickable(onClickLabel = "Open") { if (file != null) onView(a) else files.shelf.fetch(a) }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (picture != null) Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        when {
            state == FileShelf.Fetch.LOADING -> Wait()
            state == FileShelf.Fetch.FAILED && file == null -> Icon(Glyph.AGAIN, Muted, 26.dp)
            a.kind == "video" -> PlayMark(44)
        }
    }
}

@Composable
private fun PlayMark(size: Int) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color(0x99000000)), contentAlignment = Alignment.Center) { Icon(Glyph.PLAY, Color.White, (size * 0.42f).dp) }
}

@Composable
private fun Wait() = CircularProgressIndicator(Modifier.size(22.dp), color = Muted, strokeWidth = 2.dp)

@Composable
private fun FileLine(files: ChatFiles, a: Attachment, onView: (Attachment) -> Unit) {
    val (file, state) = rememberFile(files, a)
    val web = LocalUriHandler.current
    val url = a.url?.takeIf { a.id == null }
    Row(
        Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(16.dp)).background(Card)
            .clickable(onClickLabel = "Open") {
                when {
                    url != null -> if (Markdown.safe(url)) runCatching { web.openUri(url) }
                    file == null -> files.shelf.fetch(a)
                    readsHere(a) -> onView(a)
                    else -> files.open(a)
                }
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
            when {
                state == FileShelf.Fetch.LOADING -> Wait()
                state == FileShelf.Fetch.FAILED && file == null -> Icon(Glyph.AGAIN, Muted, 22.dp)
                a.kind == "audio" -> Icon(Glyph.PLAY, Brand, 20.dp)
                url != null -> Icon(Glyph.LINK, Brand, 22.dp)
                else -> Icon(Glyph.FILE, Brand, 24.dp)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f, fill = false)) {
            Text(a.label, color = Ink, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = url?.let { runCatching { java.net.URI(it).host }.getOrNull() } ?: a.size?.let(::sizeLabel)
            if (detail != null) Text(detail, color = Muted, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1)
        }
    }
}

/** One picked thing above the text field, with a cross to take it off. */
@Composable
internal fun DraftTile(files: ChatFiles, draft: Draft, onRemove: () -> Unit) {
    val a = draft.files?.firstOrNull()
    val visual = a?.isVisual == true
    val picture = rememberPicture(if (a != null && visual) rememberFile(files, a).first else null, TILE_PX)
    val label = a?.label ?: "File"
    Box(Modifier.semantics { contentDescription = label }) {
        Box(
            Modifier.padding(top = 6.dp, end = 6.dp).size(if (a == null || visual) 68.dp else 132.dp, 68.dp).clip(RoundedCornerShape(14.dp)).background(Hairline),
            contentAlignment = Alignment.Center,
        ) {
            when {
                a == null -> Wait()
                visual -> {
                    if (picture != null) Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (a.kind == "video" || draft.files.orEmpty().size > 1) PlayMark(30)
                }
                else -> Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Glyph.FILE, Brand, 22.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(label, color = Ink, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Cross("Remove $label", onRemove)
    }
}

@Composable
private fun BoxScope.Cross(label: String, onClick: () -> Unit) {
    Box(
        Modifier.align(Alignment.TopEnd).size(24.dp).clip(CircleShape).background(Card).padding(2.dp).clip(CircleShape).background(Muted)
            .clickable(onClickLabel = label, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(Glyph.CLOSE, Bg, 11.dp) }
}

/** One picture, video or text over the whole screen. */
@Composable
internal fun Viewer(files: ChatFiles, a: Attachment, onClose: () -> Unit) {
    val file = remember(a) { files.shelf.file(a) }
    BackHandler(onBack = onClose)
    LaunchedEffect(file) { if (file == null) onClose() }
    if (file == null) return
    // Taps that miss everything stay here instead of reaching the chat underneath.
    Box(Modifier.fillMaxSize().background(if (a.isVisual) Color.Black else Bg).pointerInput(Unit) { detectTapGestures {} }) {
        when {
            a.kind == "video" -> AndroidView(
                { context ->
                    VideoView(context).apply {
                        setVideoPath(file.path)
                        setMediaController(MediaController(context).also { it.setAnchorView(this) })
                        setOnErrorListener { _, _, _ ->
                            files.open(a)
                            onClose()
                            true
                        }
                        start()
                    }
                },
                Modifier.align(Alignment.Center).fillMaxWidth(),
                onRelease = { it.stopPlayback() },
            )
            a.kind == "image" -> Zoomable(rememberPicture(file, FULL_PX), a.label)
            else -> {
                val text by produceState(if (file.length() < 20_000) file.readText() else "", file) {
                    if (value.isEmpty()) value = withContext(Dispatchers.IO) { file.readText() }
                }
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(top = 60.dp).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
                    RichText(text, Brand)
                }
            }
        }
        Box(Modifier.safeDrawingPadding().padding(horizontal = 8.dp)) {
            TopBar(
                if (a.isVisual) "" else a.label,
                left = { IconButton(Glyph.CLOSE, "Close", onClose) },
                right = { IconButton(Glyph.SHARE, "Share", { files.share(a) }) },
            )
        }
    }
}

@Composable
private fun Zoomable(picture: ImageBitmap?, label: String) {
    if (picture == null) return
    var zoom by remember { mutableFloatStateOf(1f) }
    var shift by remember { mutableStateOf(Offset.Zero) }
    Image(
        picture, label, contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, by, _ ->
                    zoom = (zoom * by).coerceIn(1f, 6f)
                    val far = Offset(size.width * (zoom - 1) / 2, size.height * (zoom - 1) / 2)
                    shift = Offset((shift.x + pan.x).coerceIn(-far.x, far.x), (shift.y + pan.y).coerceIn(-far.y, far.y))
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    zoom = if (zoom > 1f) 1f else 2.5f
                    shift = Offset.Zero
                })
            }
            .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = shift.x, translationY = shift.y),
    )
}
