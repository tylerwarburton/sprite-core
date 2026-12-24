package dev.opencoms.protocol

import kotlinx.serialization.Serializable

/**
 * The buttons on the side of the watch. Like [VoiceWire] this stays between watch and phone, outside envelopes.
 * Both directions are data items, so each side still knows them while the other is away:
 * - [PATH_HAS]: every watch tells which buttons it has ([WatchButtons]). The item's host is the watch's node id.
 * - [doPath]: the phone tells one watch what its buttons do ([ButtonChoices]).
 */
object ButtonWire {
    const val PATH_HAS = "/opencoms/buttons/has"
    const val KEY = "json"

    fun doPath(watch: String) = "/opencoms/buttons/do/$watch"
}

/** What a button can do in OpenComs. */
object ButtonActions {
    /** press to talk, press again to send; or hold and let go */
    const val TALK = "talk"
    /** the last answer again, or stop it */
    const val REPLAY = "replay"
    const val NEXT = "next"
    const val PREVIOUS = "previous"
    /** this chat on the phone */
    const val PHONE = "phone"
    /** what the button does in every other app */
    const val NORMAL = "normal"

    val all = listOf(TALK, REPLAY, NEXT, PREVIOUS, PHONE, NORMAL)
}

/** [at] = where it sits on the case in degrees: 0 is 3 o'clock, 90 is 6 o'clock. Null when the watch doesn't say. */
@Serializable
data class WatchButton(
    val id: String,
    val name: String,
    val at: Float? = null,
    /** what it does by itself, e.g. "Go back" */
    val normal: String = "Normal",
    /** until something is chosen */
    val preset: String = ButtonActions.NORMAL,
    /** the watch keeps this one for itself */
    val fixed: Boolean = false,
    /** the watch hands it over only after [ButtonSetup.COMMAND] */
    val locked: Boolean = false,
)

object ButtonSetup {
    const val COMMAND = "adb shell pm grant dev.opencoms android.permission.WRITE_SECURE_SETTINGS"
}

@Serializable
data class WatchButtons(val buttons: List<WatchButton> = emptyList())

/** Button id to one of [ButtonActions]. */
@Serializable
data class ButtonChoices(val by: Map<String, String> = emptyMap()) {
    /** An action from a newer phone that this watch doesn't know leaves the button alone. */
    fun of(b: WatchButton): String = when {
        b.fixed -> ButtonActions.NORMAL
        else -> (by[b.id] ?: b.preset).takeIf { it in ButtonActions.all } ?: ButtonActions.NORMAL
    }
}
