package dev.opencoms.phone

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import dev.opencoms.protocol.ButtonActions
import dev.opencoms.protocol.ButtonChoices
import dev.opencoms.protocol.ButtonSetup
import dev.opencoms.protocol.ButtonWire
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.WatchButton
import dev.opencoms.protocol.WatchButtons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlin.math.cos
import kotlin.math.sin

/** Which buttons each watch has (it tells us) and what they do (chosen here), both by the watch's node id. */
class ButtonCenter(private val context: Context, private val scope: CoroutineScope) : DataClient.OnDataChangedListener {
    private val prefs = context.getSharedPreferences("opencoms_watch_buttons", Context.MODE_PRIVATE)

    private val _all = MutableStateFlow<Map<String, WatchButtons>>(emptyMap())
    val all: StateFlow<Map<String, WatchButtons>> = _all.asStateFlow()

    private val _choices = MutableStateFlow(
        prefs.all.mapValues { (_, v) -> runCatching { Protocol.json.decodeFromString(ButtonChoices.serializer(), v as String) }.getOrDefault(ButtonChoices()) },
    )
    val choices: StateFlow<Map<String, ButtonChoices>> = _choices.asStateFlow()

    fun open() {
        scope.launch {
            try {
                val data = Wearable.getDataClient(context)
                data.addListener(this@ButtonCenter).await()
                val items = data.getDataItems(Uri.parse("wear://*${ButtonWire.PATH_HAS}")).await()
                try {
                    items.forEach(::read)
                } finally {
                    items.release()
                }
            } catch (e: Exception) {
                Log.w(TAG, "can't read the watches' buttons", e)
            }
        }
    }

    fun close() {
        Wearable.getDataClient(context).removeListener(this)
    }

    override fun onDataChanged(events: DataEventBuffer) {
        events.filter { it.type == DataEvent.TYPE_CHANGED }.forEach { read(it.dataItem) }
    }

    private fun read(item: DataItem) {
        if (item.uri.path != ButtonWire.PATH_HAS) return
        val watch = item.uri.host ?: return
        val json = DataMapItem.fromDataItem(item).dataMap.getString(ButtonWire.KEY) ?: return
        val has = runCatching { Protocol.json.decodeFromString(WatchButtons.serializer(), json) }.getOrNull() ?: return
        _all.update { it + (watch to has) }
    }

    fun choose(watch: String, button: String, action: String) {
        val new = ButtonChoices(_choices.value[watch]?.by.orEmpty() + (button to action))
        _choices.update { it + (watch to new) }
        val json = Protocol.json.encodeToString(ButtonChoices.serializer(), new)
        prefs.edit().putString(watch, json).apply()
        scope.launch {
            try {
                val req = PutDataMapRequest.create(ButtonWire.doPath(watch))
                req.dataMap.putString(ButtonWire.KEY, json)
                Wearable.getDataClient(context).putDataItem(req.asPutDataRequest().setUrgent()).await()
            } catch (e: Exception) {
                Log.w(TAG, "can't tell the watch what its buttons do", e)
            }
        }
    }

    private companion object {
        const val TAG = "OpenComsButtons"
    }
}

internal fun actionLabel(action: String, b: WatchButton): String = when (action) {
    ButtonActions.TALK -> "Talk"
    ButtonActions.REPLAY -> "Play or stop the answer"
    ButtonActions.NEXT -> "Next agent"
    ButtonActions.PREVIOUS -> "Previous agent"
    ButtonActions.PHONE -> "Open chat on phone"
    else -> b.normal
}

/** One watch: where its buttons are and what each does in OpenComs. */
@Composable
internal fun WatchButtonsScreen(center: ButtonCenter, watch: Watch, onForget: () -> Unit = {}, onBack: () -> Unit) {
    val all by center.all.collectAsStateWithLifecycle()
    val choices by center.choices.collectAsStateWithLifecycle()
    val buttons = all[watch.id]?.buttons.orEmpty()
    val mine = choices[watch.id] ?: ButtonChoices()
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    val button = buttons.firstOrNull { it.id == picking }
    val back: () -> Unit = { if (button != null) picking = null else onBack() }
    BackHandler(onBack = back)
    Page(back, title = button?.name ?: watch.name) {
        Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
            ButtonIcon(buttons.map { it.at }, Muted, 168.dp, lit = if (button != null) listOf(button.at) else buttons.filter { mine.of(it) != ButtonActions.NORMAL }.map { it.at })
        }
        if (button == null) {
            val version = (watch.version as? WatchVersion.Is)?.let { " · Version ${it.about.version}" }.orEmpty()
            Text(watchLabel(watch.link) + version, color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(20.dp))
            if (buttons.isEmpty()) Heading("No buttons yet", "Open OpenComs on the watch once while it's connected to this phone.")
            else CardGroup {
                buttons.forEachIndexed { i, b ->
                    if (i > 0) RowDivider()
                    ListRow(b.name, actionLabel(mine.of(b), b), onClick = { if (!b.fixed) picking = b.id }, leading = { ButtonIcon(listOf(b.at), Ink) }) {
                        if (b.locked && mine.of(b) != ButtonActions.NORMAL) {
                            Pill("Set up", Warn)
                            Spacer(Modifier.size(8.dp))
                        }
                        if (!b.fixed) Icon(Glyph.NEXT, Muted, 18.dp)
                    }
                }
            }
            if (watch.link == WatchLink.AWAY) {
                Spacer(Modifier.height(12.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QuietButton("Forget this watch", Bad, onForget) }
            }
        } else {
            val now = mine.of(button)
            CardGroup {
                ButtonActions.all.forEachIndexed { i, a ->
                    if (i > 0) RowDivider()
                    ListRow(
                        actionLabel(a, button), if (a == ButtonActions.TALK) "Press to talk, press again to send" else null,
                        onClick = { center.choose(watch.id, button.id, a) }, leading = { Tick(a == now) },
                    ) {}
                }
            }
            if (button.locked && now != ButtonActions.NORMAL) {
                Spacer(Modifier.height(24.dp))
                Heading("One step left", "Samsung keeps this button locked. Run this once on the computer your watch is connected to, then open OpenComs on the watch.")
                Spacer(Modifier.height(16.dp))
                CommandBox(ButtonSetup.COMMAND)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** A watch face with its buttons at the edge. [lit] ones stand out. */
@Composable
internal fun ButtonIcon(at: List<Float?>, color: Color, size: Dp = 32.dp, lit: List<Float?> = emptyList()) {
    Canvas(Modifier.size(size)) {
        val r = this.size.minDimension * 0.36f
        val w = this.size.minDimension * 0.07f
        drawCircle(color, r, style = Stroke(w))
        for (a in at) {
            val deg = Math.toRadians((a ?: 0f).toDouble())
            val dir = Offset(cos(deg).toFloat(), sin(deg).toFloat())
            val side = Offset(-dir.y, dir.x) * (r * 0.16f)
            val c = center + dir * (r + w * 1.5f)
            drawLine(if (a in lit) Brand else color, c - side, c + side, w * 1.3f, StrokeCap.Round)
        }
    }
}
