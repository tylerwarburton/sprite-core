package dev.opencoms.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.AiBadge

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

/** Who to talk to. A second tap on one that has more agents behind it opens the list of them. */
@Composable
internal fun AgentPicker(hub: Hub, contacts: List<Hub.Contact>, selected: String, unread: Set<String>, mood: (String) -> String, onSelect: (String) -> Unit, onAdd: () -> Unit) {
    val groups = remember(contacts) { pickerGroups(contacts) }
    LazyRow(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    ) {
        items(groups, key = { it.first().id }) { group ->
            val on = group.any { it.id == selected }
            val shown = group.firstOrNull { it.id == selected } ?: group.first()
            val many = group.size > 1
            var open by remember { mutableStateOf(false) }
            Box {
                PickerItem(pickerName(shown, group), on, more = many, label = if (many && on) "Choose agent" else null, onClick = {
                    if (many && on) {
                        hub.models.refresh()
                        open = true
                    } else onSelect(shown.id)
                }) {
                    val new = group.any { it.id in unread }
                    AiBadge(Brands.of(shown.kind, shown.name), mood(shown.id), Modifier.size(64.dp).alpha(if (on || new) 1f else 0.55f))
                    if (new) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(14.dp).clip(CircleShape).background(Bg).padding(2.dp).clip(CircleShape).background(Brand))
                }
                if (many) AgentMenu(hub, group, shown.id, unread, open, onClose = { open = false }) {
                    open = false
                    onSelect(it)
                }
            }
        }
        item {
            PickerItem("Add agent", false, onClick = onAdd) {
                Box(Modifier.size(48.dp).border(1.5.dp, Hairline, CircleShape), contentAlignment = Alignment.Center) { Icon(Glyph.PLUS, Muted, 20.dp) }
            }
        }
    }
}

@Composable
private fun AgentMenu(hub: Hub, group: List<Hub.Contact>, selected: String, unread: Set<String>, open: Boolean, onClose: () -> Unit, onPick: (String) -> Unit) {
    val models by hub.models.state.collectAsStateWithLifecycle()
    DropdownMenu(open, onClose, shape = RoundedCornerShape(20.dp), containerColor = Card) {
        for (c in group) {
            val model = models?.agents?.firstOrNull { Hub.PC + it.agent == c.id }?.used()?.name
            DropdownMenuItem(
                text = {
                    Column(Modifier.widthIn(min = 150.dp, max = 230.dp).padding(vertical = 6.dp)) {
                        Text(c.name, color = Ink, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (model != null) Text(model, color = Muted, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                trailingIcon = {
                    if (c.id == selected) Icon(Glyph.CHECK, Brand, 18.dp)
                    else if (c.id in unread) Box(Modifier.size(10.dp).clip(CircleShape).background(Brand))
                },
                onClick = { onPick(c.id) },
            )
        }
    }
}

@Composable
private fun PickerItem(name: String, on: Boolean, more: Boolean = false, label: String? = null, onClick: () -> Unit, face: @Composable BoxScope.() -> Unit) {
    Column(
        Modifier.width(84.dp).clip(RoundedCornerShape(20.dp)).clickable(onClickLabel = label, onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) { face() }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                name, color = if (on) Ink else Muted, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f, fill = false),
            )
            if (more) Icon(Glyph.NEXT, if (on) Ink else Muted, 12.dp, Modifier.padding(start = 2.dp).rotate(90f))
        }
        Spacer(Modifier.height(5.dp))
        Box(Modifier.size(16.dp, 3.dp).clip(CircleShape).background(if (on) Brand else Color.Transparent))
    }
}
