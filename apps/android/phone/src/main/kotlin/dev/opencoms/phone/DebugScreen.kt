package dev.opencoms.phone

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun DebugScreen(debug: DebugCenter, onBack: () -> Unit) {
    val on by debug.on.collectAsStateWithLifecycle()
    val any by debug.any.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    Page(onBack, title = "Debug log", bottom = {
        note?.let { Text(it, color = Warn, fontSize = 15.sp, lineHeight = 21.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) }
        BigButton(if (busy) "Getting the watch's part…" else if (any) "Send the log" else "Send my settings", enabled = !busy) {
            busy = true
            note = null
            scope.launch {
                try {
                    val got = debug.collect()
                    if (got.missing.isNotEmpty()) note = "Couldn't reach ${got.missing.joinToString(" or ")}, so its latest part is missing."
                    context.startActivity(android.content.Intent.createChooser(debug.toShare(got.file), null))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    dev.opencoms.ui.Log.w(DebugCenter.TAG, "can't share", e)
                    note = "That didn't work. Try again."
                } finally {
                    busy = false
                }
            }
        }
        if (any) QuietButton("Delete the log") {
            note = null
            debug.clear()
        }
    }) {
        Lead("Notes what goes wrong on this phone and your watch. Your settings go along when you send it.")
        CardGroup {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 72.dp).toggleable(on, role = Role.Switch) { debug.turn(it) }.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Keep a log", color = Ink, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
                    Text("Never your messages, voice or keys", color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    on, null,
                    colors = SwitchDefaults.colors(checkedThumbColor = Bg, checkedTrackColor = Brand, uncheckedThumbColor = Muted, uncheckedTrackColor = Card, uncheckedBorderColor = Muted),
                )
            }
        }
    }
}
