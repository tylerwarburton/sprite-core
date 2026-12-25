package dev.opencoms.wear

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.RecordingNow
import dev.opencoms.protocol.clock
import dev.opencoms.ui.PlaceLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.cos
import kotlin.math.sin

private val Red = Color(0xFFE5484D)
private val Gold = Color(0xFFFFD166)
private val Amber = Color(0xFFF6AD55)

/** Either way the recording starts then. */
@Composable
internal fun PlacesNotice(onAnswer: (Boolean) -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 30.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Text(PlaceLog.WHY, color = Color.White, fontSize = 12.sp, lineHeight = 15.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        for ((text, ok) in listOf("Continue" to true, "Not now" to false)) {
            Text(
                text, color = if (ok) Color.White else Muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                modifier = Modifier.clip(CircleShape).background(if (ok) Color(0xFF181D25) else Color.Transparent).clickable { onAnswer(ok) }.padding(horizontal = 22.dp, vertical = 9.dp),
            )
        }
    }
}

/** The page between the last agent and settings, once the phone has switched the recorder on. */
@Composable
internal fun RecorderPage(recorder: Recorder, onStart: () -> Unit, onOpen: () -> Unit) {
    val now by recorder.now.collectAsStateWithLifecycle()
    val delivery by recorder.delivery.collectAsStateWithLifecycle()
    val problem by recorder.problem.collectAsStateWithLifecycle()
    var explain by remember { mutableStateOf(false) }
    if (explain) {
        PlacesNotice { ok ->
            recorder.placesOk = ok
            explain = false
            onStart()
        }
        return
    }
    fun start() { if (recorder.explainPlaces) explain = true else onStart() }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(92.dp).clip(CircleShape).background(Color(0xFF181D25)).clickable(onClickLabel = if (now == null) "Record" else "Show the recording", onClick = if (now == null) ::start else onOpen)
                .semantics { contentDescription = "Recorder" },
            contentAlignment = Alignment.Center,
        ) { Box(Modifier.size(52.dp).clip(CircleShape).background(Red)) }
        Spacer(Modifier.height(12.dp))
        Text(if (now == null) "Record" else if (now?.paused == true) "Paused" else "Recording", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        val note = problem ?: when (delivery) {
            Delivery.SENDING -> "Sending to phone…"
            Delivery.WAITING -> "Waiting for your phone"
            Delivery.SENT -> "On your phone"
            Delivery.NONE -> null
        }
        if (note != null) {
            Spacer(Modifier.height(4.dp))
            Text(note, color = if (problem != null) Amber else Muted, fontSize = 13.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
        }
    }
}

/**
 * Shown while recording: black, dim after a moment, and still there when the watch goes to its always-on screen.
 * The whole screen is one button, so a highlight needs no aiming. Leaving it doesn't stop the recording.
 */
