package dev.opencoms.phone

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Where to type the command on each system. PowerShell runs `npx` as a script, which Windows blocks
 * unless its owner allowed scripts; `npx.cmd` works there and in Command Prompt, but only exists on Windows.
 */
internal enum class Desk(val label: String, val window: String, val open: String, val where: String?, val command: String) {
    WINDOWS("Windows", "PowerShell", "Open PowerShell", "In the Start menu", "npx.cmd opencoms"),
    MAC("Mac", "Terminal", "Open Terminal", "In Applications, Utilities", "npx opencoms"),
    LINUX("Linux", "Terminal", "Open a terminal", null, "npx opencoms"),
}

/** Pairing with the computer's code: by camera, or with the link printed under it. */
internal class Scan(private val hub: Hub, private val context: Context, private val scope: CoroutineScope) {
    var problem by mutableStateOf<String?>(null)
        private set
    var working by mutableStateOf(false)
        private set

    val start: () -> Unit = {
        problem = null
        scanQr(context, onResult = { if (it.startsWith(PAIR)) pair(it) else { problem = "That isn't an OpenComs code." } }, onError = { problem = it })
    }

    fun pair(link: String) {
        working = true
        problem = null
        scope.launch {
            problem = hub.pairWith(link).exceptionOrNull()?.let { it.message ?: "Pairing failed" }
            working = false
        }
    }

    companion object {
        const val PAIR = "opencoms://"
    }
}

@Composable
internal fun rememberScan(hub: Hub): Scan {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(hub) { Scan(hub, context, scope) }
}

/**
 * The one thing that has to happen on the computer: open a window, type the command, scan the code.
 * [onWithout]: only in the first run, for someone who has no computer at hand.
 */
