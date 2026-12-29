package dev.opencoms.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Problem
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.SetupStateBody
import dev.opencoms.protocol.SetupVendorInfo
import dev.opencoms.protocol.SignInInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** FOUND: installed since, and could be added. CONNECTED: works now without anyone linking it here. LOST: worked before. ENDING: its sign-in ends soon. */
enum class AgentChange { FOUND, CONNECTED, LOST, ENDING }

/**
 * Pairing is done once, but agents come and go on the computer. This remembers what the phone
 * last heard about each one and says what is different now.
 */
class AgentNews(saved: String? = null, private val save: (String) -> Unit = {}) {
    private enum class Seen { WORKS, SILENT, HERE, GONE }

    /**
     * [told]: found once already. A local agent is found again each time it's started, which is no news.
     * [ends]: the end of a sign-in the person was already told about.
     */
    @Serializable
    private data class Kept(val seen: Map<String, String> = emptyMap(), val news: Map<String, String> = emptyMap(), val told: Set<String> = emptySet(), val ends: Map<String, Long> = emptyMap())

    private var kept = saved?.let { runCatching { Protocol.json.decodeFromString(Kept.serializer(), it) }.getOrNull() } ?: Kept()
    private val _news = MutableStateFlow(read(kept.news).filterValues { it != AgentChange.CONNECTED })

    /** What changed and wasn't dismissed, by vendor. */
    val news: StateFlow<Map<String, AgentChange>> = _news.asStateFlow()

    private fun read(m: Map<String, String>) = m.mapNotNull { (id, c) -> runCatching { id to AgentChange.valueOf(c) }.getOrNull() }.toMap()

    @Synchronized
    fun onState(s: SetupStateBody) {
        // In the middle of looking or linking, nothing is certain yet.
        if (s.control != "ok" || s.looking == true || s.job?.step in WORKING) return
        val seen = kept.seen.toMutableMap()
        val news = _news.value.toMutableMap()
        val told = kept.told.toMutableSet()
        val ends = kept.ends.toMutableMap()
        for (v in s.vendors) {
            val old = seen[v.id]
            val now = look(v)
            // "unknown" means nobody could tell. That doesn't take away one that worked.
            if (v.state == "unknown" && old == Seen.WORKS.name) continue
            seen[v.id] = now.name
            val linkedHere = s.job?.vendor == v.id
            when (now) {
                Seen.WORKS -> if (old != null && old != now.name && !linkedHere) news[v.id] = AgentChange.CONNECTED else if (news[v.id] != AgentChange.CONNECTED && news[v.id] != AgentChange.ENDING) news -= v.id
                Seen.SILENT -> if (old == Seen.WORKS.name) news[v.id] = AgentChange.LOST
                Seen.HERE, Seen.GONE -> when {
                    old == Seen.WORKS.name || old == Seen.SILENT.name -> news[v.id] = AgentChange.LOST
                    now == Seen.HERE && old == Seen.GONE.name && !linkedHere && told.add(v.id) -> news[v.id] = AgentChange.FOUND
                    news[v.id] == AgentChange.CONNECTED || news[v.id] == AgentChange.ENDING || (news[v.id] == AgentChange.FOUND && now == Seen.GONE) -> news -= v.id
                }
            }
            val end = v.signIn?.takeIf { now == Seen.WORKS && it.state == SignInInfo.ENDING }?.endsAt
            if (end == null) {
                if (news[v.id] == AgentChange.ENDING) news -= v.id
            } else if (ends.put(v.id, end) != end) news[v.id] = AgentChange.ENDING
        }
        keep(Kept(seen, told = told, ends = ends), news)
    }

    /** The person unlinked it here, so it isn't lost. */
    @Synchronized
    fun unlinked(vendor: String) = keep(kept.copy(seen = kept.seen + (vendor to Seen.HERE.name)), _news.value - vendor)

    @Synchronized
    fun dismiss(vendors: Collection<String>) = keep(kept, _news.value - vendors.toSet())

    /** Another computer, or none. */
    @Synchronized
    fun clear() = keep(Kept(), emptyMap())

    private fun keep(k: Kept, news: Map<String, AgentChange>) {
        val next = k.copy(news = news.mapValues { it.value.name })
        if (next == kept) return
        kept = next
        _news.value = news
        save(Protocol.json.encodeToString(Kept.serializer(), next))
    }

    private fun look(v: SetupVendorInfo) = when (v.state) {
        "linked" -> if (silent(v, null) == null) Seen.WORKS else Seen.SILENT
        "not_installed" -> Seen.GONE
        else -> Seen.HERE
    }

