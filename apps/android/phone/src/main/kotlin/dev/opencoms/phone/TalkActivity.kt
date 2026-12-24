package dev.opencoms.phone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Markdown
import dev.opencoms.protocol.MdBlock
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.VoiceWire
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One AI, hold to talk, like on the watch. The widgets open it, also on the
 * Z Flip's cover screen, so it has to work in a small square.
 */
class TalkActivity : ComponentActivity() {
    private val hub get() = (application as OpenComsApp).hub
    private val contactId = mutableStateOf("")
    private val listening = mutableStateOf(false)
    private val heard = mutableStateOf("")
    private val problem = mutableStateOf<String?>(null)
    /** The reply that was put away or was already there when the screen opened. */
    private val hidden = mutableStateOf<String?>(null)
    private var job: Job? = null
    private var released = CompletableDeferred<Unit>()

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        problem.value = if (ok) null else "OpenComs needs the microphone to hear you"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        open(intent)
        setContent { OpenComsTheme { Screen() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        open(intent)
    }

    private fun open(intent: Intent) {
        stopListening()
        val before = contactId.value
        contactId.value = intent.getStringExtra(EXTRA_CONTACT).orEmpty()
        if (contactId.value == Hub.DEMO) {
            // No AI connected yet: that starts in the main app.
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
            return
        }
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            hub.onHidden(before)
            hub.onShown(contactId.value)
        }
        problem.value = null
        // The widget's card showed this reply, so the screen goes on with it.
        hidden.value = if (intent.getBooleanExtra(EXTRA_SHOW_REPLY, false)) null else hub.items.value.lastOrNull { it.agent == contactId.value }?.id
        hub.relay.nudge()
    }

    override fun onResume() {
        super.onResume()
        // Finishing when no AI is connected: then there is no chat to show.
        if (!isFinishing) hub.onShown(contactId.value)
    }

    override fun onPause() {
        super.onPause()
        hub.onHidden(contactId.value)
    }

    override fun onStop() {
        super.onStop()
        // A message that was already let go still gets sent.
        if (!released.isCompleted) stopListening()
    }

    @Composable
    private fun Screen() {
        val items by hub.items.collectAsStateWithLifecycle()
        val busy by hub.busy.collectAsStateWithLifecycle()
        val playing by hub.tts.playing.collectAsStateWithLifecycle()
        val contact = hub.contacts().let { all -> all.firstOrNull { it.id == contactId.value } ?: all.first() }
        val last = items.lastOrNull { it.agent == contact.id }
        val reply = last?.takeIf { !it.fromUser && it.id != hidden.value }
        TalkScreen(
            contact,
            mood = when {
                listening.value -> "listening"
                playing?.agent == contact.id -> "talking"
                contact.id in busy -> "thinking"
                else -> "idle"
            },
            words = when {
                listening.value -> heard.value
                // Next to a picture there may be no text: then what was said about it.
                else -> reply?.let { it.text.ifBlank { it.reply?.spoken.orEmpty() } }.orEmpty()
            },
            problem = problem.value,
            onStart = { start(contact.id) },
            onEnd = { released.complete(Unit) },
            onTap = {
                val lastReply = items.lastOrNull { it.agent == contact.id && !it.fromUser }
                if (reply != null) {
                    hub.tts.stop()
                    hidden.value = reply.id
                } else if (lastReply?.reply != null && last == lastReply) {
                    hidden.value = null
                    hub.tts.speak(lastReply.reply, Cast.byId(contact.id), agent = contact.id)
                }
            },
        )
    }

    private fun start(contact: String) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        stopListening()
        hub.tts.stop()
        problem.value = null
        heard.value = ""
        val done = CompletableDeferred<Unit>()
        released = done
        val center = VoiceCenter.get(this)
        if (center.listenerToTry(center.aiFor(contact)) == null) {
            problem.value = "Speech to text isn't set up yet. Open OpenComs, Settings, Voice."
            return
        }
        listening.value = true
        job = lifecycleScope.launch {
            var press: SpeechPress? = null
            try {
                val result = withContext(Dispatchers.IO) {
                    val p = SpeechPress(open = { part, end, fail -> center.listen(contact, part, end, fail) }, onPartial = { t -> runOnUiThread { if (released === done) heard.value = t } })
                    press = p
                    if (record(done, p::audio)) p.finish() else Result.failure(IllegalStateException("The microphone is busy"))
                }
                result.onSuccess { if (it.isBlank()) problem.value = "I didn't catch that" else hub.sendFromPhone(contact, it.trim()) }
                    .onFailure { problem.value = if (it is IllegalStateException) "The microphone is busy. Close other apps that use it." else "Couldn't hear you. ${center.problem.value ?: Problems.voice(it.message)}" }
            } finally {
                press?.cancel()
                if (released === done) listening.value = false
            }
        }
    }

    private fun stopListening() {
        job?.cancel()
        job = null
        listening.value = false
    }

    /** Records until [done], plus a moment, because people let go during the last word. False when the microphone didn't open. */
    @SuppressLint("MissingPermission") // start() asks first
    private suspend fun record(done: CompletableDeferred<Unit>, onSound: (ByteArray) -> Unit): Boolean {
        val min = AudioRecord.getMinBufferSize(VoiceWire.MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, VoiceWire.MIC_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, VoiceWire.MIC_RATE),
        )
        try {
            if (mic.state != AudioRecord.STATE_INITIALIZED) return false
            mic.startRecording()
            val buf = ByteArray(VoiceWire.MIC_RATE) // room for 0.5 s, so a late read catches up
            var tail = 3
            while (tail > 0) {
                if (done.isCompleted) tail--
                val n = mic.read(buf, 0, buf.size, AudioRecord.READ_NON_BLOCKING)
                if (n < 0) return false
                if (n > 0) onSound(buf.copyOf(n))
                delay(100) // also where a cancelled press stops
            }
            return true
        } finally {
            mic.release()
        }
    }

    companion object {
        const val EXTRA_CONTACT = "contact"
        const val EXTRA_SHOW_REPLY = "show_reply"
    }
}