@Composable
internal fun ComputerPage(hub: Hub, onBack: () -> Unit, onWithout: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scan = rememberScan(hub)
    var desk by rememberSaveable { mutableStateOf(Desk.WINDOWS) }
    var help by rememberSaveable { mutableStateOf(false) }
    BackHandler { if (help) help = false else onBack() }
    if (help) return ComputerHelp(scan) { help = false }
    Page(onBack, bottom = {
        BigButton(if (scan.working) "Connecting…" else "Scan the code", enabled = !scan.working, onClick = scan.start)
        Row {
            QuietButton("It didn't work") { help = true }
            if (onWithout != null) QuietButton("No computer?", onClick = onWithout)
        }
    }) {
        if (onWithout != null) Progress(1, 3)
        Heading("Now your computer, once")
        Spacer(Modifier.height(16.dp))
        Choice(Desk.entries.map { it to it.label }, desk) { desk = it }
        Spacer(Modifier.height(20.dp))
        Laptop(desk)
        Spacer(Modifier.height(20.dp))
        scan.problem?.let { Text(it, color = Bad, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) }
        CardGroup {
            Numbered(1, "Get Node.js 22 or newer", "Free, from nodejs.org. Skip this if it's there") {
                SoftButton("Send to it", color = Brand, fill = Brand.copy(alpha = 0.14f)) { share(context, NODE) }
            }
            RowDivider(58.dp)
            Numbered(2, desk.open, desk.where)
            RowDivider(58.dp)
            Numbered(3, "Type this", desk.command, mono = true) {
                SoftButton("Send to it", color = Brand, fill = Brand.copy(alpha = 0.14f)) { share(context, desk.command) }
            }
            RowDivider(58.dp)
            Numbered(4, "A code appears there", "Scan it with this phone")
        }
        Text("Leave that window open. Your agents answer while the computer is on and awake.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
    }
}

/** What can go wrong there, with what to do about each, and the way in without a camera. */
@Composable
internal fun ComputerHelp(scan: Scan, onBack: () -> Unit) {
    val context = LocalContext.current
    var link by remember { mutableStateOf("") }
    Page(onBack, title = "It didn't work", bottom = {
        BigButton(if (scan.working) "Connecting…" else "Connect", enabled = link.startsWith(Scan.PAIR) && !scan.working) { scan.pair(link) }
    }) {
        Spacer(Modifier.height(12.dp))
        CardGroup {
            Trouble("It says npx isn't found", "Install Node.js 22 or newer from nodejs.org. Then open a new window there and type the command again.")
            RowDivider(16.dp)
            Trouble("No code, or an old one", "Type qr in that window and press Enter.")
            RowDivider(16.dp)
            Trouble("The code won't scan", "Send yourself the link under it, and paste it here.")
        }
        Spacer(Modifier.height(20.dp))
        OutlinedTextField(
            value = link, onValueChange = { link = it.trim() }, placeholder = { Text("opencoms://pair?…", color = Muted) },
            singleLine = true, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
            trailingIcon = { TextButton(onClick = { readClipboard(context)?.let { link = it.trim() } }) { Text("Paste") } },
        )
        scan.problem?.let { Text(it, color = Bad, fontSize = 15.sp, modifier = Modifier.padding(top = 10.dp)) }
    }
}

@Composable
private fun Trouble(title: String, fix: String) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text(title, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Medium)
        Text(fix, color = Muted, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun Numbered(n: Int, title: String, detail: String?, mono: Boolean = false, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(28.dp).clip(CircleShape).background(Hairline), contentAlignment = Alignment.Center) { Text("$n", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
            if (detail != null) Text(detail, color = if (mono) Ink else Muted, fontSize = if (mono) 15.sp else 14.sp, lineHeight = 20.sp, fontFamily = if (mono) FontFamily.Monospace else null)
        }
        action()
    }
}

/** A few choices next to each other, one of them on. */
@Composable
internal fun <T> Choice(options: List<Pair<T, String>>, chosen: T, fill: Color = Card, on: Color = Hairline, onInk: Color = Ink, onChoose: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(CircleShape).background(fill).padding(4.dp).selectableGroup()) {
        for ((id, label) in options) {
            val mine = id == chosen
            Box(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(CircleShape).background(if (mine) on else Color.Transparent)
                    .selectable(mine, role = Role.RadioButton) { onChoose(id) }.padding(horizontal = 4.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) { Text(label, color = if (mine) onInk else Muted, fontSize = 15.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center) }
        }
    }
}

/** What it will look like there: the command types itself, then the code appears. Only a picture, so it isn't read out. */
@Composable
private fun Laptop(desk: Desk) {
    val t = rememberInfiniteTransition(label = "laptop")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(6000, easing = LinearEasing), RepeatMode.Restart), label = "p")
    val typed = desk.command.take((p / 0.25f * desk.command.length).toInt())
    val code = ((p - 0.3f) / 0.06f).coerceIn(0f, 1f)
    Column(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalAlignment = Alignment.CenterHorizontally) {
        val shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = 4.dp, bottomEnd = 4.dp)
        Box(Modifier.widthIn(max = 300.dp).fillMaxWidth(0.84f).height(172.dp).clip(shape).background(Color(0xFF0B0E13)).border(6.dp, Edge, shape).padding(6.dp)) {
            Column(Modifier.fillMaxSize()) {
                Text(desk.window, color = Muted, fontSize = 12.sp, maxLines = 1, modifier = Modifier.fillMaxWidth().background(Hairline).padding(horizontal = 10.dp, vertical = 4.dp))
                Text("> $typed", color = Ink, fontFamily = FontFamily.Monospace, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Clip, modifier = Modifier.padding(10.dp))
            }
            Box(Modifier.align(Alignment.BottomEnd).padding(10.dp).alpha(code).size(80.dp).clip(RoundedCornerShape(8.dp)).background(Color.White).padding(8.dp)) {
                Canvas(Modifier.fillMaxSize()) {
                    val c = size.width / CODE
                    for (y in 0 until CODE) for (x in 0 until CODE) if (dark(x, y)) drawRect(Color.Black, Offset(x * c, y * c), Size(c + 0.5f, c + 0.5f))
                }
            }
        }
        Box(Modifier.fillMaxWidth(0.98f).widthIn(max = 350.dp).height(12.dp).clip(RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp, bottomStart = 8.dp, bottomEnd = 8.dp)).background(Edge))
    }
}

private const val NODE = "https://nodejs.org/en/download"
private val Edge = Color(0xFF3A4250)
private const val CODE = 21

/** Looks like a QR code and says nothing: three corners and some dots. */
private fun dark(x: Int, y: Int): Boolean {
    for ((left, top) in listOf(0 to 0, CODE - 7 to 0, 0 to CODE - 7)) {
        val u = x - left
        val v = y - top
        if (u in -1..7 && v in -1..7) return u in 0..6 && v in 0..6 && (u % 6 == 0 || v % 6 == 0 || (u in 2..4 && v in 2..4))
    }
    return (x * 7 + y * 13 + x * y * 3 + (x xor y) * 5) % 7 < 3
}

/** Android's own list of ways to get a text to another device: mail, Quick Share, a note, or copying it. */
private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    runCatching { context.startActivity(Intent.createChooser(send, null)) }
}
