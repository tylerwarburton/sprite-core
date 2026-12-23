package dev.opencoms.phone

import android.app.Activity
import android.app.ActivityOptions
import android.app.Application
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import dev.opencoms.protocol.AiBrand
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Senders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/** What one widget shows. Pure, so the rules can be tested. */
internal data class WidgetFace(val contact: Hub.Contact, val state: State, val canSwitch: Boolean) {
    enum class State { IDLE, THINKING, TALKING, NEW, SETUP }

    companion object {
        /** [chosen] = contact id picked on this widget; when it's gone, the first AI. [seenAt] = when the app was last on screen. */
        fun of(contacts: List<Hub.Contact>, chosen: String?, items: List<ChatItem>, busy: Set<String>, playing: String?, seenAt: Long): WidgetFace {
            val c = contacts.firstOrNull { it.id == chosen } ?: contacts.first()
            val thread = items.filter { it.agent == c.id }
            val last = thread.lastOrNull()
            // An answer to something said on the watch was heard there.
            val forWatch = thread.lastOrNull { it.fromUser }?.origin == Senders.WATCH
            val state = when {
                c.id == Hub.DEMO -> State.SETUP
                playing == c.id -> State.TALKING
                c.id in busy -> State.THINKING
                last != null && !last.fromUser && !forWatch && last.ts > seenAt -> State.NEW
                else -> State.IDLE
            }
            return WidgetFace(c, state, contacts.size > 1)
        }

        /** The contact [step] places further, around the end. */
        fun step(contacts: List<Hub.Contact>, from: String, step: Int): String {
            val at = contacts.indexOfFirst { it.id == from }.coerceAtLeast(0)
            return contacts[(at + step).mod(contacts.size)].id
        }
    }
}

/** Home screen widget: one AI. A tap on it opens [TalkActivity], the arrows go to the next AI. */
open class AiWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.draw(context, ids.toSet())

    override fun onDeleted(context: Context, ids: IntArray) = Widgets.forget(context, ids)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_STEP) {
            Widgets.step(context, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0), intent.getIntExtra(EXTRA_STEP, 1))
        } else {
            super.onReceive(context, intent)
        }
    }

    companion object {
        const val ACTION_STEP = "dev.opencoms.widget.STEP"
        const val EXTRA_STEP = "step"
    }
}

/** The same widget on the Galaxy Z Flip's cover screen. */
class AiCoverWidget : AiWidget()

/** Keeps the widgets in step with the [Hub] for as long as the app's process runs. */
internal object Widgets {
    /** Samsung's number for the cover screen; the main screen is 0. */
    private const val COVER_DISPLAY = 1

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val drawn = HashMap<Int, WidgetFace>()
    private val seenAt = MutableStateFlow(System.currentTimeMillis())
    @Volatile private var onScreen = 0

    private fun prefs(context: Context) = context.getSharedPreferences("opencoms_widgets", Context.MODE_PRIVATE)

    fun start(app: Application, hub: Hub) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { onScreen++ }
            override fun onActivityPaused(activity: Activity) {
                onScreen--
                seenAt.value = System.currentTimeMillis()
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        scope.launch {
            merge(hub.items, hub.busy, hub.tts.playing, hub.connections, hub.agents, hub.relay.state, seenAt).conflate().collect {
                draw(app)
                // A reply grows many times a second; the widget only needs to keep up roughly.
                delay(250)
            }
        }
    }

    private fun face(context: Context, id: Int): WidgetFace {
        val hub = OpenComsApp.instance.hub
        return WidgetFace.of(
            hub.contacts(), prefs(context).getString("$id", null), hub.items.value, hub.busy.value, hub.tts.playing.value?.agent,
            if (onScreen > 0) Long.MAX_VALUE else seenAt.value,
        )
    }

