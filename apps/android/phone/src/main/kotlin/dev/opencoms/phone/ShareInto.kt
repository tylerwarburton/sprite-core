package dev.opencoms.phone

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.FileShelf
import dev.opencoms.ui.AiBadge

/**
 * Pictures and videos another app shares with this one, such as a screenshot of what should be fixed. Only what that
 * app hands over itself: never a path, and never one of our own files, which the other app may not read.
 */
internal fun sharedWithUs(intent: Intent, ourPackage: String): List<Uri> {
    if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return emptyList()
    val uris = runCatching {
        when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
    }.getOrDefault(emptyList())
    return uris.filter { u ->
        // "0@name" is the same provider, asked for as another user of the phone.
        val owner = u.authority.orEmpty().substringAfterLast('@')
        u.scheme == ContentResolver.SCHEME_CONTENT && owner.isNotEmpty() && owner != ourPackage && !owner.startsWith("$ourPackage.")
    }.take(FileShelf.MAX_FILES)
}

/** Which AI gets it. It then waits in that chat, and nothing is sent before the person says something and taps Send. */
@Composable
internal fun SharePage(hub: Hub, onBack: () -> Unit, onPick: (Hub.Contact) -> Unit) {
    val conns by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val relayState by hub.relay.state.collectAsStateWithLifecycle()
    val order by hub.agentOrder.vendors.collectAsStateWithLifecycle()
    val able = remember(conns, agents, relayState, order) { hub.contacts() }.filter { "image" in it.takes }
    Page(onBack, title = "Show it to") {
        if (able.isEmpty()) return@Page Lead("None of your AIs can look at pictures right now.")
        CardGroup {
            able.forEachIndexed { i, c ->
                if (i > 0) RowDivider()
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { onPick(c) }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    AiBadge(Brands.of(c.kind, c.name), "idle", Modifier.size(40.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(c.name, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
