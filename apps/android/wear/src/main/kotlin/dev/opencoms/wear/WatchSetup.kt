package dev.opencoms.wear

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.opencoms.protocol.Alerts
import dev.opencoms.ui.DebugLog
import kotlin.math.roundToInt

/** How this watch is set up, for someone who helps and can't see it. Goes to the phone with the debug log ([WatchDebug]). */
internal data class WatchSetup(
    val device: String = "",
    val phone: PhoneLink = PhoneLink.CONNECTED,
    val microphone: Boolean = true,
    val notifications: Boolean = true,
    /** one of [Alerts] */
    val alerts: String = Alerts.LOOK,
    /** Do Not Disturb, bedtime or theater mode, or muted */
    val quiet: Boolean = false,
    /** how loud replies are, in percent */
    val volume: Int = 100,
    val saver: Boolean = false,
    val battery: String = "",
    val charging: Boolean = false,
    val agents: List<String> = emptyList(),
    val buttons: String = "",
    /** said without a signal, and not sent yet */
    val unsent: Int = 0,
    /** why the watch spoke with its own voice last time */
    val ownVoice: String? = null,
    val recorder: Boolean = false,
) {
    fun problems(): List<String> = buildList {
        if (phone == PhoneLink.NONE) add("The watch doesn't find the phone.")
        if (!microphone) add("The microphone isn't allowed on the watch, so talking doesn't work.")
        if (!notifications) add("Notifications are off on the watch, so new messages don't show.")
        if (volume == 0 && alerts != Alerts.BUZZ) add("The volume on the watch is at its lowest, so replies can't be heard.")
        if (quiet && alerts == Alerts.SPEAK) add("The watch is set to speak new messages, but it's muted or on Do Not Disturb, which wins.")
        if (unsent > 0) add("$unsent spoken message${if (unsent == 1) "" else "s"} still wait to be sent.")
        ownVoice?.let { add("The watch used its own voice last time: $it") }
    }

    fun lines(): List<String> {
        fun yes(b: Boolean) = if (b) "yes" else "no"
        return listOf(
            "device: $device",
            "phone: $phone",
            "allowed: microphone ${yes(microphone)}, notifications ${yes(notifications)}",
            "new message: $alerts, muted or Do Not Disturb ${yes(quiet)}, volume $volume%",
            "battery: $battery, charging ${yes(charging)}, saver ${if (saver) "on" else "off"}",
            "agents shown: ${agents.joinToString().ifEmpty { "none" }}",
            "buttons: ${buttons.ifEmpty { "none known" }}",
            "recorder: ${if (recorder) "on" else "off"}, messages not sent yet: $unsent",
        )
    }

    companion object {
        fun of(context: Context, hub: WatchHub): WatchSetup {
            val buttons = WatchApp.instance.buttons
            return WatchSetup(
                device = DebugLog.device(context),
                phone = hub.finder.link.value,
                microphone = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
                notifications = NotificationManagerCompat.from(context).areNotificationsEnabled(),
                alerts = hub.alerts.how,
                quiet = hub.alerts.quiet,
                volume = (Volume(context).level * 100).roundToInt(),
                saver = context.getSystemService(PowerManager::class.java).isPowerSaveMode,
                battery = "${DebugLog.battery(context)}%",
                charging = hub.alerts.charging,
                agents = hub.contacts.value.filter { !it.isNobody }.map { it.name },
                buttons = buttons.all.joinToString(" ") { "${it.id}=${buttons.action(it.id)}" + if (it.locked) "(locked)" else "" },
                unsent = hub.unsent.waiting.value.size,
                ownVoice = hub.speaker.fallback.value,
                recorder = hub.recorder.on.value,
            )
        }
    }
}
