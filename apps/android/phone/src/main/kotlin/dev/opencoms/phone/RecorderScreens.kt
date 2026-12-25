package dev.opencoms.phone

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.os.SystemClock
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.RecorderWire
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.RecordingNow
import dev.opencoms.protocol.clock
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Gold = Color(0xFFFFD166)
private val Red = Color(0xFFE5484D)

internal fun whenRecorded(context: Context, r: Recording): String = DateUtils.formatDateTime(
    context, r.startedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL or DateUtils.FORMAT_SHOW_TIME,
)

private fun stars(n: Int) = if (n == 1) "1 highlight" else "$n highlights"

/** Records with this phone, shows a recording that runs here or on the watch, and lists the finished ones. */
@Composable
internal fun RecorderScreen(center: RecorderCenter, linked: Boolean, onVoice: () -> Unit, onBack: () -> Unit) {
    val on by center.on.collectAsStateWithLifecycle()
    val all by center.all.collectAsStateWithLifecycle()
    val watches by center.running.collectAsStateWithLifecycle()
    val here by center.core.now.collectAsStateWithLifecycle()
    val problem by center.core.problem.collectAsStateWithLifecycle()
    val writing by center.writing.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var asking by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(center) {
        center.open()
        onDispose { center.close() }
    }
    if (asking) {
        BackHandler { asking = false }
        RecorderSetup(onReady = {
            center.explained()
            asking = false
            center.turn(true)
        }, onBack = { asking = false })
        return
    }
    all.firstOrNull { it.id == opened }?.let {
        RecordingPage(center, it, linked, writing == it.id, onVoice) { opened = null }
        return
    }
    val busy = here != null || watches.isNotEmpty()
    fun flip(to: Boolean) { if (to && !center.ready) asking = true else center.turn(to) }
    Page(onBack, title = "Recorder", bottom = if (on && !busy) {
        {
            problem?.let { Text(it, color = Warn, fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 10.dp)) }
            BigButton("Record") { if (center.ready) center.start() else asking = true }
        }
    } else null) {
        Spacer(Modifier.height(12.dp))
        here?.let { n ->
            Running("This phone", n, SystemClock::elapsedRealtime, problem) { center.tell(null, it) }
            Spacer(Modifier.height(12.dp))
        }
        watches.forEach { (watch, n) ->
            Running("Your watch", n, System::currentTimeMillis, null) { center.tell(watch, it) }
            Spacer(Modifier.height(12.dp))
        }
        if (!busy) CardGroup {
            ListRow("Recorder", "On this phone and your watch", onClick = { flip(!on) }, leading = { Icon(Glyph.RECORD, Ink, 26.dp) }) {
                Switch(
                    on, { flip(it) },
                    colors = SwitchDefaults.colors(checkedThumbColor = Bg, checkedTrackColor = Brand, uncheckedThumbColor = Muted, uncheckedTrackColor = Card, uncheckedBorderColor = Muted),
                )
            }
            if (!linked) {
                RowDivider()
                ListRow("Link ElevenLabs", "It turns recordings into text", onClick = onVoice, leading = { Icon(Glyph.FILE, Ink, 24.dp) }) { RowStatus(false) }
            }
        }
        if (all.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            CardGroup {
                all.forEachIndexed { i, r ->
                    if (i > 0) RowDivider()
                    val marks = r.recording.marks.size
                    val detail = listOfNotNull(clock(r.recording.durationMs), stars(marks).takeIf { marks > 0 }, if (r.id == writing) "Writing…" else r.problem?.let { "No text yet" })
                    ListRow(whenRecorded(context, r.recording), detail.joinToString(" · "), onClick = { opened = r.id }, leading = { Icon(Glyph.BARS, Ink, 24.dp) }) { RowStatus(false) }
                }
            }
        } else if (on && !busy) {
            Spacer(Modifier.height(40.dp))
            Heading("Nothing recorded yet", if (linked) "ElevenLabs gets the sound and turns it into text." else null)
            Spacer(Modifier.height(16.dp))
            Text(
                "On the watch, swipe past your agents. Record calls there too, on speaker.", color = Muted, fontSize = 15.sp, lineHeight = 21.sp,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** [now] on the clock [RecordingNow.since] is on. */
@Composable
private fun countAlong(n: RecordingNow, now: () -> Long): Long {
    var time by remember(n) { mutableLongStateOf(n.at(now())) }
    LaunchedEffect(n) {
        while (!n.paused) {
            delay(500)
            time = n.at(now())
        }
    }
    return time
}

/** A recording that runs, here or on the watch, with the same buttons. */
@Composable
private fun Running(where: String, n: RecordingNow, now: () -> Long, problem: String?, onDo: (String) -> Unit) {
    val marks = n.recording.marks.size
    CardGroup {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (n.paused) Muted else Red))
                Spacer(Modifier.width(8.dp))
                Text(if (n.paused) "$where, paused" else where, color = Muted, fontSize = 15.sp)
            }
            Text(clock(countAlong(n, now)), color = Ink, fontSize = 56.sp, fontWeight = FontWeight.Light, modifier = Modifier.padding(vertical = 8.dp))
            Text(problem ?: if (marks > 0) "★ ${stars(marks)}" else " ", color = if (problem != null) Warn else Gold, fontSize = 15.sp, lineHeight = 21.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            if (n.paused) BigButton("Go on") { onDo(RecorderWire.RESUME) } else BigButton("Highlight") { onDo(RecorderWire.MARK) }
            Row {
                if (!n.paused) QuietButton("Pause", Ink) { onDo(RecorderWire.PAUSE) }
                QuietButton("Stop", Bad) { onDo(RecorderWire.STOP) }
            }
        }
    }
}

/** On the home screen while something records: how long already, and the way back to it. */
@Composable
internal fun RecordingPill(center: RecorderCenter, onOpen: () -> Unit) {
    val n = center.core.now.collectAsStateWithLifecycle().value ?: return
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(CircleShape).background(Red.copy(alpha = 0.16f)).clickable(onClickLabel = "Show the recording", onClick = onOpen)
            .heightIn(min = 44.dp).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (n.paused) Muted else Red))
        Spacer(Modifier.width(10.dp))
        Text(if (n.paused) "Paused" else "Recording", color = Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(clock(countAlong(n, SystemClock::elapsedRealtime)), color = Ink, fontSize = 15.sp)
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
                Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                    QuietButton("Share sound", Brand) { context.startActivity(Intent.createChooser(soundToShare(context, center.shelf.sound(r.id), r.recording), null)) }
                }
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

/** Lends the sound itself to the app the person picks, under a name that says when it was. */
internal fun soundToShare(context: Context, sound: File, r: Recording): Intent {
    val name = "Recording ${SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.US).format(Date(r.startedAt))}.aac"
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", sound, name)
    return Intent(Intent.ACTION_SEND).setType("audio/aac").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri(null, uri) }
}

/** A highlight comes after the words it's about. */
private const val LEAD_MS = 10_000L
