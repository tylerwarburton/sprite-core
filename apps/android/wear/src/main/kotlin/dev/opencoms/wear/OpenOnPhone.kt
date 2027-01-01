package dev.opencoms.wear

import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.opencoms.ui.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Text
import androidx.wear.remote.interactions.RemoteActivityHelper
import dev.opencoms.protocol.AiBrand
import dev.opencoms.protocol.OpenAnswer
import dev.opencoms.protocol.OpenRequest
import dev.opencoms.protocol.OpenWire
import dev.opencoms.protocol.Protocol
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import java.util.UUID

/** How opening something on the phone is going. [app] = the agent's own app, which the phone has too. */
data class OnPhone(val request: OpenRequest, val phase: Phase, val app: String? = null) {
    enum class Phase(val text: String) {
        OPENING("Opening…"),
        OPEN("On your phone"),
        LOCKED("Unlock your phone"),
        UNREACHABLE("Can't reach your phone"),
        SILENT("Your phone didn't answer"),
        FAILED("Couldn't open it"),
    }
}

/** Opens a chat or a request on the phone this watch talks to (see [OpenWire]). */
class PhoneOpener(
    private val scope: CoroutineScope,
    private val node: suspend () -> String?,
    private val send: suspend (path: String, data: ByteArray, node: String) -> Boolean,
    /** Without a node, on any phone this watch is connected to. */
    private val start: suspend (link: String, node: String?) -> Unit,
) {
    private val _state = MutableStateFlow<OnPhone?>(null)
    val state: StateFlow<OnPhone?> = _state.asStateFlow()

    private var job: Job? = null
    @Volatile private var waiting: Pair<String, CompletableDeferred<OpenAnswer>>? = null

    fun chat(contactId: String, app: Boolean = false) = open(OpenRequest(UUID.randomUUID().toString(), chat = contactId, app = app))
    fun ask(id: String) = open(OpenRequest(UUID.randomUUID().toString(), ask = id))

    /** A web page, in the phone's browser. */
    fun link(url: String) {
        val r = OpenRequest(UUID.randomUUID().toString(), url = url)
        if (OpenWire.isWeb(url)) open(r) else {
            job?.cancel()
            _state.value = OnPhone(r, OnPhone.Phase.FAILED)
        }
    }

    /** Where to get the phone app, on a phone that doesn't have it yet and so can't answer. */
    @Synchronized
    fun getApp() {
        val r = OpenRequest(UUID.randomUUID().toString(), url = GET_APP)
        job?.cancel()
        _state.value = OnPhone(r, OnPhone.Phase.OPENING)
        job = scope.launch {
            try {
                withTimeout(TIMEOUT_MS) { start(GET_APP, null) }
                show(r, OnPhone.Phase.OPEN)
            } catch (e: TimeoutCancellationException) {
                show(r, OnPhone.Phase.SILENT)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(WatchHub.TAG, "no phone to get the app on", e)
                show(r, OnPhone.Phase.UNREACHABLE)
            }
        }
    }

    @Synchronized
    private fun open(r: OpenRequest) {
        job?.cancel()
        _state.value = OnPhone(r, OnPhone.Phase.OPENING)
        job = scope.launch {
            val phone = node() ?: return@launch show(r, OnPhone.Phase.UNREACHABLE)
            val answer = CompletableDeferred<OpenAnswer>()
            waiting = r.id to answer
            if (!send(OpenWire.PATH, Protocol.json.encodeToString(OpenRequest.serializer(), r).encodeToByteArray(), phone)) return@launch show(r, OnPhone.Phase.UNREACHABLE)
            try {
                val a = withTimeout(TIMEOUT_MS) { answer.await() }
                withTimeout(TIMEOUT_MS) { start(r.link, phone) }
                show(r, if (a.locked) OnPhone.Phase.LOCKED else OnPhone.Phase.OPEN, a.app)
            } catch (e: TimeoutCancellationException) {
                show(r, OnPhone.Phase.SILENT)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(WatchHub.TAG, "can't open on the phone", e)
                show(r, OnPhone.Phase.FAILED)
            }
        }
    }

    /** Only while the person is still waiting for this one. */
    private fun show(r: OpenRequest, phase: OnPhone.Phase, app: String? = null) {
        if (_state.value?.request == r) _state.value = OnPhone(r, phase, app)
    }

    fun onAnswer(data: ByteArray) {
        val a = Protocol.json.decodeFromString(OpenAnswer.serializer(), data.decodeToString())
        waiting?.takeIf { it.first == a.id }?.second?.complete(a)
    }

    fun close() {
        _state.value = null
    }

    companion object {
        const val TIMEOUT_MS = 8_000L

        /** The phone app has the same ID as this one. */
        internal val GET_APP = if (BuildConfig.PLAY) "market://details?id=${BuildConfig.APPLICATION_ID}" else "https://github.com/tylerwarburton/sprite-core/releases"

        /** Wear OS opens the link on the phone, which an app there couldn't do from the background. */
        suspend fun startOnPhone(context: Context, link: String, node: String?) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE)
            val done = RemoteActivityHelper(context).startRemoteActivity(intent, node)
            runInterruptible(Dispatchers.IO) { done.get() }
        }
    }
}

/** Set around an agent's page: opens its chat on the phone. */
internal val LocalOpenOnPhone = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun PhoneIcon(color: Color, size: Dp) {
    Canvas(Modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val line = Stroke(2f * u, cap = StrokeCap.Round)
        drawRoundRect(color, Offset(6.5f * u, 2.5f * u), Size(11f * u, 19f * u), CornerRadius(2.5f * u), style = line)
        drawLine(color, Offset(11f * u, 18f * u), Offset(13f * u, 18f * u), 2f * u, StrokeCap.Round)
    }
}

@Composable
internal fun PhoneButton(onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick).semantics { contentDescription = "Open on phone" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(Color(0xFF181D25)), contentAlignment = Alignment.Center) { PhoneIcon(Color.White, 20.dp) }
    }
}

/** Over everything, for a moment. A tap puts it away. */
@Composable
internal fun OnPhonePage(now: OnPhone, brand: AiBrand?, onApp: () -> Unit, onClose: () -> Unit) {
    LaunchedEffect(now) {
        if (now.phase != OnPhone.Phase.OPENING) {
            delay(if (now.app != null) 7_000 else 4_000)
            onClose()
        }
    }
    val good = now.phase == OnPhone.Phase.OPENING || now.phase == OnPhone.Phase.OPEN
    Column(
        Modifier.fillMaxSize().background(Color.Black)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = "Close", onClick = onClose).padding(horizontal = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        PhoneIcon(if (now.phase == OnPhone.Phase.OPENING) Muted else if (good) Color(0xFF68D391) else Color(0xFFF6AD55), 48.dp)
        Spacer(Modifier.height(8.dp))
        Text(now.phase.text, color = Color.White, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        if (now.app != null && brand != null) {
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.heightIn(min = 48.dp).clip(CircleShape).background(Color(0xFF181D25)).clickable(onClick = onApp).padding(start = 6.dp, end = 16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AiBadge(brand, "idle", Modifier.size(38.dp))
                Text("${now.app} app", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