    /** Draws the widgets that changed. [force]: these ones anyway, because Android asked for them. */
    @Synchronized
    fun draw(context: Context, force: Set<Int> = emptySet()) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        for ((type, cover) in listOf(AiWidget::class.java to false, AiCoverWidget::class.java to true)) {
            for (id in manager.getAppWidgetIds(ComponentName(context, type))) {
                val face = face(context, id)
                if (id !in force && drawn[id] == face) continue
                manager.updateAppWidget(id, views(context, id, face, cover))
                drawn[id] = face
            }
        }
    }

    fun step(context: Context, id: Int, step: Int) {
        val next = WidgetFace.step(OpenComsApp.instance.hub.contacts(), face(context, id).contact.id, step)
        prefs(context).edit().putString("$id", next).apply()
        draw(context)
    }

    @Synchronized
    fun forget(context: Context, ids: IntArray) {
        prefs(context).edit().apply { ids.forEach { remove("$it") } }.apply()
        ids.forEach { drawn.remove(it) }
    }

    fun views(context: Context, id: Int, face: WidgetFace, cover: Boolean): RemoteViews {
        val brand = Brands.of(face.contact.kind, face.contact.name)
        val accent = brand.accent.toInt()
        val line = context.getString(
            when (face.state) {
                WidgetFace.State.IDLE -> R.string.widget_idle
                WidgetFace.State.THINKING -> R.string.widget_thinking
                WidgetFace.State.TALKING -> R.string.widget_talking
                WidgetFace.State.NEW -> R.string.widget_new
                WidgetFace.State.SETUP -> R.string.widget_setup
            },
        )
        return RemoteViews(context.packageName, if (cover) R.layout.widget_ai_cover else R.layout.widget_ai).apply {
            val logo = brand.mark?.let { logoRes(it.id) }
            if (logo != null) setImageViewResource(R.id.widget_logo, logo) else setImageViewBitmap(R.id.widget_logo, monogram(brand))
            setTextViewText(R.id.widget_name, brand.name)
            setTextViewText(R.id.widget_line, line)
            setTextColor(R.id.widget_line, if (face.state == WidgetFace.State.NEW) accent else 0xFF8B95A5.toInt())
            setViewVisibility(R.id.widget_moving, if (face.state == WidgetFace.State.THINKING) View.VISIBLE else View.INVISIBLE)
            setViewVisibility(R.id.widget_ring, if (face.state == WidgetFace.State.TALKING || face.state == WidgetFace.State.NEW) View.VISIBLE else View.INVISIBLE)
            setInt(R.id.widget_ring, "setColorFilter", accent)
            if (Build.VERSION.SDK_INT >= 31) setColorStateList(R.id.widget_moving, "setIndeterminateTintList", ColorStateList.valueOf(accent))
            val arrows = if (face.canSwitch) View.VISIBLE else View.INVISIBLE
            setViewVisibility(R.id.widget_prev, arrows)
            setViewVisibility(R.id.widget_next, arrows)
            setContentDescription(android.R.id.background, "${brand.name}. $line")
            setOnClickPendingIntent(android.R.id.background, open(context, id, face, cover))
            setOnClickPendingIntent(R.id.widget_prev, stepIntent(context, id, -1, cover))
            setOnClickPendingIntent(R.id.widget_next, stepIntent(context, id, 1, cover))
        }
    }

    private fun open(context: Context, id: Int, face: WidgetFace, cover: Boolean): PendingIntent {
        val setup = face.state == WidgetFace.State.SETUP
        val intent = Intent(context, if (setup) MainActivity::class.java else TalkActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!setup) intent.setData(Uri.parse("opencoms-widget://$id/talk")).putExtra(TalkActivity.EXTRA_CONTACT, face.contact.id)
            .putExtra(TalkActivity.EXTRA_SHOW_REPLY, face.state == WidgetFace.State.NEW || face.state == WidgetFace.State.TALKING)
        // Setting up needs the big screen, so that one opens there.
        val options = if (cover) ActivityOptions.makeBasic().setLaunchDisplayId(if (setup) 0 else COVER_DISPLAY).toBundle() else null
        return PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE, options)
    }

    private fun stepIntent(context: Context, id: Int, step: Int, cover: Boolean): PendingIntent {
        val intent = Intent(context, if (cover) AiCoverWidget::class.java else AiWidget::class.java).setAction(AiWidget.ACTION_STEP)
            .setData(Uri.parse("opencoms-widget://$id/step/$step"))
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id).putExtra(AiWidget.EXTRA_STEP, step)
        return PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** For an AI without an official logo: its initials on its colour, like [AiBadge]. */
    private fun monogram(brand: AiBrand): Bitmap {
        val size = 256
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = brand.accent.toInt() }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.color = 0xFF15161A.toInt()
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = size * when (brand.badgeText.length) { 1 -> 0.46f; 2 -> 0.36f; else -> 0.27f }
        canvas.drawText(brand.badgeText, size / 2f, size / 2f - (paint.ascent() + paint.descent()) / 2, paint)
        return bitmap
    }
}
