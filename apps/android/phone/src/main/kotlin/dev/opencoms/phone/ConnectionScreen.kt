package dev.opencoms.phone

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Advanced view: for each AI, where it runs, how it's signed in, whether it works now, and its usage. */
@Composable
internal fun ConnectionDetailsScreen(hub: Hub, onBack: () -> Unit) {
    val keys by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val trouble by hub.relay.trouble.collectAsStateWithLifecycle()
    val reach by hub.computer.reach.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val models by hub.models.state.collectAsStateWithLifecycle()
    LaunchedEffect(agents) { hub.models.refresh() }
    var checks by remember { mutableStateOf<Map<String, KeyCheck>>(emptyMap()) }
    val context = LocalContext.current
    LaunchedEffect(keys) {
        for (k in keys) launch {
            val result = ConnectionDetails.check(context, k)
            checks = checks + (k.vendor to result)
        }
    }
    KeepAsking(hub, relay)
    val clock24 = DateFormat.is24HourFormat(context)
    Page(onBack, title = "Connection details") {
        for (d in ConnectionDetails.all(keys, checks, agents, relay, reach, setup, models?.agents.orEmpty(), clock24 = clock24, trouble = trouble)) {
            Spacer(Modifier.height(12.dp))
            DetailCard(d)
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Keeps what a screen says about the computer up to date while it's open. */
@Composable
internal fun KeepAsking(hub: Hub, relay: RelayState) {
    LaunchedEffect(relay) {
        while (relay == RelayState.ONLINE) {
            hub.computer.refresh()
            hub.refreshAgents()
            delay(30_000)
        }
    }
}

@Composable
private fun DetailCard(d: ConnectionDetail) {
    val context = LocalContext.current
    val brand = Brands.of(d.vendorId ?: d.kind, d.name)
    CardGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AiBadge(brand, "idle", Modifier.size(44.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(d.name, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val tone = when (d.health) {
                            Health.GOOD -> Good
                            Health.CHECKING -> Muted
                            Health.BAD -> Bad
                        }
                        Box(Modifier.size(8.dp).clip(CircleShape).background(tone))
                        Spacer(Modifier.width(6.dp))
                        Text(d.status, color = tone, fontSize = 14.sp, lineHeight = 19.sp)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            // An agent of its own may live elsewhere, and this computer only passes messages on.
            val runsOn = if (d.signIn == null) d.runsOn else d.where
            Fact("Runs on", runsOn ?: "Not known")
            if (runsOn != d.where) Fact("Through", d.where)
            d.signIn?.let { Fact("Sign-in", it) }
            d.model?.let { Fact("Model", it) }
            if (d.agents.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().padding(vertical = 10.dp).height(1.dp).background(Hairline))
                d.agents.forEach { (name, model) -> Fact(name, model.orEmpty()) }
            }
            if (d.usage.isNotEmpty() || d.usageNote != null) {
                Box(Modifier.fillMaxWidth().padding(vertical = 10.dp).height(1.dp).background(Hairline))
                Text("Usage", color = Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                d.usage.forEach { Usage(it, Color(brand.accent)) }
                d.usageNote?.let { Text(it, color = Muted, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 6.dp)) }
                d.usageUrl?.let { url ->
                    SoftButton("See it at ${android.net.Uri.parse(url).host}", Modifier.fillMaxWidth().padding(top = 12.dp), color = Brand, fill = Hairline) { openUrl(context, url) }
                }
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, color = Muted, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.width(84.dp).padding(end = 8.dp))
        Text(value, color = Ink, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Usage(r: UsageRow, accent: Color) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(r.label, color = Ink, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f))
            Text(r.value, color = Ink, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.End)
        }
        r.part?.let { part ->
            Box(Modifier.fillMaxWidth().padding(vertical = 5.dp).height(6.dp).clip(CircleShape).background(Hairline)) {
                Box(Modifier.fillMaxWidth(part).height(6.dp).clip(CircleShape).background(if (part >= 0.9f) Warn else accent))
            }
        }
        r.hint?.let { Text(it, color = Muted, fontSize = 15.sp, lineHeight = 21.sp) }
    }
}
