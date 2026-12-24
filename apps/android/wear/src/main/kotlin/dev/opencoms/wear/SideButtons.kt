package dev.opencoms.wear

import android.Manifest
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import androidx.wear.input.WearableButtons
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import dev.opencoms.protocol.ButtonActions
import dev.opencoms.protocol.ButtonChoices
import dev.opencoms.protocol.ButtonWire
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.WatchButton
import dev.opencoms.protocol.WatchButtons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlin.math.atan2

/** Which buttons a watch has: known watches by model, any other by what Wear OS reports. */
object KnownWatches {
    const val HOME = "home"
    const val QUICK = "quick"
    const val BACK = "back"

    private val home = WatchButton(HOME, "Top button", -30f, "Home", fixed = true)
    private val quick = WatchButton(QUICK, "Middle button", 0f, "Samsung shortcut", ButtonActions.TALK)
    private val back = WatchButton(BACK, "Bottom button", 30f, "Go back")

    /** Watch 8 Classic, Ultra and Ultra 2 have the round Quick button in the middle. */
    private val withQuick = listOf("SM-L50", "SM-L70", "SM-L71")

    /**
     * [reported] = the free buttons Wear OS knows (KEYCODE_STEM_1 to 3), [hasQuick] = the watch has a setting for a Quick button.
     * The [play] build doesn't ask for the permission that button needs, so it leaves the button out.
     */
    fun buttons(maker: String, model: String, reported: List<WatchButton>, hasQuick: Boolean, canTakeQuick: Boolean, play: Boolean = BuildConfig.PLAY): List<WatchButton> =
        if (maker.equals("samsung", ignoreCase = true)) {
            val q = quick.copy(locked = !canTakeQuick).takeIf { !play && (hasQuick || withQuick.any { model.startsWith(it, ignoreCase = true) }) }
            listOfNotNull(home, q, back)
        } else {
            // The first button always belongs to the watch.
            listOf(WatchButton(HOME, "Main button", null, "Home", fixed = true)) + reported
        }

    /** The button a key press came from, or null when it isn't one of [all]. */
    fun idOf(keyCode: Int, all: List<WatchButton>): String? = when (keyCode) {
        // The Watch 8 Classic's Quick button is wired as this key. Whether Samsung passes it on isn't known.
        KeyEvent.KEYCODE_STEM_1 -> if (all.any { it.id == QUICK }) QUICK else "stem1"
        KeyEvent.KEYCODE_STEM_2 -> "stem2"
        KeyEvent.KEYCODE_STEM_3 -> "stem3"
        // Galaxy watches report the bottom button as either one.
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_STEM_PRIMARY -> BACK
        else -> null
    }?.takeIf { id -> all.any { it.id == id } }
}

