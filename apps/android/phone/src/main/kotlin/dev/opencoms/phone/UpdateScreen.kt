package dev.opencoms.phone

import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

/** Phone, watches (by name) and computer as they are now. What isn't there is left out. */
internal data class Parts(val phone: PartStatus, val watches: List<Pair<String, PartStatus>>, val computer: PartStatus?) {
    private val all get() = listOfNotNull(phone, computer) + watches.map { it.second }
    val summary: String
        get() = when {
            all.any { it.state == PartState.PROBLEM } -> "Needs attention"
            all.any { it.state == PartState.UPDATE } -> "Update available"
            else -> "Version $versionLabel"
        }
    /** something the person should look at, shown as a dot on the menu */
    val notable get() = phone.state == PartState.UPDATE || all.any { it.state == PartState.PROBLEM }
}

@Composable
internal fun rememberParts(hub: Hub): Parts {
    val release by hub.updates.release.collectAsStateWithLifecycle()
    val watches by hub.watches.all.collectAsStateWithLifecycle()
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val reach by hub.computer.reach.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    return Parts(
        phoneStatus(versionLabel, BuildConfig.BUILD, release),
        watches.orEmpty().let { all -> all.map { watchName(it) to watchStatus(it, versionLabel, BuildConfig.BUILD) } },
        computerStatus(relay, reach, setup),
    )
}

@Composable
internal fun UpdateScreen(hub: Hub, onBack: () -> Unit, now: Boolean = false) {
    val context = LocalContext.current
    val parts = rememberParts(hub)
    val install by hub.updates.install.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    // Android's own page opens over this one, and the update goes on once OpenComs may do it.
    var asked by remember { mutableStateOf(false) }
    fun start() {
        if (install == Install.Confirming) return
        if (hub.updates.allowed()) return hub.updates.installPhone()
        asked = true
        hub.updates.askPermission(context)
    }
    LifecycleResumeEffect(Unit) {
        if (asked) {
            asked = false
            if (hub.updates.allowed()) hub.updates.installPhone()
        }
        onPauseOrDispose {}
    }
    LaunchedEffect(Unit) { if (now) start() }
    LaunchedEffect(Unit) {
        hub.updates.check(now = true)
        hub.watches.askAgain()
    }
    // The computer restarts during an update, so keep asking until it is back.
    LaunchedEffect(Unit) {
        while (true) {
            hub.computer.refresh()
            delay(15_000)
        }
    }
    Page(onBack, title = "Updates", bottom = if (parts.phone.state != PartState.UPDATE) null else {
        {
            when (val i = install) {
                is Install.Downloading -> DownloadBar(i.part)
                Install.Confirming -> BigButton("Installing…", enabled = false) {}
                else -> BigButton("Update phone") { start() }
            }
            val hint = (install as? Install.Failed)?.note
                ?: if (hub.updates.allowed()) null else "Android asks once if OpenComs may install its own updates."
            if (hint != null) {
                Spacer(Modifier.height(8.dp))
                Text(hint, color = if (install is Install.Failed) Warn else Muted, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
    }) {
        Spacer(Modifier.height(12.dp))
        CardGroup {
            PartRow("Phone", parts.phone) { Tile(Glyph.PHONE) }
            parts.watches.forEach { (name, status) ->
                RowDivider()
                PartRow(name, status) { Tile(Glyph.WATCH) }
            }
            parts.computer?.let {
                RowDivider()
                PartRow(setup?.computer ?: "Computer", it) { Tile(Glyph.COMPUTER) }
            }
        }
        val computer = setup?.update?.state
        when {
            parts.computer?.detail == OLD_COMPUTER && parts.computer.state == PartState.PROBLEM -> {
                Spacer(Modifier.height(12.dp))
                BridgeCommand("@latest")
            }
            computer == "waiting" && parts.computer?.state == PartState.UPDATE -> Centered { QuietButton("Update computer now", Brand) { hub.computer.update() } }
            computer == "failed" && parts.computer?.state == PartState.PROBLEM -> Centered { QuietButton("Try the computer again", Brand) { hub.computer.update() } }
        }
        if (parts.watches.any { it.second.state == PartState.UPDATE }) Centered {
            QuietButton(if (BuildConfig.PLAY) "Open Google Play" else "How to update the watch", Brand) { openUrl(context, watchAppPage()) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) { content() }
}

@Composable
internal fun PartRow(name: String, s: PartStatus, icon: @Composable () -> Unit) {
    val color = when (s.state) {
        PartState.GOOD -> Good
        PartState.UPDATE, PartState.BUSY -> Brand
        PartState.PROBLEM -> Warn
        PartState.UNKNOWN -> Muted
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = Ink, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
            Text(s.detail, color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
            if (s.note != null) Text(s.note, color = color, fontSize = 14.sp, lineHeight = 20.sp)
        }
        Spacer(Modifier.width(8.dp))
        if (s.state == PartState.GOOD) Icon(Glyph.CHECK, Good, 18.dp) else Box(Modifier.size(8.dp).clip(CircleShape).background(color))
    }
}

@Composable
private fun DownloadBar(part: Float) {
    Text("Downloading… ${(part * 100).toInt()}%", color = Ink, fontSize = 15.sp)
    Spacer(Modifier.height(10.dp))
    Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(Hairline)) {
        Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).height(6.dp).clip(CircleShape).background(Brand))
    }
}
