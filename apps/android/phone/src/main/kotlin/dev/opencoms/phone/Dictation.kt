package dev.opencoms.phone

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.VoiceWire
import dev.opencoms.ui.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Talking instead of typing: one recording at a time, for the chat and for the page the widgets open.
 * It belongs to the app, not to a screen, so unfolding the phone doesn't end it. Everything here runs in [scope], on one thread.
 */
class Dictation(
    private val scope: CoroutineScope,
    /** The service that writes the words down for this contact, or null when none is linked. */
    internal var open: (contact: String, onWords: (String) -> Unit) -> SpeechPress?,
    /** Records until `over`. False when the microphone didn't open or stopped working. */
    internal var mic: suspend (over: () -> Boolean, onSound: (ByteArray) -> Unit) -> Boolean = ::fromMicrophone,
    private val why: (Throwable) -> String = { Problems.voice(it.message) },
    /** How long the words so far stay on screen after Stop, before the message field is free again. */
    private val patienceMs: Long = 4_000,
    /** The phone's own recognition, only for a contact that no service is linked for. */
    private val ear: Ear? = null,
) {
    /** Talking works without a speech service. */
    val worksAlone: Boolean get() = ear?.available == true

    /** What is being said. [writing]: stopped, and the last words are on their way. */
    data class Now(val words: String = "", val writing: Boolean = false, internal val id: Any? = null)

    enum class Fix { WAIT, SEND_AGAIN, LINK, NONE }

    /** One line about a recording that's no longer on screen. */
    data class Note(val text: String, val fix: Fix = Fix.NONE)

    private class Take(val contact: String, val onPage: Boolean) {
        @Volatile var over = false
        var press: SpeechPress? = null
        var job: Job? = null
        /** Where the words go. Null = into the message field. */
        var deliver: ((String) -> Unit)? = null
        var nothing: () -> Unit = {}
    }

    private val _now = MutableStateFlow<Now?>(null)
    val now: StateFlow<Now?> = _now.asStateFlow()

    /** How loud the last moments were, 0 to 1, newest last. */
    private val _loud = MutableStateFlow<List<Float>>(emptyList())
    val loud: StateFlow<List<Float>> = _loud.asStateFlow()

    private val _note = MutableStateFlow<Note?>(null)
    val note: StateFlow<Note?> = _note.asStateFlow()

    /** Words for the message field, until it has [taken] them. */
    private val _written = MutableStateFlow<String?>(null)
    val written: StateFlow<String?> = _written.asStateFlow()

    /** The one on screen. */
    private var take: Take? = null
    /** Recordings that found no signal, oldest first. */
    private val kept = ArrayDeque<Take>()

    /** The microphone is open. Nothing is read aloud then, or it would be written down too. */
    val listening: Boolean get() = _now.value?.writing == false

    /** [onPage]: on the page the widgets open, which has no message field. */
    fun start(contact: String, onPage: Boolean = false) {
        if (listening) return
        val t = Take(contact, onPage)
        take = t
        _note.value = null
        _loud.value = emptyList()
        _now.value = Now(id = t)
        t.job = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { hear(t) }
                done(t, result, retried = false)
            } finally {
                if (t !in kept) t.press?.cancel()
            }
        }
    }

    private suspend fun hear(t: Take): Result<String> {
        val press = open(t.contact) { words -> _now.update { if (it?.id === t) it.copy(words = words) else it } } ?: return byItself(t)
        t.press = press
        val fine = mic({ t.over }) { pcm ->
            press.audio(pcm)
            _loud.update { if (_now.value?.id === t) (it + loudness(pcm)).takeLast(BARS) else it }
            if (press.millis > MAX_MS && !t.over) {
                t.over = true
                scope.launch { if (take === t) stop() }
            }
        }
        // Another app can take the microphone away halfway: what was said until then still counts.
        return if (fine || press.millis > 500) press.finish() else Result.failure(MicBusy())
    }

    /** Nothing is kept when this fails: the phone's own recognition gives no sound to try again with. */
    private suspend fun byItself(t: Take): Result<String> {
        val own = ear?.takeIf { it.available } ?: return Result.failure(NotLinked())
        val until = System.nanoTime() + MAX_MS * 1_000_000L
        return try {
            Result.success(own.hear(
                over = { t.over || System.nanoTime() > until },
                onWords = { words -> _now.update { if (it?.id === t) it.copy(words = words) else it } },
                onLoud = { l -> _loud.update { if (_now.value?.id === t) (it + l).takeLast(BARS) else it } },
            ))
        } catch (e: EarProblem) {
            Result.failure(e)
        }
    }

    /** Ends it and puts the words in the message field. */
    fun stop() {
        val t = take ?: return
        if (_now.value?.writing == true) return
        t.over = true
        _now.update { it?.copy(writing = true) }
        scope.launch {
            delay(patienceMs)
            // A weak signal. The words come later, and until then the field is free again.
            if (take === t) {
                letGo()
                _note.value = Note("Writing it down…", Fix.WAIT)
            }
        }
    }

    /** Ends it and gives the words to [deliver] when they're there. [nothing] is called instead when nothing was said. */
    fun send(nothing: () -> Unit = {}, deliver: (String) -> Unit) {
        val t = take ?: return
        t.deliver = deliver
        t.nothing = nothing
        t.over = true
        letGo()
        _note.value = Note("Sending…", Fix.WAIT)
    }

    /** Throws away what is being said on the page the widgets open. */
    fun drop() {
        val t = take?.takeIf { it.onPage } ?: return
        t.over = true
        letGo()
        t.job?.cancel()
        _note.value = NO_SIGNAL.takeIf { kept.isNotEmpty() }
    }

    private fun letGo() {
        take = null
        _now.value = null
        _loud.value = emptyList()
    }

    private fun done(t: Take, result: Result<String>, retried: Boolean) {
        if (take === t) letGo()
        val words = result.getOrNull()?.trim()
        val problem = result.exceptionOrNull()
        when {
            problem is SpeechPress.NoSignal -> {
                if (retried) kept.addFirst(t) else kept += t
                _note.value = NO_SIGNAL
            }
            problem != null -> {
                Log.w(TAG, "no words: ${problem.message}")
                t.nothing()
                _note.value = when (problem) {
                    is NotLinked -> Note("Speech to text isn't set up yet.", Fix.LINK)
                    is EarProblem -> Note(problem.message.orEmpty())
                    is MicBusy -> Note("The microphone is busy. Close other apps that use it.")
                    else -> Note("Couldn't hear you. ${why(problem)}")
                }
            }
            words.isNullOrEmpty() -> {
                t.nothing()
                _note.value = Note("I didn't catch that")
            }
            else -> {
                (t.deliver ?: ::write)(words)
                _note.value = NO_SIGNAL.takeIf { kept.isNotEmpty() }
                // There is a signal again.
                if (kept.isNotEmpty()) again()
            }
        }
    }

    /** Tries the oldest recording that was kept, and the others after it as long as there is a signal. */
    fun again() {
        val t = kept.removeFirstOrNull() ?: return
        _note.value = Note("Trying again…", Fix.WAIT)
        scope.launch {
            val result = withContext(Dispatchers.IO) { t.press!!.finish() }
            done(t, result, retried = true)
            if (t !in kept) t.press?.cancel()
        }
    }

    /** Puts words in the message field, after what's there. */
    fun write(words: String) = _written.update { join(it.orEmpty(), words) }

    fun noMicrophone() { _note.value = Note("OpenComs needs the microphone to hear you") }

    fun taken() { _written.value = null }

    /** The person has read it. A kept recording stays. */
    fun clearNote() = _note.update { if (it?.fix == Fix.WAIT) it else NO_SIGNAL.takeIf { kept.isNotEmpty() } }

    private class NotLinked : IllegalStateException("no speech service linked")
    private class MicBusy : IllegalStateException("the microphone is busy")

    companion object {
        private const val TAG = "OpenComsVoice"
        const val BARS = 80
        /** Someone who forgot about it doesn't record all day. */
        private const val MAX_MS = 10 * 60_000
        private val NO_SIGNAL = Note("No signal. Your words are kept: tap to try again.", Fix.SEND_AGAIN)

        fun join(a: String, b: String) = listOf(a.trim(), b.trim()).filter { it.isNotEmpty() }.joinToString(" ")

        /** 16-bit sound as 0 (quiet room) to 1 (loud voice). */
        fun loudness(pcm: ByteArray): Float {
            val n = pcm.size / 2
            if (n == 0) return 0f
            var sum = 0.0
            for (i in 0 until n) {
                val s = ((pcm[2 * i].toInt() and 0xff) or (pcm[2 * i + 1].toInt() shl 8)) / 32768.0
                sum += s * s
            }
            val db = 20 * log10(sqrt(sum / n).coerceAtLeast(1e-6))
            return ((db + 50) / 40).toFloat().coerceIn(0f, 1f)
        }
    }
}

