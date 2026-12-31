package dev.opencoms.phone

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Markdown
import dev.opencoms.protocol.MdBlock
import dev.opencoms.protocol.screen
import dev.opencoms.protocol.withoutScreen
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.launch

/**
 * One AI on the whole screen: tap to talk, tap to send. The widgets open it, also on the
 * Z Flip's cover screen, so it has to work in a small square.
 */
class TalkActivity : ComponentActivity() {
    private val hub get() = (application as OpenComsApp).hub
    private val contactId = mutableStateOf("")
    /** The reply that was put away or was already there when the screen opened. */
    private val hidden = mutableStateOf<String?>(null)
    /** The message from outside this chat that the person chose to answer (ChatItem.via). */
    private val replyTo = mutableStateOf<String?>(null)

    /** Requests the person put off here. They stay in the chat and in the notifications. */
    private val later = mutableStateListOf<String>()

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) start() else hub.dictation.noMicrophone()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        open(intent)
        setContent { OpenComsTheme { Screen() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        hub.dictation.drop()
        open(intent)
    }

    private fun open(intent: Intent) {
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
        // One that was sent isn't its business any more. Unfolding the phone isn't leaving.
        if (!isChangingConfigurations) hub.dictation.drop()
    }

    @Composable
    private fun Screen() {
        val items by hub.items.collectAsStateWithLifecycle()
        val busy by hub.busy.collectAsStateWithLifecycle()
        val now by hub.dictation.now.collectAsStateWithLifecycle()
        val note by hub.dictation.note.collectAsStateWithLifecycle()
        val playing by hub.tts.playing.collectAsStateWithLifecycle()
        val contact = hub.contacts().let { all -> all.firstOrNull { it.id == contactId.value } ?: all.first() }
        val last = items.lastOrNull { it.agent == contact.id }
        val reply = last?.takeIf { !it.fromUser && it.id != hidden.value }
        val doing by hub.doing.collectAsStateWithLifecycle()
        val approvals by hub.approvals.state.collectAsStateWithLifecycle()
        val answering by hub.approvals.sending.collectAsStateWithLifecycle()
        // Its agent stands still until the answer, so a request comes before everything here.
        val ask = approvals?.open.orEmpty().firstOrNull { it.id !in later }
        if (ask != null && now == null) {
            LifecycleResumeEffect(ask.id) {
                hub.approvalAlerts.onShown(ask.id)
                onPauseOrDispose { hub.approvalAlerts.onHidden() }
            }
            return Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = PageEdge)) {
                ApprovalPage(ask, answering[ask.id], onBack = { later += ask.id }) { hub.approvals.answer(ask, it) }
            }
        }
        val page: (@Composable () -> Unit)? =
            if (now == null && reply?.reply?.screen != null) ({ ScreenOf(reply, Color(Brands.of(contact.kind, contact.name).accent), hub.files) }) else null
        TalkScreen(
            contact,
            mood = when {
                now != null -> "listening"
                playing?.agent == contact.id -> "talking"
                contact.id in busy -> "thinking"
                else -> "idle"
            },
            words = when {
                now != null -> now?.words.orEmpty()
                // Next to a picture there may be no text: then what was said about it.
                reply != null -> reply.reply?.withoutScreen?.text.takeIf { reply.reply?.screen != null } ?: reply.text.ifBlank { reply.reply?.spoken.orEmpty() }
                else -> last?.takeIf { it.fromUser }?.via?.let { Hub.SENT_OUTSIDE }.orEmpty()
            },
            problem = note?.let { if (it.fix == Dictation.Fix.LINK) "${it.text} Open OpenComs, Settings, Voice." else it.text } ?: doingWords(doing[contact.id]),
            waiting = note == null || note?.fix == Dictation.Fix.WAIT,
            dictation = hub.dictation,
            onStart = ::start,
            onSend = {
                val about = replyTo.value
                hub.dictation.send(nothing = { replyTo.value = about }) { words -> hub.sendFromPhone(contact.id, words, replyTo = about) }
                // Only one message answers the sender. The next one goes to the computer.
                replyTo.value = null
            },
            onCancel = hub.dictation::drop,
            onTap = tap@{
                if (now != null) return@tap
                if (note?.fix == Dictation.Fix.SEND_AGAIN) {
                    hub.dictation.again()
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
            page = page,
            to = items.firstOrNull { it.id == replyTo.value }?.via?.let { Hub.writer(contact.name, it) },
        )
        // It comes while the person talks. What was said waits in the chat.
        if (ask != null) Box(Modifier.safeDrawingPadding().padding(horizontal = PageEdge)) { ApprovalBanner(listOf(ask)) { hub.dictation.stop() } }
    }

    private fun start() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        hub.tts.stop()
        hub.dictation.start(contactId.value, onPage = true)
    }

    companion object {
        const val EXTRA_CONTACT = "contact"
        const val EXTRA_SHOW_REPLY = "show_reply"
        const val EXTRA_REPLY_TO = "reply_to"
    }
}

@Composable
internal fun TalkScreen(contact: Hub.Contact, mood: String, words: String, problem: String?, dictation: Dictation, onStart: () -> Unit, onSend: () -> Unit, onCancel: () -> Unit, onTap: () -> Unit, onReply: ((String) -> Unit)? = null, to: String? = null, waiting: Boolean = false, page: (@Composable () -> Unit)? = null) {
    val brand = Brands.of(contact.kind, contact.name)
    val accent = Color(brand.accent)
    val listening = mood == "listening"
    BoxWithConstraints(
        Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, indication = null, enabled = !listening, onClickLabel = "Play the last answer", onClick = onTap)
            .safeDrawingPadding().padding(16.dp),
    ) {
        val d = minOf(maxWidth, maxHeight)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (words.isBlank() && page == null) {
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
                            if (plain == null || page != null) CompositionLocalProvider(LocalReply provides onReply) {
                                Column(Modifier.fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    if (words.isNotBlank()) RichText(words, accent, Modifier.fillMaxWidth())
                                    page?.invoke()
                                }
                            }
                            else Text(
                                plain, color = Ink, fontSize = size.sp, lineHeight = (size * 1.35f).sp, textAlign = TextAlign.Center,
                                modifier = Modifier.verticalScroll(scroll),
                            )
                        }
                    }
                }
            }
            // Short and in the middle: the cameras of a Z Flip are at the bottom right.
            if (listening) {
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoundButton(Glyph.CLOSE, "Cancel", Card, Ink, 52.dp, onClick = onCancel)
                    VoiceWave(dictation, accent, Modifier.padding(horizontal = 14.dp).width(104.dp).height(40.dp))
                    RoundButton(Glyph.SEND, "Send", accent, Bg, 52.dp, onClick = onSend)
                }
            } else {
                if (problem != null) Text(problem, color = if (waiting) Muted else Warn, fontSize = 16.sp, lineHeight = 21.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp))
                SoftButton("Tap to talk" + if (to == null) "" else " to $to", glyph = Glyph.MIC, onClick = onStart)
            }
        }
    }
}
