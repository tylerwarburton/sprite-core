package dev.opencoms.phone

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Markdown
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The inbox by day, newest first. Quick answers the person watched arrive stay in their chat. */
internal fun mailByDay(items: List<InboxItem>, zone: ZoneId = ZoneId.systemDefault()): List<Pair<LocalDate, List<InboxItem>>> =
    items.filter { it.isMail }.sortedByDescending { it.ts }.groupBy { Instant.ofEpochMilli(it.ts).atZone(zone).toLocalDate() }.toList()

/** What the agents left for the person. A tap opens the whole message; [onOpen] goes to that agent's chat, to answer it. */
@Composable
internal fun InboxScreen(hub: Hub, onBack: () -> Unit, onView: (Attachment) -> Unit, onOpen: (contactId: String, replyTo: String) -> Unit) {
    val items by hub.inbox.items.collectAsStateWithLifecycle()
    val chats by hub.inbox.chats.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val contacts = remember(items, agents, conns) { hub.contacts() }
    var reading by rememberSaveable { mutableStateOf<String?>(null) }

    val item = items.firstOrNull { it.id == reading }
    val message = chats.firstOrNull { it.id == reading }
    if (item != null && message != null) {
        val contact = contacts.firstOrNull { it.id == item.contactId }
        BackHandler { reading = null }
        LaunchedEffect(item.id) { hub.onRead(item) }
        return MessagePage(
            hub, item, message, contact, onBack = { reading = null }, onView = onView,
            onReply = contact?.let { { onOpen(it.id, item.id) } },
            onDelete = {
                reading = null
                hub.inbox.delete(item.id)
            },
        )
    }

    val days = remember(items) { mailByDay(items) }
    Page(onBack, title = "Inbox", centered = days.isEmpty()) {
        if (days.isEmpty()) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Icon(Glyph.INBOX, Muted, 72.dp) }
            Spacer(Modifier.height(20.dp))
            Heading("No messages", "What your agents send you lands here.")
            return@Page
        }
        val new = days.any { (_, list) -> list.any { !it.read } }
        days.forEachIndexed { i, (day, list) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(dayName(day), color = Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                if (i == 0 && new) QuietButton("Mark all read", Brand, hub::readAll)
            }
            CardGroup {
                list.forEachIndexed { n, m ->
                    if (n > 0) RowDivider()
                    val contact = contacts.firstOrNull { it.id == m.contactId }
                    val open = m.kind == InboxKind.QUESTION && chats.firstOrNull { it.id == m.id }?.isOpenQuestion() == true
                    MailRow(m, Hub.named(nameOf(m, contact), m.via), contact?.kind, open) { reading = m.id }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** The words without their markdown. */
internal fun preview(summary: String) = Markdown.inline(summary.trimStart('#', '>', ' ')).joinToString("") { it.text }

/** An agent that is gone keeps its messages, and its name as far as we know it. */
private fun nameOf(item: InboxItem, contact: Hub.Contact?) = contact?.name ?: Brands.of(item.contactId.substringAfterLast(':')).name

@Composable
private fun dayName(day: LocalDate): String {
    val today = LocalDate.now()
    return when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> {
            val at = day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE)
        }
    }
}

/** In the phone's language, with its 12 or 24 hour clock. */
@Composable
private fun timeOf(ts: Long): String = DateUtils.formatDateTime(LocalContext.current, ts, DateUtils.FORMAT_SHOW_TIME)

@Composable
private fun MailRow(m: InboxItem, name: String, kind: String?, open: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        AiBadge(Brands.of(kind ?: m.contactId.substringAfterLast(':'), name), "idle", Modifier.size(44.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name, color = Ink, fontSize = 17.sp, lineHeight = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (m.read) FontWeight.Normal else FontWeight.Bold, modifier = Modifier.weight(1f),
                )
                Text(timeOf(m.ts), color = if (m.read) Muted else Brand, fontSize = 14.sp)
                if (!m.read) {
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.size(10.dp).clip(CircleShape).background(Brand).semantics { contentDescription = "New" })
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(preview(m.summary), color = if (m.read) Muted else Ink, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (open || m.urgent != null) {
                Spacer(Modifier.height(8.dp))
                if (open) Pill("Needs your answer", Warn) else Pill("Urgent", Bad)
            }
        }
    }
}

@Composable
private fun MessagePage(
    hub: Hub, item: InboxItem, message: ChatItem, contact: Hub.Contact?,
    onBack: () -> Unit, onView: (Attachment) -> Unit, onReply: (() -> Unit)?, onDelete: () -> Unit,
) {
    val name = nameOf(item, contact)
    val brand = Brands.of(contact?.kind ?: item.contactId.substringAfterLast(':'), name)
    Page(
        onBack, title = "",
        bottom = {
            if (onReply != null) BigButton("Reply", onClick = onReply)
            QuietButton("Delete", onClick = onDelete)
        },
    ) {
        Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            AiBadge(brand, "idle", Modifier.size(56.dp))
            Spacer(Modifier.width(14.dp))
            Column {
                Text(Hub.named(name, item.via), color = Ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                val at = Instant.ofEpochMilli(item.ts).atZone(ZoneId.systemDefault()).toLocalDate()
                Text("${dayName(at)}, ${timeOf(item.ts)}", color = Muted, fontSize = 14.sp)
            }
        }
        item.urgent?.let {
            Pill(it, Bad)
            Spacer(Modifier.height(12.dp))
        }
        if (message.text.isNotBlank()) {
            // The answer goes into its chat, where the reply will come.
            val send: ((String) -> Unit)? = contact?.takeIf { onReply != null }?.let { c ->
                { text: String ->
                    hub.sendFromPhone(c.id, text, replyTo = message.id.takeIf { message.via != null })
                    onReply?.invoke()
                    Unit
                }
            }
            CompositionLocalProvider(LocalReply provides send) { SelectionContainer { AnswerText(message, Color(brand.accent), hub.files, Modifier.fillMaxWidth()) } }
        }
        if (message.beside.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Attachments(hub.files, message.beside, onView)
        }
        if (message.ask != null) Choices(hub, message, Modifier.padding(top = 20.dp))
        Spacer(Modifier.height(24.dp))
    }
}

/** The answers an agent offers with its question. Typing or saying something else in its chat works too. */
@Composable
internal fun Choices(hub: Hub, question: ChatItem, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var sending by remember(question.id) { mutableStateOf<String?>(null) }
    var failed by remember(question.id) { mutableStateOf(false) }
    val answer = question.answer
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            answer != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Glyph.CHECK, Good, 16.dp)
                Spacer(Modifier.width(8.dp))
                Text(answer, color = Good, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
            !question.isOpenQuestion() -> Text("Too late to answer", color = Muted, fontSize = 14.sp)
            else -> {
                question.ask?.options.orEmpty().forEach { option ->
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(RoundedCornerShape(25.dp)).background(if (sending == option) Brand.copy(alpha = 0.3f) else Hairline)
                            .clickable(enabled = sending == null) {
                                sending = option
                                failed = false
                                scope.launch {
                                    failed = !hub.answer(question, option)
                                    sending = null
                                }
                            }.padding(horizontal = 20.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(option, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium) }
                }
                if (failed) Text("Not sent. Try again.", color = Warn, fontSize = 14.sp)
            }
        }
    }
}
