package dev.opencoms.wear

import android.content.ComponentName
import android.content.Context
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.google.common.util.concurrent.ListenableFuture
import dev.opencoms.protocol.AiBrand
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.BrandMarks
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.Log
import dev.opencoms.ui.faceRes
import dev.opencoms.ui.logoRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** What tiles and the watch face show. Pure, so the rules can be tested. */
internal data class Glance(val contacts: List<Contact>, val messages: List<WaitingMessage>, val asks: List<Approval>, val recent: String?) {
    /** Whom the person talked to last, else the first in the list. */
    val main: Contact get() = contacts.firstOrNull { it.id == recent } ?: contacts.first()

    /** The one that runs out first. */
    val ask: Approval? get() = asks.minByOrNull { it.expiresAt }

    /** The newest from someone who can be opened here. */
    val message: Pair<Contact, WaitingMessage>? get() = messages.asReversed().firstNotNullOfOrNull { m -> contacts.firstOrNull { it.id == m.agent }?.let { it to m } }

    val waiting: Int get() = asks.size + messages.size

    fun hasNews(contact: Contact) = messages.any { it.agent == contact.id }
}

internal fun WatchHub.glance() = Glance(contacts.value, messages.value, approvals.value.open.filter { it.expiresAt > System.currentTimeMillis() }, recent.value)

/** Tells Wear OS when a tile or the watch face has something new to show. */
internal fun keepGlances(context: Context, scope: CoroutineScope, hub: WatchHub) {
    scope.launch {
        combine(hub.contacts, hub.messages, hub.approvals, hub.recent) { c, m, a, r -> Glance(c, m, a.open, r) }.distinctUntilChanged().conflate().collect {
            try {
                val tiles = TileService.getUpdater(context)
                for (tile in listOf(AgentsTile::class.java, LatestTile::class.java)) tiles.requestUpdate(tile)
                for (part in listOf(TalkComplication::class.java, WaitingComplication::class.java)) {
                    ComplicationDataSourceUpdateRequester.create(context, ComponentName(context, part)).requestUpdateAll()
                }
            } catch (e: Exception) {
                Log.w(WatchHub.TAG, "couldn't refresh the tiles", e)
            }
            delay(1_000)
        }
    }
}

abstract class GlanceTile : TileService() {
    internal abstract fun draw(glance: Glance, size: Float): LayoutElement

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> = now {
        val screen = requestParams.deviceConfiguration
        TileBuilders.Tile.Builder()
            .setResourcesVersion(TileArt.VERSION)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(draw(WatchApp.instance.hub.glance(), minOf(screen.screenWidthDp, screen.screenHeightDp).toFloat())))
            .build()
    }

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> = now { TileArt.resources() }

    private fun <T : Any> now(value: () -> T): ListenableFuture<T> = CallbackToFutureAdapter.getFuture { done ->
        try {
            done.set(value())
        } catch (e: Exception) {
            done.setException(e)
        }
        "tile"
    }
}

/** Your AIs. One tap to talk. */
class AgentsTile : GlanceTile() {
    override fun draw(glance: Glance, size: Float) = TileArt.agents(packageName, glance, size)
}

/** What needs your OK, else the latest message, else the AI you talked to last. */
class LatestTile : GlanceTile() {
    override fun draw(glance: Glance, size: Float) = TileArt.latest(packageName, glance, size)
}

internal object TileArt {
    /** Goes up when a picture changes: the watch keeps them. */
    const val VERSION = "2"
    private const val MIC = "mic"
    private const val OPENCOMS = "opencoms"
    private const val BLACK = 0xFF000000
    private const val NEWS = 0xFF7DD3FC
    const val MOST = 7

    fun resources(): ResourceBuilders.Resources = ResourceBuilders.Resources.Builder().setVersion(VERSION).apply {
        addIdToImageMapping(MIC, picture(R.drawable.ic_mic))
        addIdToImageMapping(OPENCOMS, picture(R.drawable.ic_notification))
        for (mark in BrandMarks.byBrand.values.distinct()) {
            logoRes(mark.id)?.let { addIdToImageMapping("logo_${mark.id}", picture(it)) }
            faceRes(mark.id)?.let { addIdToImageMapping("face_${mark.id}", picture(it)) }
        }
    }.build()

    private fun picture(res: Int) = ResourceBuilders.ImageResource.Builder()
        .setAndroidResourceByResId(ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(res).build()).build()

    /** How many logos go side by side in each row, so that they fit a round screen. */
    fun rows(count: Int): List<Int> = when (count.coerceAtMost(MOST)) {
        0 -> emptyList()
        1 -> listOf(1)
        2 -> listOf(2)
        3 -> listOf(1, 2)
        4 -> listOf(2, 2)
        5 -> listOf(2, 3)
        6 -> listOf(1, 3, 2)
        else -> listOf(2, 3, 2)
    }

