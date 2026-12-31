package dev.opencoms.phone

import dev.opencoms.protocol.AskBody
import dev.opencoms.protocol.Emotions
import dev.opencoms.protocol.MsgAgentBody
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.choices
import dev.opencoms.protocol.screenSource
import dev.opencoms.protocol.tidyScreens
import dev.opencoms.protocol.withoutScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/** Which agents may answer with a page to fill in, by contact. Only what the person changed is kept. */
class ScreenSwitch(saved: String?, private val save: (String) -> Unit) {
    private val _set = MutableStateFlow(saved?.let { runCatching { Protocol.json.decodeFromString(FORMAT, it) }.getOrNull() }.orEmpty())
    val set: StateFlow<Map<String, Boolean>> = _set.asStateFlow()

    fun on(contactId: String) = _set.value[contactId] ?: AT_FIRST

    fun turn(contacts: List<String>, on: Boolean) {
        _set.update { it + contacts.associateWith { on } }
        save(Protocol.json.encodeToString(FORMAT, _set.value))
    }

    companion object {
        const val AT_FIRST = false
        private val FORMAT = MapSerializer(String.serializer(), Boolean.serializer())

        /** Copilot Studio agents follow their maker's instructions and are told nothing by OpenComs. */
        fun fits(vendor: String) = vendor != "copilot-studio"
    }
}

/** An answer from an agent with a key on this phone. A page in it is for the eyes only. */
internal fun answerOf(raw: String, replyTo: String?, screens: Boolean): MsgAgentBody {
    val tidy = MsgAgentBody(raw, emptyList(), summary = "").tidyScreens(screens)
    val page = tidy.screenSource
    val words = Emotions.reply(tidy.withoutScreen.text, replyTo = replyTo)
    return if (page == null) words else words.copy(text = "${words.text}\n\n$page".trim())
}

/** A question an agent asked by itself, for the watch: its answers to tap, and one to be asked again later. */
internal object Asking {
    /** "Later" needs this much time to make sense. */
    private const val SHORTEST_MS = 2 * 60_000L
    private const val LATER_MS = 10 * 60_000L
    const val LATER = "Later"
    private const val AGAIN = '~'

    /** The question may be shown several times, and a watch shows nothing twice with the same id. */
    fun againId(id: String, time: Int) = if (time == 0) id else "$id$AGAIN$time"
    fun idOf(shown: String) = shown.substringBefore(AGAIN)

    fun canWait(a: AskBody, now: Long) = a.expiresAt - now > SHORTEST_MS && a.options.orEmpty().none(::isLater)
    fun isLater(said: String) = said.trim().trimEnd('.', '!').equals(LATER, ignoreCase = true)

    /** When to ask again: soon, and always with time left to answer. */
    fun wait(a: AskBody, now: Long) = minOf(LATER_MS, (a.expiresAt - now) / 2)

    fun body(a: AskBody, now: Long): MsgAgentBody {
        val said = "<<<surprised>>> ${a.text}"
        val options = a.options.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
        val listed = if (options.isEmpty()) said else "$said Options: ${options.joinToString(", ")}."
        val tap = options.all { o -> o.none { it in "[]()\n`*_\\" } }
        val buttons = (if (tap) options.map { "[$it](reply:)" } else emptyList()) + (if (canWait(a, now)) listOf("[$LATER](reply:later)") else emptyList())
        val words = Emotions.reply(if (tap) said else listed)
        // Added after, because a reply's words end up on one line and buttons need their own.
        val body = if (buttons.isEmpty()) words else words.copy(text = words.text + "\n\n" + buttons.joinToString(" "))
        // Too many to show at once, so they are said.
        return if (options.isEmpty() || !tap || body.choices.isNotEmpty()) body else body.copy(segments = Emotions.reply(listed).segments)
    }
}