/** This watch's buttons and what the phone app says they do. */
class SideButtons(private val context: Context) : DataClient.OnDataChangedListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefs = context.getSharedPreferences("opencoms_buttons", Context.MODE_PRIVATE)

    @Volatile var all: List<WatchButton> = emptyList()
        internal set
    @Volatile var choices: ButtonChoices = decode(prefs.getString(CHOICES, null))
        internal set
    private var doPath: String? = null
    private var listening = false
    private var told: List<WatchButton>? = null

    /** Set while the app is on screen: gets a Quick button's id, then true when it goes down or false when it's let go. */
    @Volatile var onQuick: ((Boolean) -> Unit)? = null

    /** The Quick button came in as a key, so its event through [QuickButtonService] is the same press again. */
    @Volatile var quickIsKey = false

    fun action(id: String): String = all.firstOrNull { it.id == id }?.let(choices::of) ?: ButtonActions.NORMAL

    /** The app came to the front. */
    fun open(activity: android.app.Activity) {
        all = KnownWatches.buttons(Build.MANUFACTURER, Build.MODEL, reported(activity), setting() != null, canTakeQuick())
        Log.i(TAG, "${Build.MODEL} has " + all.joinToString { "${it.id}=${action(it.id)}" + if (it.locked) " (locked)" else "" })
        takeQuick()
        scope.launch {
            try {
                sync()
            } catch (e: Exception) {
                Log.w(TAG, "can't share the buttons with the phone", e)
            }
        }
    }

    private suspend fun sync() {
        val data = Wearable.getDataClient(context)
        if (doPath == null) doPath = ButtonWire.doPath(Wearable.getNodeClient(context).localNode.await().id)
        if (!listening) {
            data.addListener(this).await()
            listening = true
        }
        val items = data.getDataItems(Uri.parse("wear://*$doPath")).await()
        try {
            items.forEach(::read)
        } finally {
            items.release()
        }
        val now = all
        if (now != told) {
            val req = PutDataMapRequest.create(ButtonWire.PATH_HAS)
            req.dataMap.putString(ButtonWire.KEY, Protocol.json.encodeToString(WatchButtons.serializer(), WatchButtons(now)))
            data.putDataItem(req.asPutDataRequest().setUrgent()).await()
            told = now
        }
    }

    override fun onDataChanged(events: com.google.android.gms.wearable.DataEventBuffer) {
        events.filter { it.type == DataEvent.TYPE_CHANGED }.forEach { read(it.dataItem) }
    }

    private fun read(item: DataItem) {
        if (item.uri.path != doPath) return
        val json = DataMapItem.fromDataItem(item).dataMap.getString(ButtonWire.KEY) ?: return
        val new = decode(json)
        if (new == choices) return
        choices = new
        prefs.edit().putString(CHOICES, json).apply()
        // The Quick button may have been given or taken back while the app is open.
        if (onQuick != null) if (action(KnownWatches.QUICK) == ButtonActions.NORMAL) giveQuickBack() else takeQuick()
    }

    private fun reported(activity: android.app.Activity): List<WatchButton> = listOf(
        KeyEvent.KEYCODE_STEM_1 to "stem1", KeyEvent.KEYCODE_STEM_2 to "stem2", KeyEvent.KEYCODE_STEM_3 to "stem3",
    ).mapIndexedNotNull { i, (key, id) ->
        try {
            val info = WearableButtons.getButtonInfo(activity, key) ?: return@mapIndexedNotNull null
            val m = activity.resources.displayMetrics
            val at = if (info.x < 0 || info.y < 0) null
            else Math.toDegrees(atan2(info.y - m.heightPixels / 2.0, info.x - m.widthPixels / 2.0)).toFloat()
            val name = WearableButtons.getButtonLabel(activity, key)?.toString()?.ifBlank { null } ?: "Button ${i + 2}"
            WatchButton(id, name, at, "Nothing", if (i == 0) ButtonActions.TALK else ButtonActions.NORMAL)
        } catch (e: Exception) {
            Log.w(TAG, "can't ask about button $id", e)
            null
        }
    }

    // ---- Samsung's Quick button. Its presses never reach an app as keys. The watch starts the service named in a
    // setting instead, so OpenComs puts its own there while it's on screen and restores the old one when it leaves.

    private fun canTakeQuick() =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun setting(): String? = runCatching { Settings.Global.getString(context.contentResolver, SETTING) }.getOrNull()?.ifBlank { null }

    private val mine get() = ComponentName(context, QuickButtonService::class.java).flattenToString()

    private fun takeQuick() {
        if (all.none { it.id == KnownWatches.QUICK } || !canTakeQuick() || action(KnownWatches.QUICK) == ButtonActions.NORMAL) return
        val before = setting()
        // commit: the old value has to be safe before it's replaced
        if (before != mine && (before != null || !prefs.contains(BEFORE))) prefs.edit().putString(BEFORE, before ?: SAMSUNG_DEFAULT).commit()
        put(mine)
    }

    /** Back to what the button did before OpenComs. */
    fun giveQuickBack() {
        val before = prefs.getString(BEFORE, null) ?: return
        val now = setting()
        // Somebody chose something else in the meantime: leave that.
        if ((now == null || now == mine) && !put(before)) return
        prefs.edit().remove(BEFORE).commit()
    }

    /**
     * At every start, before anything is on screen: still borrowed means the app didn't get to stop properly.
     * A crash gives it back at once.
     */
    fun recover() {
        giveQuickBack()
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { giveQuickBack() }
            next?.uncaughtException(t, e)
        }
    }

    private fun put(value: String): Boolean = try {
        Settings.Global.putString(context.contentResolver, SETTING, value)
    } catch (e: Exception) {
        Log.w(TAG, "can't change the Quick button", e)
        false
    }

    companion object {
        const val TAG = "OpenComsButtons"
        internal const val SETTING = "setting_action_button_press"
        internal const val SAMSUNG_DEFAULT = "com.samsung.android.wear.shealth/com.samsung.android.wear.shealth.service.ActionButtonService"
        private const val CHOICES = "choices"
        private const val BEFORE = "quick_before"

        private fun decode(json: String?): ButtonChoices =
            json?.let { runCatching { Protocol.json.decodeFromString(ButtonChoices.serializer(), it) }.getOrNull() } ?: ButtonChoices()
    }
}

/**
 * One press of a button bound to Talk. A short press starts and the next press sends;
 * holding it works like holding the screen, so letting go sends.
 */
class TalkPress(private val now: () -> Long, private val listening: () -> Boolean, private val start: () -> Unit, private val send: () -> Unit) {
    private var startedAt: Long? = null

    fun down() {
        startedAt = null
        if (listening()) {
            send()
        } else {
            start()
            startedAt = now()
        }
    }

    fun up() {
        val at = startedAt ?: return
        startedAt = null
        if (now() - at >= HOLD_MS && listening()) send()
    }

    companion object {
        const val HOLD_MS = 600L
    }
}

/** Turns Samsung's Quick button events into down and up. Some watches may only report the finished click. */
class QuickPresses(private val press: (Boolean) -> Unit) {
    private var sawDown = false

    fun event(kind: Int) {
        when (kind) {
            DOWN -> {
                sawDown = true
                press(true)
            }
            UP -> press(false)
            CLICK, LONG, MULTI -> {
                if (!sawDown) {
                    press(true)
                    press(false)
                }
                // A long press is reported while the button is still down.
                if (kind != LONG) sawDown = false
            }
        }
    }

    companion object {
        const val DOWN = 0
        const val UP = 1
        const val CLICK = 2
        const val LONG = 3
        const val MULTI = 5
    }
}

/** An update stops the app without warning. Starting it for this is enough: [SideButtons.recover] does the rest. */
class UpdatedReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {}
}

/** The watch starts this for every Quick button event while OpenComs is on screen. */
class QuickButtonService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val kind = intent?.getIntExtra("ACTION_KEY_EVENT", -1) ?: -1
        Log.i(SideButtons.TAG, "Quick button event $kind")
        val buttons = WatchApp.instance.buttons
        val press = buttons.onQuick
        // Not on screen, so it wasn't given back when the app stopped, e.g. after a crash.
        if (press == null) buttons.giveQuickBack() else if (!buttons.quickIsKey) presses.event(kind)
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        // Outlives the service, which stops after each event.
        private val presses = QuickPresses { down -> WatchApp.instance.buttons.onQuick?.invoke(down) }
    }
}
