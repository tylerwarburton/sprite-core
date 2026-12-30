package dev.opencoms.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

/** Two ways to lay out the row at the top of the chat, until one is chosen. */
internal enum class TopStyle { MENU, BUTTONS }

/** One row: the agents, and the way to everything that isn't a chat. */
@Composable
internal fun HomeTop(style: TopStyle, unread: Int, parts: Parts, recorder: Boolean, onInbox: () -> Unit, onRecorder: () -> Unit, onSettings: () -> Unit, onUpdate: (Boolean) -> Unit, agents: @Composable (Modifier) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        if (style == TopStyle.MENU) {
            var open by remember { mutableStateOf(false) }
            fun go(to: () -> Unit) = {
                open = false
                to()
            }
            Box {
                IconButton(Glyph.MENU, "Menu", { open = true }, dot = Brand.takeIf { unread > 0 || parts.notable })
                DropdownMenu(open, { open = false }, shape = RoundedCornerShape(20.dp), containerColor = Raised, border = BorderStroke(1.dp, Color.White.copy(alpha = 0.1f))) {
                    MenuRow(Glyph.INBOX, "Inbox", if (unread > 0) "$unread new" else null, go(onInbox))
                    if (recorder) MenuRow(Glyph.RECORD, "Recorder", null, go(onRecorder))
                    val update = parts.phone.state == PartState.UPDATE
                    // Something wrong with the watch or the computer isn't an update to start.
                    val note = if (update) "Update" else if (parts.notable) "Check" else null
                    MenuRow(Glyph.COG, "Settings", note, go(onSettings), onNote = go { onUpdate(update) })
                }
            }
        }
        agents(Modifier.weight(1f))
        if (style == TopStyle.BUTTONS) {
            Row {
                if (recorder) IconButton(Glyph.RECORD, "Recorder", onRecorder)
                IconButton(Glyph.COG, "Settings", onSettings, dot = Brand.takeIf { parts.notable })
            }
        }
    }
}

@Composable
private fun MenuRow(glyph: Glyph, name: String, note: String?, onClick: () -> Unit, onNote: (() -> Unit)? = null) {
    Row(Modifier.widthIn(min = 220.dp).clickable(onClick = onClick).heightIn(min = 52.dp).padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(glyph, Ink, 22.dp)
        Spacer(Modifier.width(16.dp))
        Text(name, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f, fill = false))
        // A button of its own is as high as the row, so that a finger hits it.
        if (note == null) Spacer(Modifier.width(18.dp))
        else Box(Modifier.then(if (onNote != null) Modifier.clickable(role = Role.Button, onClick = onNote) else Modifier).heightIn(min = 52.dp).padding(start = 12.dp, end = 18.dp), contentAlignment = Alignment.Center) {
            Text(note, color = Bg, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clip(CircleShape).background(Brand).padding(horizontal = 9.dp, vertical = 2.dp))
        }
    }
}

/** The watch only shows up here when it was connected and no longer is. Closed, it stays away until the next time. */
@Composable
internal fun WatchNotice(hub: Hub, onWatch: () -> Unit) {
    val watches by hub.watches.all.collectAsStateWithLifecycle()
    val closed by hub.watchNoticeClosed.collectAsStateWithLifecycle()
    val all = watches ?: return
    val connected = all.any { it.link.connected }
    // A link that comes and goes within seconds is nothing to tell.
    val lost = all.firstOrNull { it.link == WatchLink.LOST }.takeIf { !connected }
    var sure by remember(lost?.id) { mutableStateOf(false) }
    LaunchedEffect(connected) { if (connected) hub.closeWatchNotice(false) }
    LaunchedEffect(lost?.id) {
        if (lost != null) {
            delay(WATCH_GONE_MS)
            sure = true
        }
    }
    if (lost != null && sure && !closed) Notice("${watchName(lost)} is disconnected", "Tap Fix to see why", Warn, "Fix", onWatch) { hub.closeWatchNotice(true) }
}

private const val WATCH_GONE_MS = 10_000L
