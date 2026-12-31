package dev.opencoms.phone

import dev.opencoms.protocol.NoteGetBody
import dev.opencoms.protocol.NoteStateBody
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** The person's own words on how agents should answer: for all of them, and more for one, by contact. */
@Serializable
data class OwnWords(val all: String = "", val each: Map<String, String> = emptyMap()) {
    /** What goes along with a message to this one (SPEC §3, `wishes`). Its own come last, so they win. */
    fun of(contactId: String): String = listOf(all, each[contactId].orEmpty()).map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")

    fun with(contactId: String?, words: String): OwnWords {
        val kept = words.take(MOST)
        return if (contactId == null) copy(all = kept) else copy(each = if (kept.isBlank()) each - contactId else each + (contactId to kept))
    }

    companion object {
        /** Two of these and a line break stay below what a message may carry. */
        const val MOST = 1_900
    }
}

/**
 * How agents are told to answer. The person's words live here and go along with every message, so they count
 * from the next one. What OpenComs itself tells an agent is on the computer, which shows it when asked.
 */
class Wishes(
    private val scope: CoroutineScope,
    saved: String?,
    private val save: (String) -> Unit,
    private val send: suspend (type: String, body: JsonObject) -> Boolean,
) {
    private val _words = MutableStateFlow(saved?.let { runCatching { Protocol.json.decodeFromString(OwnWords.serializer(), it) }.getOrNull() } ?: OwnWords())
    val words: StateFlow<OwnWords> = _words.asStateFlow()

    /** What the computer said it tells each agent, by the agent's id there. */
    private val _notes = MutableStateFlow<Map<String, NoteStateBody>>(emptyMap())
    val notes: StateFlow<Map<String, NoteStateBody>> = _notes.asStateFlow()

    /** The computer's version doesn't know about any of this. */
    private val _tooOld = MutableStateFlow(false)
    val tooOld: StateFlow<Boolean> = _tooOld.asStateFlow()

    /** [contactId] null: for all agents. */
    fun write(contactId: String?, text: String) {
        _words.update { it.with(contactId, text) }
        save(Protocol.json.encodeToString(OwnWords.serializer(), _words.value))
    }

    fun ask(agent: String) {
        scope.launch { send(Types.NOTE_GET, Protocol.json.encodeToJsonElement(NoteGetBody.serializer(), NoteGetBody(agent)).jsonObject) }
    }

    fun onNote(n: NoteStateBody) {
        _tooOld.value = false
        _notes.update { it + (n.agent to n) }
    }

    fun onUnsupported(type: String) {
        if (type == Types.NOTE_GET) _tooOld.value = true
    }

    fun clear() {
        _notes.value = emptyMap()
        _tooOld.value = false
    }
}

/** What an agent with a key on this phone is told. The one for agents on the computer is in the bridge (note.ts) and can do more. */
internal object PhoneNote {
    private const val WATCH_MARK = "[watch]"

    /** The same example as in note.ts: small models copy an example far more reliably than they follow rules. */
    private val SCREEN = """
        When they have several things to set or tick, end with a form. Example:

        User: Make a form to plan my trip, with a list to pack.
        You: Here is your trip form.
        ```screen
        # Trip
        [Days](number:3?min=1&max=14&unit=days)
        [Leave at](time:08:30)
        [Travel by](pick:Car | Train)
        - [ ] Passport
        - [ ] Tickets
        [Save](reply:) [Cancel](reply:)
        ```

        A form has only these kinds of lines, and progress: [Backup](progress:60). What they fill in comes back as their next message.
    """.trimIndent()

    fun of(model: String, screens: Boolean = false): String = listOfNotNull(
        "You are talking with the user through OpenComs, an app on their phone and smartwatch.",
        "Start with the result, in plain sentences that can be read aloud: no markdown, lists, tables or emoji unless asked.",
        "If the message ends with $WATCH_MARK, they spoke into their watch: 1 to 3 short spoken sentences, about 40 words. Don't mention $WATCH_MARK.",
        SCREEN.takeIf { screens },
        if (model == "openrouter/auto") "OpenRouter picks an AI model for each message. You aren't told which one you are, so say that if they ask."
        else "You run as the model $model. Say so if they ask.",
    ).joinToString("\n")

    fun withWishes(note: String, wishes: String): String =
        if (wishes.isEmpty()) note else "$note\n\nThe user's own words on how you should answer. Where they differ from the above, follow these:\n$wishes"

    fun mark(text: String, fromWatch: Boolean): String = if (fromWatch) "$text\n\n$WATCH_MARK" else text
}
