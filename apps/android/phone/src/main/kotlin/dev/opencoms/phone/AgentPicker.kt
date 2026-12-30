package dev.opencoms.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.launch

/** One place in the row per vendor's main agent, with the agents behind it; a family shares one. A helper without a main one stands alone. */
internal fun pickerGroups(contacts: List<Hub.Contact>): List<List<Hub.Contact>> {
    val mains = contacts.filterNot { it.helper }
    val behind = contacts.filter { it.helper }.groupBy { h -> mains.firstOrNull { it.kind == h.kind && it.id.startsWith(Hub.PC) }?.id }
    return mains.groupBy { Vendors.familyOf(it.kind)?.id ?: it.id }.values.map { same -> same.flatMap { listOf(it) + behind[it.id].orEmpty() } } + behind[null].orEmpty().map { listOf(it) }
}

/** Alone, one of a family goes by the family's name; next to a relative it needs its own. */
internal fun pickerName(shown: Hub.Contact, group: List<Hub.Contact>): String {
    val family = Vendors.familyOf(shown.kind) ?: return shown.name
    return if (group.size > 1) Vendors.byId(shown.kind)?.short ?: shown.name else family.name
}

/** All of it, not only an edge. */
private fun LazyListState.shows(key: Any) = layoutInfo.visibleItemsInfo.any { it.key == key && it.offset >= 0 && it.offset + it.size <= layoutInfo.viewportEndOffset }

/** Who to talk to. Held, one can be moved to another place. A second tap opens the menu of the chosen one, which the arrow next to its name is for. */
@Composable
internal fun AgentPicker(contacts: List<Hub.Contact>, selected: String, unread: Set<String>, line: String?, mood: (String) -> String, onSelect: (String) -> Unit, onMenu: (() -> Unit)?, onAdd: () -> Unit, modifier: Modifier = Modifier, onArrange: (List<String>) -> Unit) {
    val all = remember(contacts) { pickerGroups(contacts) }
    val row = rememberLazyListState()
    // The row would follow its first agent to that one's new place and scroll the others away.
    val reorder = rememberReorder(Orientation.Horizontal) { row.requestScrollToItem(row.firstVisibleItemIndex, row.firstVisibleItemScrollOffset) }
    val groups = reorder.of(all) { it.first().id }
    val scope = rememberCoroutineScope()
    val chosen = groups.indexOfFirst { g -> g.any { it.id == selected } }
    LaunchedEffect(selected) { if (chosen >= 0 && !row.shows(groups[chosen].first().id)) row.animateScrollToItem(chosen) }
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        LazyRow(Modifier.fillMaxWidth(), row, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            items(groups, key = { it.first().id }) { group ->
                val on = group.any { it.id == selected }
                val shown = group.firstOrNull { it.id == selected } ?: group.first()
                val id = group.first().id
                val menu = onMenu.takeIf { on }
                val grip = Modifier.grip(reorder, id, all.map { it.first().id }, hold = true) { ids ->
                    onArrange(ids.flatMap { i -> all.firstOrNull { it.first().id == i }.orEmpty().map { it.kind } })
                }
                PickerItem(pickerName(shown, group), on, line.takeIf { on }, Modifier.moves(reorder, id), grip, menu = menu != null, onClick = { menu?.invoke() ?: onSelect(shown.id) }) {
                    val new = group.any { it.id in unread }
                    AiBadge(Brands.of(shown.kind, shown.name), mood(shown.id), Modifier.size(48.dp).alpha(if (on || new) 1f else 0.6f))
                    if (new) Box(Modifier.align(Alignment.TopEnd).size(14.dp).clip(CircleShape).background(Bg).padding(2.dp).clip(CircleShape).background(Brand))
                }
            }
            item {
                PickerItem("Add agent", false, onClick = onAdd) {
                    Box(Modifier.size(40.dp).border(1.5.dp, Hairline, CircleShape), contentAlignment = Alignment.Center) { Icon(Glyph.PLUS, Muted, 18.dp) }
                }
            }
        }
        // One that has scrolled away can have a message too.
        val at by remember { derivedStateOf { row.layoutInfo.visibleItemsInfo.map { it.index } } }
        val new = groups.withIndex().filter { (i, g) -> g.any { it.id in unread } && at.isNotEmpty() && i !in at }.map { it.index }
        for (left in listOf(true, false)) {
            val i = (if (left) new.lastOrNull { it < at.first() } else new.firstOrNull { it > at.last() }) ?: continue
            Box(
                Modifier.align(if (left) Alignment.CenterStart else Alignment.CenterEnd).size(48.dp)
                    .clickable(onClickLabel = "Show it") { scope.launch { row.animateScrollToItem(i) } }
                    .semantics { contentDescription = "New from ${groups[i].first().name}" },
                contentAlignment = if (left) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(Brand), contentAlignment = Alignment.Center) { Icon(if (left) Glyph.BACK else Glyph.NEXT, Bg, 16.dp) }
            }
        }
    }
}

/** The chosen one says its name and what it answers with. The others are only their logo, so that the chat gets the room. */
@Composable
private fun PickerItem(name: String, on: Boolean, line: String? = null, modifier: Modifier = Modifier, grip: Modifier = Modifier, menu: Boolean = false, onClick: () -> Unit, face: @Composable BoxScope.() -> Unit) {
    if (!on) {
        return Box(
            // A full circle would cut into the dot at the corner.
            modifier.size(52.dp, PICKER_HEIGHT).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).then(grip).semantics { contentDescription = name },
            contentAlignment = Alignment.Center,
        ) { Box(Modifier.size(48.dp), Alignment.Center, content = face) }
    }
    Row(
        modifier.height(PICKER_HEIGHT).clip(CircleShape).background(Card).clickable(onClickLabel = if (menu) "Open its menu" else null, onClick = onClick).then(grip).padding(start = 4.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp), Alignment.Center, content = face)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.widthIn(max = 136.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, color = Ink, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (menu) Icon(Glyph.NEXT, Ink, 12.dp, Modifier.padding(start = 4.dp).rotate(90f))
            }
            if (line != null) Text(line, color = Muted, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private val PICKER_HEIGHT = 56.dp