@Composable
internal fun TalkScreen(contact: Hub.Contact, mood: String, words: String, problem: String?, onStart: () -> Unit, onEnd: () -> Unit, onTap: () -> Unit) {
    val brand = Brands.of(contact.kind, contact.name)
    val accent = Color(brand.accent)
    val listening = mood == "listening"
    BoxWithConstraints(
        Modifier.fillMaxSize().holdToTalk(onStart, onEnd, onTap).semantics {
            contentDescription = "${brand.name}. Press and hold to talk"
            onClick("Play the last answer") { onTap(); true }
            // Screen readers can't hold: one long press starts, the next one sends.
            onLongClick(if (listening) "Send" else "Talk") { if (listening) onEnd() else onStart(); true }
        }.safeDrawingPadding().padding(16.dp),
    ) {
        val d = minOf(maxWidth, maxHeight)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (words.isBlank()) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        AiBadge(brand, mood, Modifier.size(d * 0.68f))
                        Text(brand.name, color = Ink, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        AiBadge(brand, mood, Modifier.size(64.dp))
                        val scroll = rememberScrollState()
                        val blocks = remember(words) { Markdown.parse(words) }
                        // A sentence or two is big and centered. Lists and tables look like they do in the chat.
                        val plain = if (listening) words else (blocks.singleOrNull() as? MdBlock.Paragraph)?.spans?.joinToString("") { it.text }
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            val size = if (words.length <= 60) 24 else 19
                            if (plain == null) RichText(words, accent, Modifier.fillMaxWidth().verticalScroll(scroll))
                            else Text(
                                plain, color = Ink, fontSize = size.sp, lineHeight = (size * 1.35f).sp, textAlign = TextAlign.Center,
                                modifier = Modifier.verticalScroll(scroll),
                            )
                        }
                    }
                }
            }
            // One short line: the cameras of a Z Flip are at the bottom right.
            Row(Modifier.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                if (problem == null && !listening) {
                    Mic(accent, 20.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    problem ?: if (listening) "Let go to send" else "Hold to talk",
                    color = if (problem != null) Warn else if (listening) accent else Muted, fontSize = 16.sp, textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun Mic(color: Color, size: Dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val line = w * 0.1f
        drawRoundRect(color, Offset(w * 0.33f, 0f), Size(w * 0.34f, w * 0.58f), CornerRadius(w * 0.17f))
        drawArc(color, 0f, 180f, false, Offset(w * 0.18f, w * 0.14f), Size(w * 0.64f, w * 0.62f), style = Stroke(line, cap = StrokeCap.Round))
        drawLine(color, Offset(w * 0.5f, w * 0.78f), Offset(w * 0.5f, w * 0.94f), line, StrokeCap.Round)
    }
}

/** Hold = talk until released, quick tap = [onTap]. Moving before the hold starts is a swipe, so it's left alone. */
@Composable
private fun Modifier.holdToTalk(onStart: () -> Unit, onEnd: () -> Unit, onTap: () -> Unit): Modifier {
    val start by rememberUpdatedState(onStart)
    val end by rememberUpdatedState(onEnd)
    val tap by rememberUpdatedState(onTap)
    return pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var up: PointerInputChange? = null
            var over = false
            withTimeoutOrNull(180L) {
                up = waitForUpOrCancellation()
                over = true
            }
            if (over) {
                if (up != null) tap()
                return@awaitEachGesture
            }
            start()
            try {
                do {
                    val e = awaitPointerEvent()
                    e.changes.forEach { it.consume() }
                } while (e.changes.any { it.pressed })
            } finally {
                end()
            }
        }
    }
}
