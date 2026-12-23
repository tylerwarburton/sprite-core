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
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.widget.RemoteViewsCompat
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One AI in the widget. [reply] = its latest complete answer, unless you wrote something after it. */
internal data class WidgetCard(val contact: Hub.Contact, val state: State, val reply: String? = null, val unread: Int = 0) {
    enum class State { IDLE, THINKING, TALKING, NEW, SETUP }
}

/** Everything the widget shows, in the order you swipe through it. Pure, so the rules can be tested. */
internal data class WidgetDeck(val cards: List<WidgetCard>) {
    /** AIs that left something you haven't seen, newest first. They get a card of their own, before the others. */
    val inbox: List<WidgetCard> get() = cards.filter { it.unread > 0 }

    /** What is on top. When this changes, the widget goes back to its first card. */
    val top: String get() = inbox.joinToString { "${it.contact.id}:${it.unread}" } + "|" + cards.first().contact.id

    companion object {
        /** [seenAt] = when you last looked at this contact's messages. */
        fun of(contacts: List<Hub.Contact>, items: List<ChatItem>, busy: Set<String>, playing: String?, seenAt: (String) -> Long): WidgetDeck {
            val threads = items.groupBy { it.agent }
            val cards = contacts.map { c ->
                val thread = threads[c.id].orEmpty()
                // While an answer is still being written it only counts as thinking (or talking).
                val last = thread.lastOrNull()?.takeIf { !it.fromUser && !it.id.startsWith("part:") }
                val seen = seenAt(c.id)
                // An answer to something said on the watch was heard there.
                var forWatch = false
                val unread = thread.count { item ->
                    if (item.fromUser) forWatch = item.origin == Senders.WATCH
                    !item.fromUser && !forWatch && !item.id.startsWith("part:") && item.ts > seen
                }
                val state = when {
                    c.id == Hub.DEMO -> WidgetCard.State.SETUP
                    playing == c.id -> WidgetCard.State.TALKING
                    c.id in busy -> WidgetCard.State.THINKING
                    unread > 0 -> WidgetCard.State.NEW
                    else -> WidgetCard.State.IDLE
                }
                WidgetCard(c, state, last?.text?.replace(Regex("\\s+"), " ")?.trim()?.take(400)?.ifEmpty { null }, unread)
            }
            // Stable: AIs you haven't talked to keep their usual order, after the others.
            return WidgetDeck(cards.sortedByDescending { threads[it.contact.id]?.last()?.ts ?: 0 })
        }
    }
}

/** Home screen widget: swipe through your AIs, tap one to open [TalkActivity]. */
open class AiWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.draw(context, ids.toSet())

    override fun onDeleted(context: Context, ids: IntArray) = Widgets.forget(ids)
}

/** The same widget on the Galaxy Z Flip's cover screen. */
class AiCoverWidget : AiWidget()

/** Keeps the widgets in step with the [Hub] for as long as the app's process runs. */
internal object Widgets {
    /** Samsung's number for the cover screen; the main screen is 0. */
    private const val COVER_DISPLAY = 1

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val drawn = HashMap<Int, WidgetDeck>()

    /** What you have looked at. The main app shows everybody, the talk screen only one AI. */
    private data class Seen(val app: Boolean = false, val contact: String? = null, val allAt: Long = System.currentTimeMillis(), val at: Map<String, Long> = emptyMap()) {
        fun of(id: String): Long = if (app || contact == id) Long.MAX_VALUE else maxOf(allAt, at[id] ?: 0)
    }
    private val seen = MutableStateFlow(Seen())