class RecordingActivity : ComponentActivity() {
    private val recorder get() = WatchApp.instance.hub.recorder
    private val ambient = mutableStateOf(false)
    /** goes up once a minute on the always-on screen, the only time it may change */
    private val minute = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycle.addObserver(
            AmbientLifecycleObserver(this, object : AmbientLifecycleObserver.AmbientLifecycleCallback {
                override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) { ambient.value = true }
                override fun onUpdateAmbient() { minute.intValue++ }
                override fun onExitAmbient() { ambient.value = false }
            }),
        )
        setContent {
            MaterialTheme {
                Upright {
                    val now by recorder.now.collectAsStateWithLifecycle()
                    val problem by recorder.problem.collectAsStateWithLifecycle()
                    now?.let { n ->
                        RecordingScreen(n, { recorder.elapsed }, problem, ambient.value, minute.intValue, onMark = recorder::mark, onPause = recorder::pause, onStop = recorder::stop, onDim = ::dim)
                    }
                }
            }
        }
        lifecycleScope.launch {
            // Starting takes a moment. Opened from an old notification there is nothing to show.
            withTimeoutOrNull(START_MS) { recorder.now.first { it != null } }
            recorder.now.first { it == null }
            finish()
        }
    }

    private fun dim(on: Boolean) {
        window.attributes = window.attributes.apply { screenBrightness = if (on) 0.02f else -1f }
    }

    /** A side button is a highlight too, where the watch hands them over. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode !in KeyEvent.KEYCODE_STEM_1..KeyEvent.KEYCODE_STEM_3) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) recorder.mark()
        return true
    }

    private companion object {
        const val START_MS = 4_000L
    }
}

@Composable
internal fun RecordingScreen(
    n: RecordingNow, elapsed: () -> Long, problem: String?, ambient: Boolean, minute: Int, onMark: () -> Unit, onPause: (Boolean) -> Unit, onStop: () -> Unit, onDim: (Boolean) -> Unit = {},
) {
    val marks = n.recording.marks.size
    var time by remember { mutableLongStateOf(elapsed()) }
    var touches by remember { mutableIntStateOf(0) }
    var dim by remember { mutableStateOf(false) }
    var stopHint by remember { mutableStateOf(false) }
    LaunchedEffect(ambient, minute, n.paused) {
        time = elapsed()
        while (!ambient && !n.paused) {
            delay(1000 - time % 1000)
            time = elapsed()
        }
    }
    LaunchedEffect(touches) {
        dim = false
        onDim(false)
        delay(BRIGHT_MS)
        stopHint = false
        dim = true
        onDim(true)
    }
    val ink = if (ambient || dim) Color(0xFF9AA3AF) else Color.White
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { touches++; onMark() } }
            .semantics { onClick("Highlight") { onMark(); true } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            // The always-on screen moves a little, so nothing burns in.
            Modifier.padding(bottom = 28.dp).offset(x = if (ambient) (minute % 3 * 3 - 3).dp else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (n.paused) Muted else if (ambient) Red.copy(alpha = 0.6f) else Red))
            Spacer(Modifier.height(8.dp))
            // Without seconds where it can't keep up with them.
            Text(if (ambient) "${time / 60_000} min" else clock(time), color = ink, fontSize = 42.sp, fontWeight = FontWeight.Light)
            Spacer(Modifier.height(4.dp))
            Row(Modifier.height(20.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    problem != null -> Text(problem, color = Amber, fontSize = 12.sp, textAlign = TextAlign.Center)
                    n.paused -> Text("Paused", color = Muted, fontSize = 14.sp)
                    marks == 0 -> Text("Tap to highlight", color = Muted, fontSize = 14.sp)
                    else -> {
                        Star(if (ambient) Gold.copy(alpha = 0.6f) else Gold, 16.dp)
                        Spacer(Modifier.width(5.dp))
                        Text("$marks", color = ink, fontSize = 15.sp, modifier = Modifier.semantics { contentDescription = "$marks highlights" })
                    }
                }
            }
        }
        if (!ambient) Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (stopHint) Text("Hold to stop", color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(bottom = 3.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).background(Color(0xFF181D25)).clickable(onClickLabel = if (n.paused) "Go on" else "Pause") { touches++; onPause(!n.paused) }
                    .semantics { contentDescription = if (n.paused) "Go on" else "Pause" },
                contentAlignment = Alignment.Center,
            ) {
                if (n.paused) Box(Modifier.size(16.dp).clip(CircleShape).background(Red))
                else Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) { repeat(2) { Box(Modifier.size(5.dp, 16.dp).clip(RoundedCornerShape(2.dp)).background(ink)) } }
            }
            // Held, so a sleeve can't end a meeting.
            Box(
                Modifier.size(48.dp).clip(CircleShape).background(Color(0xFF181D25))
                    .pointerInput(Unit) { detectTapGestures(onLongPress = { onStop() }) { stopHint = true; touches++ } }
                    .semantics { contentDescription = "Stop"; onClick("Stop") { onStop(); true } },
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(16.dp).clip(RoundedCornerShape(3.dp)).background(if (dim) Red.copy(alpha = 0.6f) else Red)) }
            }
        }
    }
}

@Composable
internal fun Star(color: Color, size: Dp) {
    Canvas(Modifier.size(size)) {
        val r = this.size.minDimension / 2
        val p = Path()
        for (i in 0 until 10) {
            val a = Math.toRadians(-90.0 + i * 36)
            val d = if (i % 2 == 0) r else r * 0.45f
            val x = center.x + d * cos(a).toFloat()
            val y = center.y + d * sin(a).toFloat()
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
        drawPath(p, color)
    }
}

private const val BRIGHT_MS = 5_000L