/** Records until [over], plus a moment, because people stop during the last word. */
@SuppressLint("MissingPermission") // the screens ask first
private suspend fun fromMicrophone(over: () -> Boolean, onSound: (ByteArray) -> Unit): Boolean {
    val min = AudioRecord.getMinBufferSize(VoiceWire.MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val mic = AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION, VoiceWire.MIC_RATE, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT, maxOf(min, VoiceWire.MIC_RATE),
    )
    try {
        if (mic.state != AudioRecord.STATE_INITIALIZED) return false
        mic.startRecording()
        val buf = ByteArray(VoiceWire.MIC_RATE) // room for 0.5 s, so a late read catches up
        var tail = 6
        while (tail > 0) {
            if (over()) tail--
            val n = mic.read(buf, 0, buf.size, AudioRecord.READ_NON_BLOCKING)
            if (n < 0) return false
            if (n > 0) onSound(buf.copyOf(n))
            delay(50) // also where a dropped recording stops
        }
        return true
    } finally {
        mic.release()
    }
}

/** The voice as bars that grow with it, moving to the left. A flat dotted line is silence. */
@Composable
internal fun VoiceWave(dictation: Dictation, color: Color, modifier: Modifier) {
    val loud by dictation.loud.collectAsStateWithLifecycle()
    // A long message must not end because the screen went dark.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    Canvas(modifier.semantics { contentDescription = "Listening" }) {
        val w = 3.dp.toPx()
        val step = 6.dp.toPx()
        val n = (size.width / step).toInt().coerceIn(1, Dictation.BARS)
        val left = (size.width - n * step + step - w) / 2 + w / 2
        val shown = loud.takeLast(n)
        for (i in 0 until n) {
            val l = shown.getOrNull(i - (n - shown.size))
            val h = (size.height - w) * (l ?: 0f) / 2
            val x = left + i * step
            drawLine(color.copy(alpha = if (l == null) 0.35f else 1f), Offset(x, center.y - h), Offset(x, center.y + h + 0.01f), w, StrokeCap.Round)
        }
    }
}

@Composable
internal fun RoundButton(glyph: Glyph, label: String, fill: Color, color: Color, size: Dp = 44.dp, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(size).clip(CircleShape).background(fill).clickable(enabled = enabled, onClickLabel = label, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(glyph, color, size * 0.48f) }
}

/** Unfolding or turning the phone starts the screen over. That isn't leaving. */
internal tailrec fun Context.isTurning(): Boolean = when (this) {
    is Activity -> isChangingConfigurations
    is ContextWrapper -> baseContext.isTurning()
    else -> false
}
