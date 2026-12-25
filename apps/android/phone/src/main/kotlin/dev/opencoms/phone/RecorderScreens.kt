package dev.opencoms.phone

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.text.format.DateUtils
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.RecorderWire
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.clock
import kotlinx.coroutines.delay
import java.io.File

private val Gold = Color(0xFFFFD166)
private val Red = Color(0xFFE5484D)

internal fun whenRecorded(context: Context, r: Recording): String = DateUtils.formatDateTime(
    context, r.startedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL or DateUtils.FORMAT_SHOW_TIME,
)

private fun stars(n: Int) = if (n == 1) "1 highlight" else "$n highlights"

/** The watch's recorder: its switch, a running recording, and the finished ones. */
@Composable
internal fun RecorderScreen(center: RecorderCenter, linked: Boolean, onVoice: () -> Unit, onBack: () -> Unit) {
    val on by center.on.collectAsStateWithLifecycle()
    val all by center.all.collectAsStateWithLifecycle()
    val running by center.running.collectAsStateWithLifecycle()
    val writing by center.writing.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    DisposableEffect(center) {
        center.open()
        onDispose { center.close() }
    }
    all.firstOrNull { it.id == opened }?.let {
        RecordingPage(center, it, linked, writing == it.id, onVoice) { opened = null }
        return
    }
    Page(onBack, title = "Recorder") {
        Spacer(Modifier.height(12.dp))
        CardGroup {
            ListRow("Recorder on your watch", "Experimental", onClick = { center.turn(!on) }, leading = { Icon(Glyph.MIC, Ink, 26.dp) }) {
                Switch(
                    on, { center.turn(it) },
                    colors = SwitchDefaults.colors(checkedThumbColor = Bg, checkedTrackColor = Brand, uncheckedThumbColor = Muted, uncheckedTrackColor = Card, uncheckedBorderColor = Muted),
                )
            }
            if (!linked) {
                RowDivider()
                ListRow("Link ElevenLabs", "It turns recordings into text", onClick = onVoice, leading = { Icon(Glyph.FILE, Ink, 24.dp) }) { RowStatus(false) }
            }
        }
        running.forEach { (watch, r) ->
            Spacer(Modifier.height(12.dp))
            Running(r, onMark = { center.tell(watch, RecorderWire.MARK) }, onStop = { center.tell(watch, RecorderWire.STOP) })
        }
        if (all.isEmpty()) {
            if (on && running.isEmpty()) {
                Spacer(Modifier.height(40.dp))
                Heading("Swipe past your agents on the watch", "ElevenLabs gets the sound and turns it into text. Tell people before you record them: in some places the law asks for their OK.")
            }
        } else {
            Spacer(Modifier.height(12.dp))
            CardGroup {
                all.forEachIndexed { i, r ->
                    if (i > 0) RowDivider()
                    val marks = r.recording.marks.size
                    val detail = listOfNotNull(clock(r.recording.durationMs), stars(marks).takeIf { marks > 0 }, if (r.id == writing) "Writing…" else r.problem?.let { "No text yet" })
                    ListRow(whenRecorded(context, r.recording), detail.joinToString(" · "), onClick = { opened = r.id }, leading = { Icon(Glyph.BARS, Ink, 24.dp) }) { RowStatus(false) }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** The watch is recording: count along, and highlight from here too. */
@Composable
private fun Running(r: Recording, onMark: () -> Unit, onStop: () -> Unit) {
    var time by remember(r.id) { mutableLongStateOf(System.currentTimeMillis() - r.startedAt) }
    LaunchedEffect(r.id) {
        while (true) {
            delay(500)
            time = System.currentTimeMillis() - r.startedAt
        }
    }
    CardGroup {
        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(Red))
                Spacer(Modifier.width(10.dp))
                Text(clock(time), color = Ink, fontSize = 34.sp, fontWeight = FontWeight.Light)
            }
            if (r.marks.isNotEmpty()) Text("★ ${stars(r.marks.size)}", color = Gold, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(16.dp))
            BigButton("Highlight", onClick = onMark)
            QuietButton("Stop recording", onClick = onStop)
        }
    }
}

@Composable
private fun RecordingPage(center: RecorderCenter, r: SavedRecording, linked: Boolean, writing: Boolean, onVoice: () -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val title = whenRecorded(context, r.recording)
    val sound = remember(r.id) { SoundOf(center.shelf.sound(r.id)) }
    DisposableEffect(sound) { onDispose { sound.close() } }
    var asking by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopBar(title, left = { BackButton(onBack) }, right = { IconButton(Glyph.SHARE, "Share", onClick = { share(context, r.asText(title)) }) })
        val stars = remember(r) { r.highlighted }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                Spacer(Modifier.height(12.dp))
                BigButton(if (sound.playing) "Stop" else "Play ${clock(r.recording.durationMs)}") { if (sound.playing) sound.stop() else sound.play(0) }
                Spacer(Modifier.height(12.dp))
            }
            if (r.recording.marks.isNotEmpty()) item {
                CardGroup {
                    r.recording.marks.forEach { at ->
                        // the words said there, once there are any
                        val words = r.copy(recording = r.recording.copy(marks = listOf(at))).highlighted.firstOrNull()?.let { r.lines?.get(it)?.text }
                        Line(at, null, words ?: "Highlight", true) { sound.play((at - LEAD_MS).coerceAtLeast(0)) }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            val lines = r.lines
            when {
                lines == null -> item {
                    Spacer(Modifier.height(24.dp))
                    when {
                        writing -> Heading("Writing it down…")
                        r.problem != null -> {
                            Heading("No text yet", r.problem)
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QuietButton("Try again", Brand) { center.again(r.id) } }
                        }
                        !linked -> {
                            Heading("No text yet", "ElevenLabs turns recordings into text.")
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QuietButton("Link ElevenLabs", Brand, onVoice) }
                        }
                        else -> Heading("No text yet", "Waiting for a connection.")
                    }
                }
                lines.isEmpty() -> item { Heading("Nobody spoke") }
                else -> itemsIndexed(lines) { i, l -> Line(l.at, l.speaker, l.text, i in stars) { sound.play(l.at) } }
            }
            item {
                Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (asking) {
                        Heading("Delete this recording?", "This can't be undone.")
                        QuietButton("Delete", Bad) {
                            sound.close()
                            center.delete(r.id)
                            onBack()
                        }
                        QuietButton("Keep it") { asking = false }
                    } else QuietButton("Delete recording", Bad) { asking = true }
                }
            }
        }
    }
}

