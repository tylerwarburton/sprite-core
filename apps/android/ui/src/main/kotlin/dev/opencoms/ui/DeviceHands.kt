package dev.opencoms.ui

import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import dev.opencoms.protocol.DeviceDidBody
import dev.opencoms.protocol.DeviceDoBody
import dev.opencoms.protocol.DeviceLook
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone

/**
 * What an agent can do on this device (SPEC.md, "Doing things on the device"). Only what Android's own screens and apps
 * offer to every app, so nothing here needs a new permission.
 */
class DeviceHands(
    private val app: Application,
    /** "phone" or "watch" */
    private val device: String,
    /** opens the page to add a connection for this agent, filled in as in the message with this id; null = this device has none */
    private val connect: ((id: String, agent: String, d: DeviceDoBody) -> Intent)? = null,
    /** the page of OpenComs in front, in plain words */
    private val screen: () -> String? = { null },
    /** offers it for a tap, when no screen may open by itself. False when that can't be shown */
    private val offer: (title: String, open: Intent) -> Boolean,
) {
    /** Android lets only an app that is on screen open another one, and says nothing when it doesn't. */
    @Volatile private var front: Activity? = null

    init {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                front = activity
            }

            override fun onActivityPaused(activity: Activity) {
                if (front === activity) front = null
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /** Does it, and says what became of it. [id]: of the device.do. */
    fun act(id: String, agent: String, d: DeviceDoBody): DeviceDidBody {
        if (d.action == "look") return DeviceDidBody(id, DeviceDidBody.DONE, look())
        val intent = (if (d.action == "open" && d.page == "connect") connect?.takeIf { d.canFillIn() }?.invoke(id, agent, d) else d.intent()) ?: return DeviceDidBody(id, DeviceDidBody.CANT)
        val state = open(d.title(), intent)
        return DeviceDidBody(id, if (state == DeviceDidBody.DONE && (d.action == "event" || d.action == "text" || d.url != null)) DeviceDidBody.WAITING else state)
    }

    /** Opens it, or offers it for a tap while the app isn't on screen. Says which, as in [DeviceDidBody.state]. */
    fun open(title: String, intent: Intent): String {
        val here = front ?: return if (offer(title, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) DeviceDidBody.WAITING else DeviceDidBody.CANT
        return try {
            here.startActivity(intent)
            DeviceDidBody.DONE
        } catch (e: Exception) {
            Log.w("OpenComs", "no app for ${intent.action}", e)
            DeviceDidBody.CANT
        }
    }

    private fun look(): DeviceLook {
        val battery = app.getSystemService(BatteryManager::class.java)
        val audio = app.getSystemService(AudioManager::class.java)
        val loudest = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0
        return DeviceLook(
            device,
            screen = front?.let { screen() }?.take(80),
            battery = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 },
            charging = battery?.isCharging,
            volume = if (loudest > 0) audio!!.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / loudest else null,
            alarm = app.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime,
            zone = TimeZone.getDefault().id,
        )
    }
}

/** What to tap, in the person's words. */
internal fun DeviceDoBody.title(): String = when (action) {
    "timer" -> "Start the ${label ?: "timer"}" + if (label == null) "" else " timer"
    "alarm" -> "Set the alarm for $time"
    "navigate" -> "Directions to $to"
    "event" -> "Save “$title”"
    "text" -> "Send your text"
    else -> "Open ${if (page == "connect") "“Add a connection”" else "the settings"}"
}

private val PAGES = mapOf(
    "settings" to Settings.ACTION_SETTINGS, "wifi" to Settings.ACTION_WIFI_SETTINGS, "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
    "sound" to Settings.ACTION_SOUND_SETTINGS, "display" to Settings.ACTION_DISPLAY_SETTINGS, "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
    "notifications" to "android.settings.NOTIFICATION_SETTINGS", "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS, "apps" to Settings.ACTION_APPLICATION_SETTINGS,
    "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS, "date" to Settings.ACTION_DATE_SETTINGS, "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
)
private val NUMBER = Regex("""\+?[0-9][0-9 ().-]{1,30}""")

/** What a new connection may look like (SPEC.md, `add` in `approvals.do`). Nothing to fill in is fine too. */
private fun DeviceDoBody.canFillIn(): Boolean =
    if (url == null) name == null && header == null
    else Regex("https?://\\S{1,1990}").matches(url!!) && name?.let(Regex("[A-Za-z0-9]{1,32}")::matches) != false && header?.let(Regex("[A-Za-z0-9-]{1,64}")::matches) != false

/** What Android opens for it. Null for anything that isn't exactly as in SPEC.md: an agent wrote it. */
internal fun DeviceDoBody.intent(): Intent? = runCatching {
    when (action) {
        "timer" -> seconds?.takeIf { it in 1..86_400 }?.let { Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, it).named(label).putExtra(AlarmClock.EXTRA_SKIP_UI, true) }
        "alarm" -> time?.let(LocalTime::parse)?.let { Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, it.hour).putExtra(AlarmClock.EXTRA_MINUTES, it.minute).named(label).putExtra(AlarmClock.EXTRA_SKIP_UI, true) }
        // Google Maps takes this over where it's installed, and a browser shows it everywhere else.
        "navigate" -> to?.takeIf { it.isNotBlank() }?.let { Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=" + Uri.encode(it.take(200)))) }
        "open" -> PAGES[page]?.let(::Intent)
        "event" -> event()
        "text" -> text?.takeIf { it.isNotBlank() && (to == null || NUMBER.matches(to!!)) }?.let { Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(to.orEmpty()))).putExtra("sms_body", it.take(2000)) }
        else -> null
    }
}.getOrNull()

private fun Intent.named(label: String?) = apply { if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.take(80)) }

private fun DeviceDoBody.event(): Intent? {
    val from = start ?: return null
    val name = title?.takeIf { it.isNotBlank() } ?: return null
    val i = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE, name.take(200))
    val whole = 'T' !in from
    // Android counts whole days in UTC, and the end is the day after the last one.
    fun at(s: String, last: Boolean): Long =
        if (whole) LocalDate.parse(s.substringBefore('T')).plusDays(if (last) 1 else 0).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        else LocalDateTime.parse(s).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val begins = at(from, last = false)
    i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begins)
    if (whole) i.putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
    end?.let { at(it, last = true) }?.takeIf { it > begins }?.let { i.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, it) }
    place?.let { i.putExtra(CalendarContract.Events.EVENT_LOCATION, it.take(200)) }
    notes?.let { i.putExtra(CalendarContract.Events.DESCRIPTION, it.take(2000)) }
    return i
}