    /** Nobody to talk to yet. The app says what is missing. */
    private fun setup(app: String, size: Float): LayoutElement {
        val column = LayoutElementBuilders.Column.Builder().setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(image(OPENCOMS, size * 0.3f, LOGO_YELLOW))
            .addContent(space(0f, size * 0.04f))
            .addContent(words("Set up OpenComs", 0xFFFFFFFF, size * 0.08f, bold = true))
        return screen(BLACK, press("setup", open(app, WatchActivity.EXTRA_AGENT to Contact.NOBODY.id)), "Set up OpenComs").addContent(column.build()).build()
    }

    fun agents(app: String, glance: Glance, size: Float): LayoutElement {
        if (glance.main.isNobody) return setup(app, size)
        val rows = rows(glance.contacts.size)
        // Three across or down share the round screen; fewer can be bigger. Never too small for a finger.
        val each = size * when {
            glance.contacts.size == 1 -> 0.62f
            rows.max() == 3 || rows.size == 3 -> 0.27f
            else -> 0.34f
        }
        val gap = size * 0.03f
        val column = LayoutElementBuilders.Column.Builder().setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
        var at = 0
        rows.forEachIndexed { i, n ->
            if (i > 0) column.addContent(space(0f, gap))
            val row = LayoutElementBuilders.Row.Builder()
            repeat(n) { j ->
                if (j > 0) row.addContent(space(gap, 0f))
                val contact = glance.contacts[at++]
                row.addContent(logo(app, contact, each, glance.hasNews(contact)))
            }
            column.addContent(row.build())
        }
        return screen(BLACK).addContent(column.build()).build()
    }

    fun latest(app: String, glance: Glance, size: Float): LayoutElement {
        glance.ask?.let { a ->
            val brand = Brands.of(glance.contacts.firstOrNull { it.id == "pc:${a.agent}" }?.kind ?: a.agent, a.agentName)
            return card(brand, "${a.agentName}\nneeds your OK", "Read it", size, press("ask", open(app, WatchActivity.EXTRA_ASK to a.id)))
        }
        glance.message?.let { (contact, m) ->
            // Opening it plays it, so the tile needn't hold more than the start.
            return card(Brands.of(contact.kind, contact.name), m.body.summary.ifBlank { m.body.spoken }, null, size, press(contact.id, open(app, WatchActivity.EXTRA_AGENT to contact.id, play = true)))
        }
        val contact = glance.main
        if (contact.isNobody) return setup(app, size)
        val brand = Brands.of(contact.kind, contact.name)
        val look = brand.look
        val face = brand.mark?.let { faceRes(it.id)?.let { _ -> "face_${it.id}" } }
        val whole = screen(look.back, press(contact.id, open(app, WatchActivity.EXTRA_AGENT to contact.id)), "Talk to ${brand.name}")
        // Smaller than on the start screen, so the words below never touch a logo's edge.
        val logo = LayoutElementBuilders.Box.Builder().setWidth(expand()).setHeight(dp(size * 0.73f))
            .addContent(if (face != null) image(face, size * 0.73f) else monogram(brand, size * 0.5f))
        val hint = LayoutElementBuilders.Column.Builder().setWidth(expand()).setHeight(expand()).setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(space(0f, size * 0.06f))
            .addContent(logo.build())
            .addContent(space(0f, size * 0.01f))
            .addContent(words("Tap to talk", look.accent, size * 0.062f, bold = true))
        return whole.addContent(hint.build()).build()
    }

    /** A card in the AI's own colours, over the whole screen. [button] = its words, null for the microphone. */
    private fun card(brand: AiBrand, text: String, button: String?, size: Float, press: ModifiersBuilders.Clickable): LayoutElement {
        val look = brand.look
        val inside = if (button == null) image(MIC, size * 0.11f, look.onAccent) else words(button, look.onAccent, size * 0.07f, bold = true)
        val column = LayoutElementBuilders.Column.Builder().setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(face(brand, size * 0.2f))
            .addContent(space(0f, size * 0.025f))
            .addContent(
                LayoutElementBuilders.Box.Builder().setWidth(dp(size * 0.76f)).setHeight(dp(size * 0.3f)).addContent(words(text, look.ink, size * 0.073f, lines = 3)).build(),
            )
            .addContent(space(0f, size * 0.035f))
            .addContent(
                LayoutElementBuilders.Box.Builder().setWidth(dp(size * 0.42f)).setHeight(dp(size * 0.19f))
                    .setModifiers(ModifiersBuilders.Modifiers.Builder().setBackground(round(look.accent, size * 0.095f)).build())
                    .addContent(inside).build(),
            )
        return screen(look.back, press, "${brand.name}. $text").addContent(column.build()).build()
    }

