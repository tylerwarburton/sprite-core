package dev.opencoms.phone

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.AiBadge
import java.text.DateFormat

/** One AI's place in the inbox: its latest message, and whether any of its messages is new. */
internal data class InboxRow(val contact: Hub.Contact, val latest: InboxItem, val unread: Boolean)

/** The AI that wrote last comes first. AIs that are gone can't be answered, so they aren't listed. */
internal fun inboxRows(items: List<InboxItem>, contacts: List<Hub.Contact>): List<InboxRow> =
    items.groupBy { it.contactId }.mapNotNull { (id, mine) ->
        contacts.firstOrNull { it.id == id }?.let { InboxRow(it, mine.first(), mine.any { m -> !m.read }) }
    }

@Composable
internal fun InboxScreen(hub: Hub, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val items by hub.inbox.items.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val rows = remember(items, agents, conns) { inboxRows(items, hub.contacts()) }
    Page(onBack, title = "Inbox") {
        Spacer(Modifier.height(16.dp))
        if (rows.isEmpty()) {
            Column(Modifier.align(Alignment.CenterHorizontally), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Spacer(Modifier.height(160.dp))
                Icon(Glyph.INBOX, Hairline, 72.dp)
                Text("No messages", color = Muted, fontSize = 15.sp)
            }
            return@Page
        }
        CardGroup {
            rows.forEachIndexed { i, r ->
                if (i > 0) RowDivider()
                ListRow(
                    r.contact.name, r.latest.summary, onClick = { onOpen(r.contact.id) },
                    leading = { AiBadge(Brands.of(r.contact.kind, r.contact.name), "idle", Modifier.size(52.dp)) },
                ) {
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val time = DateUtils.formatSameDayTime(r.latest.ts, System.currentTimeMillis(), DateFormat.SHORT, DateFormat.SHORT)
                        Text(time.toString(), color = Muted, fontSize = 12.sp)
                        if (r.unread) Box(Modifier.size(10.dp).clip(CircleShape).background(Brand).semantics { contentDescription = "New" })
                    }
                }
            }
        }
    }
}
