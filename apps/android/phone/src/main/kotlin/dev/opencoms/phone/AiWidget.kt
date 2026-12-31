package dev.opencoms.phone

import android.app.ActivityOptions
import android.app.Application
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.drawable.toBitmap
import androidx.core.widget.RemoteViewsCompat
import dev.opencoms.protocol.AiBrand
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.Log
import dev.opencoms.ui.faceRes
import dev.opencoms.ui.logoRes
import dev.opencoms.ui.tagColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/** One AI in a widget. [text] = the message to show: its news, else its latest answer, unless you wrote something after it. */
internal data class WidgetCard(val contact: Hub.Contact, val state: State, val text: String? = null, val at: Long? = null, val isReply: Boolean = false) {
    /** OFF: the computer it runs on doesn't answer. */
    enum class State { IDLE, THINKING, TALKING, NEW, SETUP, OFF }

    val brand: AiBrand get() = Brands.of(contact.kind, contact.name)
}

/** Something an AI wants to do that needs an OK. [kind] = the AI's brand. */
internal data class WidgetAsk(val request: Approval, val kind: String?, val sending: Boolean)

/** Everything the widgets show. Pure, so the rules can be tested. */
internal data class WidgetDeck(val cards: List<WidgetCard>, val ask: WidgetAsk? = null) {
    /** What is on top. When this changes, the list goes back to its start. */
    val top: String get() = latest.first().let { "${it.contact.id}:${it.at}" }

    /** News first, then who spoke last. AIs you haven't talked to keep their usual order, after the others. */
    val latest: List<WidgetCard> get() = cards.sortedWith(compareByDescending<WidgetCard> { it.state == WidgetCard.State.NEW }.thenByDescending { it.at ?: 0L })

    /** The same places every day, so a finger finds them. An AI that works behind another one comes last. */
    val row: List<WidgetCard> get() = cards.sortedBy { it.contact.helper }

    companion object {
        /** [items] and [unread] are the saved ones, from [Inbox.chats] and [Inbox.unread]. [off]: the computer doesn't answer. */
        fun of(
            contacts: List<Hub.Contact>, items: List<ChatItem>, busy: Set<String>, playing: String?, unread: Set<String>,
            asks: List<Approval> = emptyList(), sending: Set<String> = emptySet(), off: Boolean = false, now: Long = System.currentTimeMillis(),
        ): WidgetDeck {
            val threads = items.groupBy { it.agent }
            val cards = contacts.map { c ->
                val thread = threads[c.id].orEmpty()
                // While an answer is still being written it only counts as thinking (or talking).
                val last = thread.lastOrNull()?.takeIf { !it.fromUser && !it.isPart }
                val new = thread.lastOrNull { it.id in unread }
                val state = when {
                    c.id == Hub.DEMO -> WidgetCard.State.SETUP
                    playing == c.id -> WidgetCard.State.TALKING
                    c.id in busy -> WidgetCard.State.THINKING
                    new != null -> WidgetCard.State.NEW
                    off && c.id.startsWith(Hub.PC) && !Hub.isConnector(c.id.removePrefix(Hub.PC)) -> WidgetCard.State.OFF
                    else -> WidgetCard.State.IDLE
                }
                WidgetCard(c, state, (new ?: last)?.let(::short), (new ?: last ?: thread.lastOrNull())?.ts, isReply = last != null && (new == null || new == last))
            }
            val ask = asks.filter { it.isOpen && it.expiresAt > now }.minByOrNull { it.expiresAt }?.let { a ->
                WidgetAsk(a, contacts.firstOrNull { it.id == Hub.PC + a.agent }?.kind ?: a.agent, a.id in sending)
            }
            return WidgetDeck(cards, ask)
        }

        /** The words that are said: the text itself can hold markdown, or be empty next to a picture. */
        private fun short(item: ChatItem) = (item.reply?.let { it.spoken.ifBlank { it.summary } } ?: item.text).replace(Regex("\\s+"), " ").trim().take(400).ifEmpty { null }
    }
}