    fun start(app: Application, hub: Hub) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { if (activity is MainActivity) seen.update { it.copy(app = true) } }
            override fun onActivityPaused(activity: Activity) { if (activity is MainActivity) seen.update { it.copy(app = false, allAt = System.currentTimeMillis()) } }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        scope.launch {
            merge(hub.items, hub.busy, hub.tts.playing, hub.connections, hub.agents, hub.relay.state, seen).conflate().collect {
                // Drawing goes through Android's widget service. If that fails, a widget is stale; the app must not stop for it.
                try {
                    draw(app)
                } catch (e: Exception) {
                    Log.w("OpenComsWidget", "couldn't draw the widgets", e)
                }
                // A reply grows many times a second; the widget only needs to keep up roughly.
                delay(250)
            }
        }
    }

    /** The talk screen shows this AI now; null = it went away. */
    fun looking(contact: String?) = seen.update {
        val left = it.contact
        it.copy(contact = contact, at = if (left != null) it.at + (left to System.currentTimeMillis()) else it.at)
    }

    /** Draws the widgets that changed. [force]: these ones anyway, because Android asked for them. */
    @Synchronized
    fun draw(context: Context, force: Set<Int> = emptySet()) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val hub = OpenComsApp.instance.hub
        val deck by lazy { WidgetDeck.of(hub.contacts(), hub.items.value, hub.busy.value, hub.tts.playing.value?.agent, seen.value::of) }
        for ((type, cover) in listOf(AiWidget::class.java to false, AiCoverWidget::class.java to true)) {
            for (id in manager.getAppWidgetIds(ComponentName(context, type))) {
                val before = drawn[id]
                if (id !in force && before == deck) continue
                val views = deckViews(context, id, deck, cover)
                // Something new came in: back to the first card. Otherwise it stays where you swiped to.
                if (before?.top != deck.top) views.setDisplayedChild(R.id.widget_cards, 0)
                manager.updateAppWidget(id, views)
                drawn[id] = deck
            }
        }
    }

    @Synchronized
    fun forget(ids: IntArray) = ids.forEach { drawn.remove(it) }

    fun deckViews(context: Context, id: Int, deck: WidgetDeck, cover: Boolean): RemoteViews {
        val items = RemoteViewsCompat.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(3)
        if (deck.inbox.isNotEmpty()) items.addItem(0, inboxViews(context, deck.inbox, cover))
        for (card in deck.cards) items.addItem(card.contact.id.hashCode().toLong() or (1L shl 40), cardViews(context, card, cover))
        return RemoteViews(context.packageName, if (cover) R.layout.widget_deck_cover else R.layout.widget_deck).apply {
            setPendingIntentTemplate(R.id.widget_cards, open(context, id, cover))
            RemoteViewsCompat.setRemoteAdapter(context, this, id, R.id.widget_cards, items.build())
        }
    }

    fun cardViews(context: Context, card: WidgetCard, cover: Boolean): RemoteViews {
        val brand = Brands.of(card.contact.kind, card.contact.name)
        val accent = brand.accent.toInt()
        // An answer steps aside for the big logo while the next one is on its way.
        val reply = card.reply?.takeIf { card.state != WidgetCard.State.THINKING }
        // The logo and its ring say it all. The words are for screen readers, except when there is something to set up.
        val line = when (card.state) {
            WidgetCard.State.IDLE -> if (reply == null) context.getString(R.string.widget_idle) else ""
            WidgetCard.State.THINKING -> context.getString(R.string.widget_thinking)
            WidgetCard.State.TALKING -> context.getString(R.string.widget_talking)
            WidgetCard.State.NEW -> context.getString(R.string.widget_new)
            WidgetCard.State.SETUP -> context.getString(R.string.widget_setup)
        }
        return RemoteViews(context.packageName, if (reply == null) R.layout.widget_card_logo else R.layout.widget_card_reply).apply {
            logo(R.id.widget_logo, brand)
            text(R.id.widget_name, brand.name, if (cover) 20f else 14f)
            if (reply == null) {
                text(R.id.widget_line, line, if (cover) 15f else 12f)
                setViewVisibility(R.id.widget_line, if (card.state == WidgetCard.State.SETUP) View.VISIBLE else View.GONE)
            }
            val solid = card.state == WidgetCard.State.TALKING || card.state == WidgetCard.State.NEW
            setViewVisibility(R.id.widget_moving, if (card.state == WidgetCard.State.THINKING) View.VISIBLE else View.INVISIBLE)
            setViewVisibility(R.id.widget_ring, if (solid) View.VISIBLE else View.INVISIBLE)
            setInt(R.id.widget_ring, "setColorFilter", accent)
            if (Build.VERSION.SDK_INT >= 31) setColorStateList(R.id.widget_moving, "setIndeterminateTintList", ColorStateList.valueOf(accent))
            if (reply != null) {
                text(R.id.widget_text, reply, if (cover) 19f else 13f)
                setInt(R.id.widget_text, "setMaxLines", if (cover) 6 else 5)
            }
            setContentDescription(R.id.widget_card, listOfNotNull(brand.name, line.ifEmpty { null }, reply).joinToString(". "))
            setOnClickFillInIntent(R.id.widget_card, talkTo(card))
        }
    }

    fun inboxViews(context: Context, inbox: List<WidgetCard>, cover: Boolean): RemoteViews =
        RemoteViews(context.packageName, R.layout.widget_card_inbox).apply {
            val n = inbox.sumOf { it.unread }
            text(R.id.widget_name, context.resources.getQuantityString(R.plurals.widget_inbox, n, n), if (cover) 17f else 13f)
            val rows = listOf(
                listOf(R.id.widget_row1, R.id.widget_logo1, R.id.widget_name1, R.id.widget_text1),
                listOf(R.id.widget_row2, R.id.widget_logo2, R.id.widget_name2, R.id.widget_text2),
                listOf(R.id.widget_row3, R.id.widget_logo3, R.id.widget_name3, R.id.widget_text3),
            )
            for (i in rows.indices) {
                val (row, logo, name, text) = rows[i]
                val card = inbox.getOrNull(i)?.takeIf { cover || i < 2 } // the home screen has room for two
                setViewVisibility(row, if (card == null) View.GONE else View.VISIBLE)
                if (card == null) continue
                val brand = Brands.of(card.contact.kind, card.contact.name)
                logo(logo, brand)
                text(name, if (card.unread > 1) "${brand.name} (${card.unread})" else brand.name, if (cover) 17f else 13f)
                text(text, card.reply.orEmpty(), if (cover) 15f else 12f)
                setOnClickFillInIntent(row, talkTo(card))
            }
            // Between the rows a tap opens the newest.
            setOnClickFillInIntent(R.id.widget_card, talkTo(inbox.first()))
        }

    private fun RemoteViews.text(id: Int, text: String, size: Float) {
        setTextViewText(id, text)
        setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, size)
    }

    private fun RemoteViews.logo(id: Int, brand: AiBrand) {
        val logo = brand.mark?.let { logoRes(it.id) }
        if (logo != null) setImageViewResource(id, logo) else setImageViewBitmap(id, monogram(brand))
    }

    /** The part of the tap that differs per card; [open] is the rest. */
    private fun talkTo(card: WidgetCard) = Intent().putExtra(TalkActivity.EXTRA_CONTACT, card.contact.id)
        .putExtra(TalkActivity.EXTRA_SHOW_REPLY, card.reply != null)

    private fun open(context: Context, id: Int, cover: Boolean): PendingIntent {
        val intent = Intent(context, TalkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).setData(Uri.parse("opencoms-widget://$id/talk"))
        val options = if (cover) ActivityOptions.makeBasic().setLaunchDisplayId(COVER_DISPLAY).toBundle() else null
        // Mutable, because the tapped card fills in which AI it is.
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable, options)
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