/** Tap = hear it from here. */
@Composable
private fun Line(at: Long, speaker: Int?, text: String, star: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (star) Gold.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(onClickLabel = "Play from here", onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Column(Modifier.width(64.dp)) {
            Text(clock(at), color = Muted, fontSize = 13.sp, lineHeight = 21.sp)
            if (star) Text("★", color = Gold, fontSize = 15.sp, modifier = Modifier.semantics { contentDescription = "Highlight" })
        }
        Column(Modifier.weight(1f)) {
            if (speaker != null) Text("Speaker $speaker", color = Brand, fontSize = 13.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
            Text(text, color = Ink, fontSize = 15.sp, lineHeight = 21.sp)
        }
    }
}

/** Plays one recording. */
private class SoundOf(private val file: File) {
    var playing by mutableStateOf(false)
        private set
    private var player: MediaPlayer? = null

    fun play(from: Long) {
        try {
            val p = player ?: MediaPlayer().apply {
                setDataSource(file.path)
                setOnCompletionListener { this@SoundOf.playing = false }
                prepare()
            }.also { player = it }
            p.seekTo(from, MediaPlayer.SEEK_CLOSEST)
            p.start()
            playing = true
        } catch (e: Exception) {
            Log.w(RecorderCenter.TAG, "can't play", e)
            close()
        }
    }

    fun stop() {
        player?.pause()
        playing = false
    }

    fun close() {
        player?.release()
        player = null
        playing = false
    }
}

private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null))
}

/** A highlight comes after the words it's about. */
private const val LEAD_MS = 10_000L