    companion object {
        private val WORKING = setOf("checking", "installing", "sign_in", "testing")

        /** Why a linked agent that runs by itself doesn't answer. Null when it does, or isn't of that kind. */
        fun silent(v: SetupVendorInfo?, computer: String?): Problem? {
            val vendor = Vendors.byId(v?.id)?.takeIf { it.style == ApiStyle.COMPUTER } ?: return null
            if (v?.state != "linked") return null
            return v.detail?.let { Problems.of(vendor.id, vendor.name, it, Problems.Way.ON_COMPUTER, linking = true).on(computer) }?.takeIf { it.known }
        }

        fun signIn(s: SetupStateBody?, vendor: String): SignInInfo? = s?.vendors?.firstOrNull { it.id == vendor }?.signIn

        /** "January 12". A sign-in can end a little earlier, so say "around" it. */
        fun day(at: Long): String = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("MMMM d", java.util.Locale.US))

        /** Where an agent that worked before went, in a few words. */
        fun lost(v: Vendor, s: SetupStateBody?): String {
            val computer = s?.computer ?: "your computer"
            return when {
                v.style == ApiStyle.COMPUTER -> "Not answering ${Places.short(Places.of(s, v.id), computer)}"
                s?.vendors?.firstOrNull { it.id == v.id }?.state == "not_installed" -> "Removed from $computer"
                else -> "Signed out on $computer"
            }
        }
    }
}

/** One thing at a time: what stopped working comes first. Also asks the computer whenever this comes into view. */
@Composable
internal fun AgentNewsBanner(hub: Hub, onSetup: (String) -> Unit, onSignIn: (String) -> Unit, onAdd: () -> Unit) {
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val setup by hub.computer.state.collectAsStateWithLifecycle()
    val all by hub.agentNews.news.collectAsStateWithLifecycle()
    LifecycleResumeEffect(relay) {
        if (relay == RelayState.ONLINE) hub.computer.refresh()
        onPauseOrDispose {}
    }
    if (relay != RelayState.ONLINE) return
    fun those(c: AgentChange) = all.filterValues { it == c }.keys.mapNotNull(Vendors::byId)
    val computer = setup?.computer ?: "your computer"
    val lost = those(AgentChange.LOST).firstOrNull()
    val ending = those(AgentChange.ENDING).firstOrNull()
    val found = those(AgentChange.FOUND)
    val on = those(AgentChange.CONNECTED)
    when {
        lost != null && AgentNews.signIn(setup, lost.id)?.state == SignInInfo.ENDED ->
            Notice("${lost.name} is signed out", "On $computer", Warn, "Sign in", { onSignIn(lost.id) }) { hub.agentNews.dismiss(listOf(lost.id)) }
        lost != null -> Notice("Lost connection to ${lost.name}", AgentNews.lost(lost, setup), Warn, if (lost.style == ApiStyle.COMPUTER) "Fix" else "Connect", { onSetup(lost.id) }) { hub.agentNews.dismiss(listOf(lost.id)) }
        ending != null -> Notice("${ending.name}'s sign-in ends soon", AgentNews.signIn(setup, ending.id)?.endsAt?.let { "Around ${AgentNews.day(it)}, on $computer" } ?: "On $computer", Warn, "Sign in", { onSignIn(ending.id) }) { hub.agentNews.dismiss(listOf(ending.id)) }
        found.isNotEmpty() -> Notice("Found ${names(found)}", "On $computer", Good, "Add", {
            hub.agentNews.dismiss(found.map { it.id })
            found.singleOrNull()?.let { onSetup(it.id) } ?: onAdd()
        }) { hub.agentNews.dismiss(found.map { it.id }) }
        on.isNotEmpty() -> Notice("${names(on)} ${if (on.size == 1) "is" else "are"} connected", "Through $computer", Good) { hub.agentNews.dismiss(on.map { it.id }) }
    }
}

internal fun names(list: List<Vendor>): String = when (list.size) {
    1 -> list[0].name
    2 -> "${list[0].name} and ${list[1].name}"
    else -> "${list.size} agents"
}

@Composable
internal fun Notice(title: String, detail: String, tone: androidx.compose.ui.graphics.Color, action: String? = null, onAction: () -> Unit = {}, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp)).background(Card)
            .clickable(enabled = action != null, onClickLabel = action, onClick = onAction).padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
            Text(title, color = tone, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(detail, color = Ink, fontSize = 14.sp, lineHeight = 20.sp)
        }
        if (action != null) {
            Spacer(Modifier.width(12.dp))
            Text(action, color = Brand, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        IconButton(Glyph.CLOSE, "Dismiss", onDismiss)
    }
}
