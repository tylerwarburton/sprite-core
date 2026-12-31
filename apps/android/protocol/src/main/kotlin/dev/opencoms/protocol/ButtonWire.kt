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

/** What a button can do. */
object ButtonActions {
    /** from the watch face: open OpenComs */
    const val OPEN = "open"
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

    /** while OpenComs is on screen */
    val inApp = listOf(TALK, REPLAY, NEXT, PREVIOUS, PHONE, NORMAL)
    /** while it isn't */
    val onFace = listOf(OPEN, TALK, NORMAL)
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
    /** a press on the watch face or in another app, instead of in OpenComs */
    val face: Boolean = false,
    /** needs [ButtonSetup.COMMAND], so the phone keeps it under Developer, also once that's done */
    val developer: Boolean = false,
) {
    val actions get() = if (face) ButtonActions.onFace else ButtonActions.inApp
}

/**
 * Samsung's middle button, a developer option that's off until its owner runs [COMMAND]. OpenComs may then change
 * protected settings, of which it only touches [SETTING], and may open itself over the watch face. Both stay through
 * updates and restarts.
 */
object ButtonSetup {
    /** the watch setting that names who gets the button's presses */
    const val SETTING = "setting_action_button_press"
    const val SAMSUNG = "com.samsung.android.wear.shealth/com.samsung.android.wear.shealth.service.ActionButtonService"
    const val COMMAND = "adb shell \"pm grant dev.opencoms android.permission.WRITE_SECURE_SETTINGS; appops set dev.opencoms SYSTEM_ALERT_WINDOW allow\""
    /** The button first: afterwards OpenComs can't give it back. */
    const val UNDO = "adb shell \"settings put global $SETTING $SAMSUNG; pm revoke dev.opencoms android.permission.WRITE_SECURE_SETTINGS; appops set dev.opencoms SYSTEM_ALERT_WINDOW default\""
}

@Serializable
data class WatchButtons(val buttons: List<WatchButton> = emptyList())

/** Button id to one of [ButtonActions]. */
@Serializable
data class ButtonChoices(val by: Map<String, String> = emptyMap()) {
    /** An action from a newer phone that this watch doesn't know leaves the button alone. */
    fun of(b: WatchButton): String = when {
        b.fixed -> ButtonActions.NORMAL
        else -> (by[b.id] ?: b.preset).takeIf { it in b.actions } ?: ButtonActions.NORMAL
    }
}
