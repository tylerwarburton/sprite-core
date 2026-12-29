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
import androidx.compose.runtime.CompositionLocalProvider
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
    /** The message from outside this chat that the person chose to answer (ChatItem.via). */
    private val replyTo = mutableStateOf<String?>(null)
    private var job: Job? = null
    /** Let go, and the words aren't in yet. */
    private val sending = mutableStateOf(false)
    /** Messages that found no signal, oldest first. A tap sends them again. */
    private val kept = ArrayDeque<Kept>()
    private class Kept(val contact: String, val press: SpeechPress, val replyTo: String?)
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
        replyTo.value = intent.getStringExtra(EXTRA_REPLY_TO)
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
                reply != null -> reply.text.ifBlank { reply.reply?.spoken.orEmpty() }
                else -> last?.takeIf { it.fromUser }?.via?.let { Hub.SENT_OUTSIDE }.orEmpty()
            },
            problem = problem.value,
            onStart = { start(contact.id) },
            onEnd = {
                if (listening.value) sending.value = true
                released.complete(Unit)
            },
            onTap = tap@{
                if (kept.isNotEmpty()) {
                    sendKept()
                    return@tap
                }
                val lastReply = items.lastOrNull { it.agent == contact.id && !it.fromUser }
                if (reply != null) {
                    hub.tts.stop()
                    hidden.value = reply.id
                } else if (lastReply?.reply != null && last == lastReply) {
                    hidden.value = null
                    hub.tts.speak(lastReply.reply, Cast.byId(contact.id), agent = contact.id)
                }
            },
            onReply = { hub.tts.stop(); hub.sendFromPhone(contact.id, it, replyTo = reply?.takeIf { r -> r.via != null }?.id) },
            to = items.firstOrNull { it.id == replyTo.value }?.via?.let { Hub.writer(contact.name, it) },
            sending = sending.value,
        )
    }

    private fun start(contact: String) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        // One that was let go still gets sent, also while the next one is spoken.
        if (!released.isCompleted) stopListening()
        hub.tts.stop()
        problem.value = null
        heard.value = ""
        sending.value = false
        val about = replyTo.value
        val done = CompletableDeferred<Unit>()
        released = done
        val center = VoiceCenter.get(this)
        if (center.listenerFor(center.aiFor(contact)) == null) {
            problem.value = "Speech to text isn't set up yet. Open OpenComs, Settings, Voice."
            return
        }
        listening.value = true
        job = lifecycleScope.launch {
            var press: SpeechPress? = null
            // The next message may already be on screen.
            fun say(why: String) { if (released === done) problem.value = why }
            try {
                val result = withContext(Dispatchers.IO) {
                    val p = SpeechPress(open = { part, end, fail -> center.listen(contact, part, end, fail) }, onPartial = { t -> runOnUiThread { if (released === done) heard.value = t } }, whole = center.whole(contact))
                    press = p
                    if (record(done, p::audio)) p.finish() else Result.failure(IllegalStateException("The microphone is busy"))
                }
                result.onSuccess {
                    if (it.isBlank()) say("I didn't catch that")
                    else {
                        hub.sendFromPhone(contact, it.trim(), replyTo = about)
                        // One reply to that message. What comes next is for the agent on the computer.
                        if (replyTo.value == about) replyTo.value = null
                    }
                    // There is a signal again.
                    if (kept.isNotEmpty()) sendKept()
                }.onFailure {
                    if (it is SpeechPress.NoSignal) {
                        kept += Kept(contact, press!!, about)
                        press = null
                    }
                    say(
                        when (it) {
                            is SpeechPress.NoSignal -> NO_SIGNAL
                            is IllegalStateException -> "The microphone is busy. Close other apps that use it."
                            else -> "Couldn't hear you. ${center.problem.value ?: Problems.voice(it.message)}"
                        },
                    )
                }
            } finally {
                press?.cancel()
                if (released === done) {
                    listening.value = false
                    sending.value = false
                }
            }
        }
    }

    /** The oldest one, and the others after it as long as there is a signal. */
    private fun sendKept() {
        val k = kept.removeFirstOrNull() ?: return
        if (!listening.value) problem.value = "Sending…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { k.press.finish() }
            val why = result.exceptionOrNull()
            if (why is SpeechPress.NoSignal) kept.addFirst(k) else k.press.cancel()
            result.getOrNull()?.takeIf { it.isNotBlank() }?.let { hub.sendFromPhone(k.contact, it.trim(), replyTo = k.replyTo) }
            if (!listening.value) {
                problem.value = when {
                    why is SpeechPress.NoSignal -> NO_SIGNAL
                    why != null -> "Couldn't hear you. ${Problems.voice(why.message)}"
                    result.getOrNull().isNullOrBlank() -> "I didn't catch that"
                    else -> null
                }
            }
            if (why !is SpeechPress.NoSignal && kept.isNotEmpty()) sendKept()
        }
    }

    private fun stopListening() {
        job?.cancel()
        job = null
        listening.value = false
        sending.value = false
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
        const val EXTRA_REPLY_TO = "reply_to"
        private const val NO_SIGNAL = "No signal. Your message is kept: tap to send it."
    }
}

@Composable
internal fun TalkScreen(contact: Hub.Contact, mood: String, words: String, problem: String?, onStart: () -> Unit, onEnd: () -> Unit, onTap: () -> Unit, onReply: ((String) -> Unit)? = null, to: String? = null, sending: Boolean = false) {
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
                            if (plain == null) CompositionLocalProvider(LocalReply provides onReply) { RichText(words, accent, Modifier.fillMaxWidth().verticalScroll(scroll)) }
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
                    problem ?: if (sending) "Sending…" else (if (listening) "Let go to send" else "Hold to talk") + if (to == null) "" else " to $to",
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
