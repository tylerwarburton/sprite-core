package dev.opencoms.phone

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.opencoms.protocol.Protocol
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

/** The person's order of the agents, by vendor. A new one goes to the end. The watch and the widgets follow it. */
class AgentOrder(saved: String?, private val save: (String) -> Unit) {
    private val _vendors = MutableStateFlow(saved?.let { runCatching { Protocol.json.decodeFromString(IDS, it) }.getOrNull() }.orEmpty())
    val vendors: StateFlow<List<String>> = _vendors.asStateFlow()

    /** Several at once, as on the first start, come in the app's own order. */
    @Synchronized
    fun saw(vendors: List<String>) = keep(_vendors.value + vendors.distinct().filter { it !in _vendors.value }.sortedBy(::usual))

    /** [shown] is what the person saw and arranged. One that isn't there now, such as a stopped one, keeps its place. */
    @Synchronized
    fun arrange(shown: List<String>) {
        val new = shown.distinct()
        val next = new.iterator()
        keep((_vendors.value + new).distinct().map { if (it in new) next.next() else it })
    }

    fun rank(vendor: String): Int = _vendors.value.indexOf(vendor).takeIf { it >= 0 } ?: (_vendors.value.size + usual(vendor))

    private fun usual(vendor: String) = Vendors.all.indexOfFirst { it.id == vendor }.takeIf { it >= 0 } ?: Vendors.all.size

    private fun keep(next: List<String>) {
        if (next == _vendors.value) return
        _vendors.value = next
        save(Protocol.json.encodeToString(IDS, next))
    }

    private companion object {
        val IDS = ListSerializer(String.serializer())
    }
}

/** Dragging the things of a row or a list into another order. */
@Stable
internal class Reorder(private val axis: Orientation, private val onMoved: () -> Unit = {}) {
    var held by mutableStateOf<String?>(null)
        private set
    private var order by mutableStateOf<List<String>?>(null)

    /** Start and length of each one that is on the screen. */
    private val places = mutableStateMapOf<String, Pair<Float, Float>>()

    /** Where the middle of the held one is. */
    private var at by mutableFloatStateOf(0f)

    /** The order just changed and nothing is at its new place yet. */
    private var moving = false

    /** [all] as it is while dragging. */
    fun <T> of(all: List<T>, id: (T) -> String): List<T> = order?.let { o -> all.sortedBy { o.indexOf(id(it)).takeIf { i -> i >= 0 } ?: o.size } } ?: all

    fun start(id: String, all: List<String>) {
        val (from, size) = places[id] ?: return
        order = all
        at = from + size / 2
        moving = false
        held = id
    }

    fun move(by: Offset) {
        val id = held ?: return
        val now = order ?: return
        at += along(by)
        val half = (places[id]?.second ?: return) / 2
        if (moving) return
        val others = now - id
        val mine = now.indexOf(id)
        // Its edge has to pass the middle of another one, since the chosen agent is much wider than the rest.
        // One without a place has scrolled away and stays on its side.
        val before = others.count { o ->
            val left = now.indexOf(o) < mine
            places[o]?.let { (from, size) -> from + size / 2 < (if (left) at - half else at + half) } ?: left
        }
        val next = others.take(before) + id + others.drop(before)
        if (next == now) return
        moving = true
        order = next
        onMoved()
    }

    /** The new order. It stays on the screen until [settled], when whoever keeps it has it. */
    fun drop(): List<String> {
        held = null
        return order.orEmpty()
    }

    fun settled() { order = null }

    fun placed(id: String, from: Offset, width: Int, height: Int) {
        moving = false
        places[id] = along(from) to (if (axis == Orientation.Horizontal) width else height).toFloat()
    }

    fun gone(id: String) { places -= id }

    /** How far the held one is from its place in the row. */
    fun shift(id: String): Float = if (id != held) 0f else places[id]?.let { (from, size) -> at - from - size / 2 } ?: 0f

    private fun along(o: Offset) = if (axis == Orientation.Horizontal) o.x else o.y

    val horizontal get() = axis == Orientation.Horizontal
}

@Composable
internal fun rememberReorder(axis: Orientation, onMoved: () -> Unit = {}): Reorder {
    val r = remember { Reorder(axis, onMoved) }
    LaunchedEffect(r.held) {
        if (r.held == null) {
            delay(200)
            r.settled()
        }
    }
    return r
}

/** For the whole thing that moves. */
@Composable
internal fun Modifier.moves(r: Reorder, id: String): Modifier {
    DisposableEffect(id) { onDispose { r.gone(id) } }
    val held = r.held == id
    return zIndex(if (held) 1f else 0f)
        .onPlaced { r.placed(id, it.positionInParent(), it.size.width, it.size.height) }
        // Without a layout of its own in between, the place would already have the shift below in it.
        .padding(0.dp)
        .graphicsLayer {
            if (r.horizontal) translationX = r.shift(id) else translationY = r.shift(id)
            if (held && r.horizontal) {
                scaleX = 1.08f
                scaleY = 1.08f
            }
        }
}

/** For what the finger takes hold of. [hold]: only after a long press, where a tap or a swipe means something else. */
@Composable
internal fun Modifier.grip(r: Reorder, id: String, all: List<String>, hold: Boolean, onDone: (List<String>) -> Unit): Modifier {
    val buzz = LocalHapticFeedback.current
    val ids by rememberUpdatedState(all)
    val done by rememberUpdatedState(onDone)
    return pointerInput(r, id, hold) {
        val start = { _: Offset ->
            r.start(id, ids)
            buzz.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        val end = { if (r.held == id) done(r.drop()) }
        val move = { change: PointerInputChange, by: Offset ->
            change.consume()
            r.move(by)
        }
        if (hold) detectDragGesturesAfterLongPress(start, end, end, move) else detectDragGestures(start, end, end, move)
    }
}