/** How much room a widget has, in dp. [scale] = the person's letter size. */
internal data class Room(val width: Int, val height: Int, val scale: Float = 1f) {
    val narrow: Boolean get() = width < 220

    /** Lines of [sp] letters that fit in what [taken] dp leave free. */
    fun lines(sp: Float, taken: Int): Int = ((height - taken) / (sp * scale * 1.36f)).toInt().coerceAtLeast(1)

    /** Can [text] be read here to its last letter? Counts wide letters, so that it's rather "no" than "yes". */
    fun holds(text: String, sp: Float, taken: Int): Boolean {
        val perLine = ((width - 40) / (sp * scale * 0.62f)).toInt().coerceAtLeast(1)
        return text.lines().sumOf { (it.length + perLine - 1) / perLine.coerceAtLeast(1) } <= ((height - taken) / (sp * scale * 1.36f)).toInt()
    }
}

/** What needs to be read before someone says yes: to whom, what for, and the thing itself. */
internal fun wordsToAllow(a: Approval): String =
    listOfNotNull(a.title, recipients(a)?.let { "To $it" }, a.summary.takeIf { a.text?.contains(it) == false }, a.text ?: a.summary).distinct().joinToString("\n")

/** Home screen: the latest message, or what needs your OK. */
open class AiWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.draw(context, ids.toSet())

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle?) = Widgets.draw(context, setOf(id))

    override fun onDeleted(context: Context, ids: IntArray) = Widgets.forget(context, ids)
}

/** The same on the Galaxy Z Flip's cover screen, with a few logos next to the cameras. */
class AiCoverWidget : AiWidget()

/** Your AIs side by side. One tap to talk. */
class AgentsWidget : AiWidget()

/** One AI's logo, as big as the widget. [OneWidgetActivity] asks which. */
class OneWidget : AiWidget()

/**
 * While a widget says that the computer doesn't answer, looks every half hour if that is still so. Without it, the words
 * would stay there until the app is opened. Starting the app's process already draws the widgets anew.
 */
class WidgetJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            OpenComsApp.instance.hub.computer.checkAway()
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    companion object {
        private const val ID = 43
        private const val EVERY_MS = 30 * 60_000L
        private val scope = CoroutineScope(Dispatchers.IO)

        fun plan(context: Context, on: Boolean) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if ((jobs.getPendingJob(ID) != null) == on) return
            if (!on) return jobs.cancel(ID)
            val job = JobInfo.Builder(ID, ComponentName(context, WidgetJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(EVERY_MS).build()
            runCatching { jobs.schedule(job) }.onFailure { Log.w("OpenComsWidget", "can't plan to look for the computer", it) }
        }
    }
}

/** Keeps the widgets in step with the [Hub] for as long as the app's process runs. */
internal object Widgets {
    /** Samsung's number for the cover screen; the main screen is 0. */
    private const val COVER_DISPLAY = 1
    /** News, in the apps' own blue. */
    private const val NEWS = 0xFF7DD3FC.toInt()
    /** What a card needs around its text, and a request with its buttons. */
    private const val CARD_REST = 80
    private const val ASK_REST = 126
    private const val CARD_MIN = 150

    enum class Type(val provider: Class<out AiWidget>, val width: Int, val height: Int) {
        LATEST(AiWidget::class.java, 320, 150),
        COVER(AiCoverWidget::class.java, 352, 339),
        AGENTS(AgentsWidget::class.java, 320, 74),
        ONE(OneWidget::class.java, 150, 150),
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val drawn = HashMap<Int, WidgetDeck>()

