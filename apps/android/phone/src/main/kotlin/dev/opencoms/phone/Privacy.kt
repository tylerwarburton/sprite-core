package dev.opencoms.phone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The public page with the privacy policy. Google Play wants a link to it inside the app. Null hides the links. */
internal val PRIVACY_POLICY: String? = "https://opencoms.app/privacy/"

/** Reports go to the project, whichever relay the phone is paired through. */
internal const val PROJECT_RELAY = "https://relay.opencoms.app"

/** What the same relay was called before. Phones paired there move by themselves (RelayLink.move). */
internal const val FORMER_RELAY = "https://opencoms-relay.tylerw9954.workers.dev"

/** The same address for agents, by the name the relay has now. */
internal fun currentAddress(url: String): String = if (url.startsWith("$FORMER_RELAY/")) PROJECT_RELAY + url.removePrefix(FORMER_RELAY) else url

/** [id] is what the relay knows (packages/relay/src/reports.ts). */
internal enum class ReportReason(val id: String, val label: String) {
    HARMFUL("harmful", "Harmful or dangerous"),
    SEXUAL("sexual", "Sexual"),
    HATEFUL("hateful", "Hateful"),
    WRONG("wrong", "Wrong or misleading"),
    OTHER("other", "Something else"),
}

/** What a report holds: the answer, the agent, the reason and the note. Nothing about the person or the rest of the chat. */
internal fun reportBody(item: ChatItem, agent: String, reason: ReportReason, note: String): String = buildJsonObject {
    put("agent", agent)
    put("reason", reason.id)
    put("text", reportedText(item).take(4000))
    if (note.isNotBlank()) put("note", note.trim().take(1000))
    put("app", versionLabel)
}.toString()

private fun reportedText(item: ChatItem) = item.text.ifBlank { item.attachments.joinToString { "[${it.kind}: ${it.name ?: "no name"}]" } }

private val web by lazy { OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build() }

internal suspend fun sendReport(body: String, relay: String = PROJECT_RELAY): Result<Unit> = withContext(Dispatchers.IO) {
    runCatching {
        val code = try {
            web.newCall(Request.Builder().url("$relay/v0/reports").post(body.toRequestBody("application/json".toMediaType())).build()).execute().use { it.code }
        } catch (e: IOException) {
            throw IOException("No connection. Try again.", e)
        }
        if (code == 429) throw IOException("That's a lot of reports. Try again in an hour.")
        if (code !in 200..299) throw IOException("That didn't work. Try again later.")
    }
}

/** Covers the chat, which stays as it was underneath. */
@Composable
internal fun ReportPage(item: ChatItem, agent: String, name: String, onBack: () -> Unit, send: suspend (String) -> Result<Unit> = { sendReport(it) }) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    var reason by remember { mutableStateOf<ReportReason?>(null) }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Box(Modifier.fillMaxSize().background(Bg).pointerInput(Unit) { detectTapGestures {} }) {
        if (sent) return@Box Page(onBack, title = "Report", centered = true, bottom = { BigButton("Done", onClick = onBack) }) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Icon(Glyph.CHECK, Good, 72.dp) }
            Spacer(Modifier.height(16.dp))
            Heading("Thanks, we got it")
        }
        Page(onBack, title = "What's wrong with it?", bottom = {
            error?.let { Text(it, color = Bad, fontSize = 15.sp, modifier = Modifier.padding(bottom = 8.dp)) }
            BigButton(if (busy) "Sending…" else "Send report", enabled = reason != null && !busy) {
                val why = reason ?: return@BigButton
                busy = true
                error = null
                scope.launch {
                    send(reportBody(item, agent, why, note)).onSuccess { sent = true }.onFailure { error = it.message }
                    busy = false
                }
            }
        }) {
            Lead("OpenComs gets this answer from $name, not the rest of the chat")
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).padding(16.dp)) {
                Text(reportedText(item), color = Muted, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(16.dp))
            CardGroup {
                ReportReason.entries.forEachIndexed { i, r ->
                    if (i > 0) RowDivider()
                    ListRow(r.label, onClick = { reason = r }, leading = { Tick(reason == r) }) {}
                }
            }
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = note, onValueChange = { note = it.take(1000) }, placeholder = { Text("Add a note (optional)", color = Muted) },
                shape = RoundedCornerShape(16.dp), maxLines = 4, modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
internal fun PrivacyScreen(hub: Hub, onBack: () -> Unit, policy: String? = PRIVACY_POLICY) {
    val chats by hub.items.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var asking by remember { mutableStateOf(false) }
    Page(onBack, title = "Privacy") {
        Spacer(Modifier.height(12.dp))
        CardGroup {
            if (policy != null) {
                ListRow("Privacy policy", onClick = { openUrl(context, policy) }, leading = { Tile(Glyph.FILE) }) { RowStatus(false) }
                RowDivider()
            }
            ListRow(
                "Delete all chats", if (chats.isEmpty()) "No chats on this phone" else null, onClick = { asking = chats.isNotEmpty() },
                leading = { Tile(Glyph.CLOSE, if (chats.isEmpty()) Muted else Bad) },
            ) {}
        }
        if (asking && chats.isNotEmpty()) {
            Spacer(Modifier.height(28.dp))
            Heading("Delete every message?", "Also the pictures and files in them. This can't be undone.")
            Spacer(Modifier.height(8.dp))
            Text(
                "Your agents may keep their own copy.", color = Muted, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
            )
            Column(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                QuietButton("Delete", Bad) {
                    hub.deleteChats()
                    asking = false
                }
                QuietButton("Keep them") { asking = false }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
