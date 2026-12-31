package dev.opencoms.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.AiBadge

private const val UPDATE = "Update OpenComs on your computer for this"

/** The person's own words for all agents, and the way to each one's. */
@Composable
internal fun WishesScreen(hub: Hub, onBack: () -> Unit, onAgent: (String) -> Unit) {
    val words by hub.wishes.words.collectAsStateWithLifecycle()
    val tooOld by hub.wishes.tooOld.collectAsStateWithLifecycle()
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val all = rememberTalkers(hub)
    // The answer also says whether the computer knows about this at all.
    LaunchedEffect(relay) { all.firstOrNull { it.id.startsWith(Hub.PC) }?.let { hub.wishes.ask(it.id.removePrefix(Hub.PC)) } }
    Page(onBack, title = "How they answer") {
        Lead("Tell all your agents, in your own words")
        Words(words.all, "Keep it friendly. Use metric. Answer in Spanish.", "How your agents should answer") { hub.wishes.write(null, it) }
        if (tooOld) Note(UPDATE)
        if (all.isNotEmpty()) {
            SectionLabel("Each agent, and what it's told")
            CardGroup {
                all.forEachIndexed { i, c ->
                    if (i > 0) RowDivider()
                    ListRow(c.name, words.each[c.id]?.trim()?.lineSequence()?.first()?.let { if (it.length > 60) it.take(59).trimEnd() + "…" else it }, onClick = { onAgent(c.id) }, leading = { AiBadge(Brands.of(c.kind, c.name), "idle", Modifier.size(44.dp)) }) { RowStatus(false) }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** More for one agent, and what OpenComs tells it already. */
@Composable
internal fun AgentWishesScreen(hub: Hub, contactId: String, onBack: () -> Unit) {
    val words by hub.wishes.words.collectAsStateWithLifecycle()
    val notes by hub.wishes.notes.collectAsStateWithLifecycle()
    val tooOld by hub.wishes.tooOld.collectAsStateWithLifecycle()
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val c = rememberTalkers(hub).firstOrNull { it.id == contactId }
    val name = c?.name ?: "This agent"
    val agent = contactId.removePrefix(Hub.PC).takeIf { contactId.startsWith(Hub.PC) }
    LaunchedEffect(agent, relay) { agent?.let(hub.wishes::ask) }
    val told = agent?.let { notes[it] }
    val note = if (agent != null) told?.note else conns.firstOrNull { it.vendor == contactId }?.let { PhoneNote.of(it.model, hub.screens.on(contactId)) }
    // An agent whose maker gave it instructions hears nothing from here.
    val deaf = told != null && told.note == null
    Page(onBack, title = name) {
        if (deaf) {
            Lead("$name follows its maker's instructions. OpenComs adds nothing.")
            return@Page
        }
        Lead("Only for $name, on top of what you tell all")
        Words(words.each[contactId].orEmpty(), "Explain it like I'm new to this.", "How $name should answer") { hub.wishes.write(contactId, it) }
        SectionLabel("What OpenComs tells it already")
        if (note != null) SelectionContainer {
            Text(note.replace("\n", "\n\n"), color = Muted, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).padding(16.dp))
        } else Note(if (tooOld) UPDATE else if (relay == RelayState.ONLINE) "Asking your computer…" else "Your computer isn't connected")
        Spacer(Modifier.height(24.dp))
    }
}

/** Kept as it's typed. "Reset" goes back to only what OpenComs says. */
@Composable
private fun Words(text: String, example: String, label: String, onText: (String) -> Unit) {
    OutlinedTextField(
        text, { onText(it.take(OwnWords.MOST)) }, placeholder = { Text(example, color = Muted, fontSize = 16.sp, lineHeight = 23.sp) }, minLines = 4, maxLines = 10,
        shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = Card, unfocusedContainerColor = Card, focusedBorderColor = Brand, unfocusedBorderColor = Card),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )
    Note("Counts from your next message")
    if (text.isNotEmpty()) Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) { SoftButton("Reset") { onText("") } }
}

/** Everyone who gets messages from here. */
@Composable
private fun rememberTalkers(hub: Hub): List<Hub.Contact> {
    val conns by hub.connections.collectAsStateWithLifecycle()
    val agents by hub.agents.collectAsStateWithLifecycle()
    val relay by hub.relay.state.collectAsStateWithLifecycle()
    return remember(conns, agents, relay) { hub.talkers() }
}