    fun start(app: Application, hub: Hub) {
        scope.launch {
            merge(
                hub.inbox.chats, hub.busy, hub.tts.playing, hub.connections, hub.agents, hub.relay.state, hub.inbox.unread,
                hub.approvals.state, hub.approvals.sending, hub.computer.away, hub.agentOrder.vendors,
            ).conflate().collect {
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

    /** Draws the widgets that changed. [force]: these ones anyway, because Android asked for them. */
    @Synchronized
    fun draw(context: Context, force: Set<Int> = emptySet()) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val hub = OpenComsApp.instance.hub
        val deck by lazy {
            WidgetDeck.of(
                hub.contacts(), hub.inbox.chats.value, hub.busy.value, hub.tts.playing.value?.agent, hub.inbox.unread.value,
                hub.approvals.state.value?.open.orEmpty(), hub.approvals.sending.value.keys, hub.computer.away.value,
            )
        }
        for (type in Type.entries) {
            for (id in manager.getAppWidgetIds(ComponentName(context, type.provider))) {
                val before = drawn[id]
                if (id !in force && before == deck) continue
                val views = views(context, type, id, deck, room(context, type, manager.getAppWidgetOptions(id)))
                // Something new came in: back to the first card. Otherwise it stays where you scrolled to.
                if (before?.top != deck.top && (type == Type.LATEST || type == Type.COVER)) views.setScrollPosition(R.id.widget_cards, 0)
                manager.updateAppWidget(id, views)
                drawn[id] = deck
            }
        }
        WidgetJob.plan(context, drawn.values.any { d -> d.cards.any { it.state == WidgetCard.State.OFF } })
    }

    /** Android gives the size upright and lying down. Phones hold still upright, so that one counts. */
    private fun room(context: Context, type: Type, options: Bundle?): Room {
        fun of(key: String, usual: Int) = options?.getInt(key)?.takeIf { it > 0 } ?: usual
        return Room(of(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, type.width), of(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, type.height), context.resources.configuration.fontScale)
    }

    fun views(context: Context, type: Type, id: Int, deck: WidgetDeck, room: Room): RemoteViews = when (type) {
        Type.LATEST -> latestViews(context, id, deck, room, cover = false)
        Type.COVER -> latestViews(context, id, deck, room, cover = true)
        Type.AGENTS -> agentsViews(context, id, deck, room)
        Type.ONE -> oneViews(context, id, deck.cards.firstOrNull { it.contact.id == chosen(context, id) } ?: deck.row.first(), room)
    }

    private fun prefs(context: Context) = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)

    /** The AI a [OneWidget] is for. */
    fun chosen(context: Context, id: Int): String? = prefs(context).getString("$id", null)

    fun choose(context: Context, id: Int, contact: String) {
        prefs(context).edit().putString("$id", contact).apply()
        draw(context, setOf(id))
    }

    @Synchronized
    fun forget(context: Context, ids: IntArray) {
        val saved = prefs(context).edit()
        ids.forEach {
            drawn.remove(it)
            saved.remove("$it")
        }
        saved.apply()
    }

    private fun latestViews(context: Context, id: Int, deck: WidgetDeck, room: Room, cover: Boolean): RemoteViews {
        // The strip with the cameras, and the edge.
        val inner = if (cover) room.copy(width = room.width - 12, height = room.height - 72) else room
        val views = RemoteViews(context.packageName, if (cover) R.layout.widget_latest_cover else R.layout.widget_latest)
        views.setViewVisibility(R.id.widget_cards, if (deck.ask == null) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.widget_ask_place, if (deck.ask == null) View.GONE else View.VISIBLE)
        views.removeAllViews(R.id.widget_ask_place)
        deck.ask?.let { views.addView(R.id.widget_ask_place, askViews(context, it, inner, cover)) }
        val items = RemoteViewsCompat.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
        // A tall widget shows several. Otherwise each card fills it, and the next one is a swipe away.
        val each = if (!cover && inner.height >= 2 * CARD_MIN) inner.copy(height = CARD_MIN) else inner
        for (card in deck.latest) items.addItem(card.contact.id.hashCode().toLong(), cardViews(context, card, each, cover))
        views.setPendingIntentTemplate(R.id.widget_cards, talkTemplate(context, id, cover))
        RemoteViewsCompat.setRemoteAdapter(context, views, id, R.id.widget_cards, items.build())
        if (cover) {
            views.removeAllViews(R.id.widget_row)
            deck.row.take(3).forEach { views.addView(R.id.widget_row, logoViews(context, id, it, cover = true)) }
        }
        return views
    }

    fun cardViews(context: Context, card: WidgetCard, room: Room, cover: Boolean): RemoteViews {
        val look = card.brand.look
        val sp = if (cover) 20f else if (room.narrow) 14f else 16f
        return RemoteViews(context.packageName, R.layout.widget_card).apply {
            // Older Android keeps the layout's own height, which suits the usual size.
            if (Build.VERSION.SDK_INT >= 31) setViewLayoutHeight(R.id.widget_body, room.height.toFloat(), TypedValue.COMPLEX_UNIT_DIP)
            tint(R.id.widget_back, look.back)
            badge(context, card, look.accent)
            text(R.id.widget_name, card.brand.name, if (cover) 17f else 15f, look.ink)
            val time = card.at.takeIf { card.text != null && !room.narrow }?.let { clock(context, it) }.orEmpty()
            text(R.id.widget_time, time, 13f, look.muted)
            setViewVisibility(R.id.widget_talk, if (room.narrow) View.GONE else View.VISIBLE)
            tint(R.id.widget_talk_back, look.accent)
            tint(R.id.widget_mic, look.onAccent)
            val doing = doing(context, card)
            // An answer steps aside while the next one is on its way.
            val message = card.text?.takeIf { card.state != WidgetCard.State.THINKING }
            text(R.id.widget_text, message ?: doing, sp, if (message == null) look.muted else look.ink)
            setInt(R.id.widget_text, "setMaxLines", room.lines(sp, CARD_REST))
            setContentDescription(R.id.widget_card, listOfNotNull(card.brand.name, doing.takeIf { message == null || card.state == WidgetCard.State.NEW }, message, time.ifEmpty { null }).joinToString(". "))
            setOnClickFillInIntent(R.id.widget_card, talkTo(card))
        }
    }

    /** Yes or no right here, but only to something that can be read here whole. */
    fun askViews(context: Context, ask: WidgetAsk, room: Room, cover: Boolean): RemoteViews {
        val a = ask.request
        val brand = Brands.of(ask.kind, a.agentName)
        val look = brand.look
        val words = wordsToAllow(a)
        val sp = if (cover) 18f else if (room.narrow) 14f else 16f
        val whole = a.canAllow && fitsOnCard(a) && !room.narrow && room.holds(words, sp, ASK_REST)
        return RemoteViews(context.packageName, R.layout.widget_ask).apply {
            tint(R.id.widget_back, look.back)
            logo(context, R.id.widget_logo, brand)
            // Little room: the logo already says who.
            val who = context.getString(R.string.widget_needs_ok, a.agentName)
            setContentDescription(R.id.widget_name, who)
            text(R.id.widget_name, if (room.narrow) context.getString(R.string.widget_needs_ok_short) else who, if (cover) 17f else 15f, look.ink)
            text(R.id.widget_text, words, sp, look.ink)
            setInt(R.id.widget_text, "setMaxLines", room.lines(sp, ASK_REST))
            tint(R.id.widget_deny_back, look.ink)
            setInt(R.id.widget_deny_back, "setImageAlpha", 34)
            setTextColor(R.id.widget_deny_text, look.ink.toInt())
            for ((back, label) in listOf(R.id.widget_allow_back to R.id.widget_allow_text, R.id.widget_read_back to R.id.widget_read_text)) {
                tint(back, look.accent)
                setTextColor(label, look.onAccent.toInt())
            }
            setTextColor(R.id.widget_sending, look.muted.toInt())
            show(R.id.widget_deny, whole && !ask.sending)
            show(R.id.widget_allow, whole && !ask.sending)
            show(R.id.widget_read, !whole && !ask.sending)
            show(R.id.widget_sending, ask.sending)
            val read = PendingIntent.getActivity(context, 0, Notifier.openAsk(context, a.id).setData(link("read", a.id)), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            setOnClickPendingIntent(R.id.widget_ask, read)
            setOnClickPendingIntent(R.id.widget_read, read)
            setOnClickPendingIntent(R.id.widget_deny, WidgetAnswer.intent(context, a, allow = false))
            setOnClickPendingIntent(R.id.widget_allow, WidgetAnswer.intent(context, a, allow = true))
        }
    }

    private fun agentsViews(context: Context, id: Int, deck: WidgetDeck, room: Room): RemoteViews {
        val perRow = ((room.width - 12) / 62).coerceAtLeast(1)
        val rows = ((room.height - 12) / 62).coerceAtLeast(1)
        val shown = deck.row.take(perRow * rows)
        return RemoteViews(context.packageName, R.layout.widget_agents).apply {
            tint(R.id.widget_back, 0xFF11151C)
            removeAllViews(R.id.widget_rows)
            // Two even rows look better than a full one and a rest.
            val used = ((shown.size + perRow - 1) / perRow).coerceAtLeast(1)
            for (line in shown.chunked((shown.size + used - 1) / used)) {
                val row = RemoteViews(context.packageName, R.layout.widget_agents_row)
                line.forEach { row.addView(R.id.widget_row, logoViews(context, id, it, cover = false)) }
                addView(R.id.widget_rows, row)
            }
        }
    }

    private fun logoViews(context: Context, id: Int, card: WidgetCard, cover: Boolean) = RemoteViews(context.packageName, R.layout.widget_agent).apply {
        badge(context, card, NEWS.toLong())
        setContentDescription(R.id.widget_card, "${card.brand.name}. ${doing(context, card)}")
        setOnClickPendingIntent(R.id.widget_card, talk(context, id, card, cover))
    }

    fun oneViews(context: Context, id: Int, card: WidgetCard, room: Room) = RemoteViews(context.packageName, R.layout.widget_one).apply {
        val brand = card.brand
        val look = brand.look
        val face = brand.mark?.let { faceRes(it.id) }
        tint(R.id.widget_back, look.back)
        if (face != null) setImageViewResource(R.id.widget_face, face) else logo(context, R.id.widget_face, brand)
        val pad = if (face == null) (room.width * 0.16f * context.resources.displayMetrics.density).toInt() else 0
        setViewPadding(R.id.widget_face, pad, pad / 2, pad, pad * 3 / 2)
        setInt(R.id.widget_face, "setImageAlpha", if (card.state == WidgetCard.State.OFF) FADED else 255)
        // In a small square the logo is enough.
        show(R.id.widget_name, room.width >= 100 && room.height >= 100)
        show(R.id.widget_mic, room.width >= 100 && room.height >= 100)
        text(R.id.widget_name, brand.name, 14f, look.ink)
        tint(R.id.widget_mic, look.accent)
        tint(R.id.widget_dot, look.accent)
        show(R.id.widget_dot, card.state == WidgetCard.State.NEW)
        setContentDescription(android.R.id.background, "${brand.name}. ${doing(context, card)}")
        setOnClickPendingIntent(android.R.id.background, talk(context, id, card, cover = false))
    }

    private const val FADED = 90

    private fun doing(context: Context, card: WidgetCard) = context.getString(
        when (card.state) {
            WidgetCard.State.IDLE -> R.string.widget_idle
            WidgetCard.State.THINKING -> R.string.widget_thinking
            WidgetCard.State.TALKING -> R.string.widget_talking
            WidgetCard.State.NEW -> R.string.widget_new
            WidgetCard.State.SETUP -> R.string.widget_setup
            WidgetCard.State.OFF -> R.string.widget_off
        },
    )

    /** The time of day, or the day once that is over. "2 min ago" would be wrong soon: widgets stand still while the app sleeps. */
    private fun clock(context: Context, at: Long): String =
        DateUtils.formatDateTime(context, at, if (DateUtils.isToday(at)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL or DateUtils.FORMAT_NO_YEAR)

    /** The logo with what the AI is doing: a turning ring, a dot for news, faded when it's out of reach. */
    private fun RemoteViews.badge(context: Context, card: WidgetCard, dot: Long) {
        logo(context, R.id.widget_logo, card.brand)
        setInt(R.id.widget_logo, "setImageAlpha", if (card.state == WidgetCard.State.OFF) FADED else 255)
        show(R.id.widget_moving, card.state == WidgetCard.State.THINKING || card.state == WidgetCard.State.TALKING)
        if (Build.VERSION.SDK_INT >= 31) setColorStateList(R.id.widget_moving, "setIndeterminateTintList", android.content.res.ColorStateList.valueOf(dot.toInt()))
        show(R.id.widget_dot, card.state == WidgetCard.State.NEW)
        tint(R.id.widget_dot, dot)
    }

    private fun RemoteViews.tint(id: Int, color: Long) = setInt(id, "setColorFilter", color.toInt())

    private fun RemoteViews.show(id: Int, on: Boolean) = setViewVisibility(id, if (on) View.VISIBLE else View.GONE)

    private fun RemoteViews.text(id: Int, text: String, size: Float, color: Long) {
        setTextViewText(id, text)
        setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(id, color.toInt())
    }

    private fun RemoteViews.logo(context: Context, id: Int, brand: AiBrand) {
        val logo = brand.mark?.let { logoRes(it.id) }
        when {
            logo == null -> setImageViewBitmap(id, monogram(brand))
            brand.shownTag == null -> setImageViewResource(id, logo)
            else -> setImageViewBitmap(id, tagged(context, brand, logo))
        }
    }

    /** The AI's logo as a picture, for notifications. */
    fun logoBitmap(context: Context, brand: AiBrand): Bitmap {
        val logo = brand.mark?.let { logoRes(it.id) } ?: return monogram(brand)
        return if (brand.shownTag == null) context.getDrawable(logo)?.toBitmap(192, 192) ?: monogram(brand) else tagged(context, brand, logo)
    }

    /** The logo with the same tag as in [dev.opencoms.ui.NameTag], which widgets can't draw. */
    private fun tagged(context: Context, brand: AiBrand, logo: Int): Bitmap {
        val size = 192
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        context.getDrawable(logo)?.apply { setBounds(10, 0, size - 10, size - 20) }?.draw(canvas)
        val (back, ink) = tagColors(brand)
        val tag = brand.shownTag.orEmpty()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 28f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
        val half = paint.measureText(tag) / 2 + 14
        paint.color = back.toArgb()
        canvas.drawRoundRect(size / 2f - half, size - 38f, size / 2f + half, size - 2f, 18f, 18f, paint)
        paint.color = ink.toArgb()
        canvas.drawText(tag, size / 2f, size - 20f - (paint.ascent() + paint.descent()) / 2, paint)
        return bitmap
    }

    private fun link(what: String, id: String): Uri = Uri.Builder().scheme("opencoms-widget").authority(what).appendPath(id).build()

    /** The part of a tap that differs per card; [talkTemplate] is the rest. */
    private fun talkTo(card: WidgetCard) = Intent().putExtra(TalkActivity.EXTRA_CONTACT, card.contact.id)
        .putExtra(TalkActivity.EXTRA_SHOW_REPLY, card.isReply)

    private fun screen(cover: Boolean) = if (cover) ActivityOptions.makeBasic().setLaunchDisplayId(COVER_DISPLAY).toBundle() else null

    private fun talkIntent(context: Context, id: Int) = Intent(context, TalkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).setData(link("talk", "$id"))

    private fun talkTemplate(context: Context, id: Int, cover: Boolean): PendingIntent {
        // Mutable, because the tapped card fills in which AI it is.
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getActivity(context, id, talkIntent(context, id), PendingIntent.FLAG_UPDATE_CURRENT or mutable, screen(cover))
    }

    private fun talk(context: Context, id: Int, card: WidgetCard, cover: Boolean): PendingIntent {
        // News shows itself. Otherwise the logo waits for your words.
        val intent = talkIntent(context, id).putExtras(talkTo(card)).putExtra(TalkActivity.EXTRA_SHOW_REPLY, card.isReply && card.state == WidgetCard.State.NEW)
            .setData(link("talk", "$id").buildUpon().appendPath(card.contact.id).build())
        return PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE, screen(cover))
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
