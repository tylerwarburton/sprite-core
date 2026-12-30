package dev.opencoms.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.Text

/** Last page: is the phone there (a tap checks), and which version is this. */
@Composable
internal fun SettingsPage(phone: PhoneLink, fallback: String?, updates: WatchUpdates, unsent: Int, onCheck: () -> Unit) {
    val release by updates.release.collectAsStateWithLifecycle()
    val step by updates.step.collectAsStateWithLifecycle()
    val busy = step is UpdateStep.Downloading || step == UpdateStep.Installing
    val view = LocalView.current
    // A watch that goes to sleep would stop the download.
    DisposableEffect(busy) {
        if (busy) view.keepScreenOn = true
        onDispose { if (busy) view.keepScreenOn = false }
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Settings", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(14.dp))
        PhoneStatus(phone, onCheck)
        if (unsent > 0) {
            Spacer(Modifier.height(8.dp))
            WaitingToSend(unsent, LocalConfiguration.current.screenHeightDp.dp)
        }
        val offer = updateLabel(step, release, BuildConfig.BUILD)
        if (offer != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                offer, color = if (busy) Color.White else Color.Black, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(CircleShape).background(if (busy) Color(0xFF181D25) else Color(0xFF7DD3FC))
                    .clickable(enabled = !busy, onClick = updates::install).padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        val problem = (step as? UpdateStep.Failed)?.note ?: fallback?.takeIf { offer == null }?.let { "Using the watch's voice: $it" }
        if (problem != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                problem, color = Color(0xFFF6AD55), fontSize = 12.sp, lineHeight = 15.sp,
                textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(14.dp))
        Text("Version ${BuildConfig.VERSION_NAME.removeSuffix("-dev")}", color = Muted, fontSize = 12.sp)
    }
}

/** One short line, or a spinner in its place while the phone is asked. The size stays the same. */
@Composable
private fun PhoneStatus(phone: PhoneLink, onCheck: () -> Unit) {
    Box(
        Modifier.clip(CircleShape).background(Color(0xFF181D25)).clickable(onClickLabel = "Check again", onClick = onCheck)
            .size(width = 136.dp, height = 42.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (phone == PhoneLink.UNKNOWN) {
            CircularProgressIndicator(
                Modifier.size(18.dp).semantics { contentDescription = "Looking for the phone" },
                indicatorColor = Muted, trackColor = Color.Transparent, strokeWidth = 2.dp,
            )
            return@Box
        }
        val on = phone == PhoneLink.CONNECTED
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Not connected: the light is off.
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (on) Color(0xFF68D391) else Color(0xFF4A5563)))
            Spacer(Modifier.width(8.dp))
            Text(if (on) "Connected" else "Not connected", color = if (on) Color.White else Muted, fontSize = 14.sp, maxLines = 1, softWrap = false)
        }
    }
}