    private fun screen(color: Long, press: ModifiersBuilders.Clickable? = null, says: String? = null): LayoutElementBuilders.Box.Builder {
        val modifiers = ModifiersBuilders.Modifiers.Builder().setBackground(ModifiersBuilders.Background.Builder().setColor(argb(color.toInt())).build())
        press?.let(modifiers::setClickable)
        says?.let { modifiers.setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(it).build()) }
        return LayoutElementBuilders.Box.Builder().setWidth(expand()).setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(modifiers.build())
    }

    private fun logo(app: String, contact: Contact, size: Float, news: Boolean): LayoutElement {
        val brand = Brands.of(contact.kind, contact.name)
        val box = LayoutElementBuilders.Box.Builder().setWidth(dp(size)).setHeight(dp(size))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_END).setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_TOP)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder().setClickable(press(contact.id, open(app, WatchActivity.EXTRA_AGENT to contact.id, play = news)))
                    .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription("Talk to ${brand.name}" + if (news) ". New message" else "").build()).build(),
            )
            .addContent(face(brand, size))
        if (news) {
            // A black edge keeps it apart from the logo.
            val dot = LayoutElementBuilders.Box.Builder().setWidth(dp(size * 0.24f)).setHeight(dp(size * 0.24f)).setModifiers(ModifiersBuilders.Modifiers.Builder().setBackground(round(NEWS, size * 0.12f)).build()).build()
            box.addContent(
                LayoutElementBuilders.Box.Builder().setWidth(dp(size * 0.32f)).setHeight(dp(size * 0.32f))
                    .setModifiers(ModifiersBuilders.Modifiers.Builder().setBackground(round(BLACK, size * 0.16f)).build()).addContent(dot).build(),
            )
        }
        return box.build()
    }

    /** The logo on its disc, with its tag where two AIs share one, or the name's letters. */
    private fun face(brand: AiBrand, size: Float): LayoutElement {
        val mark = brand.mark?.takeIf { logoRes(it.id) != null } ?: return monogram(brand, size)
        val logo = image("logo_${mark.id}", size)
        val tag = brand.shownTag ?: return logo
        val name = LayoutElementBuilders.Box.Builder()
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder().setBackground(round(0xFFF2F4F7, size * 0.12f))
                    .setPadding(ModifiersBuilders.Padding.Builder().setStart(dp(size * 0.08f)).setEnd(dp(size * 0.08f)).build()).build(),
            )
            .addContent(words(tag, 0xFF15161A, size * 0.17f, bold = true)).build()
        return LayoutElementBuilders.Box.Builder().setWidth(dp(size)).setHeight(dp(size)).setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_BOTTOM).addContent(logo).addContent(name).build()
    }

    private fun monogram(brand: AiBrand, size: Float): LayoutElement = LayoutElementBuilders.Box.Builder().setWidth(dp(size)).setHeight(dp(size))
        .setModifiers(ModifiersBuilders.Modifiers.Builder().setBackground(round(brand.accent, size / 2)).build())
        .addContent(words(brand.badgeText, 0xFF15161A, size * if (brand.badgeText.length > 2) 0.27f else 0.4f, bold = true)).build()

    private fun image(id: String, size: Float, tint: Long? = null): LayoutElement = LayoutElementBuilders.Image.Builder().setResourceId(id).setWidth(dp(size)).setHeight(dp(size)).apply {
        tint?.let { setColorFilter(LayoutElementBuilders.ColorFilter.Builder().setTint(argb(it.toInt())).build()) }
    }.build()

    /** [size] in dp of the usual letter size. Larger letters, if the person set them, still go into the same lines. */
    private fun words(text: String, color: Long, size: Float, bold: Boolean = false, lines: Int = 1): LayoutElement = LayoutElementBuilders.Text.Builder().setText(text).setMaxLines(lines)
        .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE)
        .setFontStyle(
            LayoutElementBuilders.FontStyle.Builder().setSize(sp(size)).setColor(argb(color.toInt()))
                .setWeight(if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD else LayoutElementBuilders.FONT_WEIGHT_NORMAL).build(),
        ).build()

    private fun round(color: Long, radius: Float) = ModifiersBuilders.Background.Builder().setColor(argb(color.toInt()))
        .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(radius)).build()).build()

    private fun space(width: Float, height: Float): LayoutElement = LayoutElementBuilders.Spacer.Builder().setWidth(dp(width)).setHeight(dp(height)).build()

    private fun press(id: String, action: ActionBuilders.LaunchAction) = ModifiersBuilders.Clickable.Builder().setId(id).setOnClick(action).build()

    private fun open(app: String, target: Pair<String, String>, play: Boolean = false): ActionBuilders.LaunchAction {
        val activity = ActionBuilders.AndroidActivity.Builder().setPackageName(app).setClassName(WatchActivity::class.java.name)
            .addKeyToExtraMapping(target.first, ActionBuilders.AndroidStringExtra.Builder().setValue(target.second).build())
        if (play) activity.addKeyToExtraMapping(WatchActivity.EXTRA_PLAY, ActionBuilders.AndroidBooleanExtra.Builder().setValue(true).build())
        return ActionBuilders.LaunchAction.Builder().setAndroidActivity(activity.build()).build()
    }
}
