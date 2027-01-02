package dev.opencoms.wear

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.data.SmallImage
import androidx.wear.watchface.complications.data.SmallImageComplicationData
import androidx.wear.watchface.complications.data.SmallImageType
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.logoRes

private fun words(text: String): ComplicationText = PlainComplicationText.Builder(text).build()

private fun mic(context: Context) = MonochromaticImage.Builder(Icon.createWithResource(context, R.drawable.ic_mic)).build()

/** Apart from each other by [name], so that the two on one watch face don't share a tap. */
private fun open(context: Context, name: String, change: Intent.() -> Unit = {}): PendingIntent = PendingIntent.getActivity(
    context, 0, Intent(context, WatchActivity::class.java).setData(Uri.parse("opencoms-face://$name")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply(change),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
)

/** On the watch face: the AI you talked to last. One tap to talk. */
class TalkComplication : SuspendingComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest) =
        data(this, request.complicationType, WatchApp.instance.hub.glance().main)

    override fun getPreviewData(type: ComplicationType) = data(this, type, Contact("pc:claude", "Claude", "claude"))

    companion object {
        internal fun data(context: Context, type: ComplicationType, contact: Contact): ComplicationData? {
            val says = words(if (contact.isNobody) "Set up OpenComs" else "Talk to ${contact.name}")
            val tap = open(context, "talk") { putExtra(WatchActivity.EXTRA_AGENT, contact.id) }
            val logo = Brands.markFor(contact.kind)?.let { logoRes(it.id) }
            return when (type) {
                // A photo keeps its colours, as the makers of the logos want it.
                ComplicationType.SMALL_IMAGE -> SmallImageComplicationData.Builder(
                    SmallImage.Builder(Icon.createWithResource(context, logo ?: R.mipmap.ic_launcher), SmallImageType.PHOTO).build(), says,
                ).setTapAction(tap).build()
                ComplicationType.MONOCHROMATIC_IMAGE -> MonochromaticImageComplicationData.Builder(mic(context), says).setTapAction(tap).build()
                ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(words(if (contact.isNobody) "Set up" else contact.name.take(SHORT)), says).setMonochromaticImage(mic(context)).setTapAction(tap).build()
                else -> null
            }
        }

        /** What fits, by Wear OS' own rules. */
        private const val SHORT = 7
    }
}

/** On the watch face: how many messages and requests wait. */
class WaitingComplication : SuspendingComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest) =
        data(this, request.complicationType, WatchApp.instance.hub.glance())

    override fun getPreviewData(type: ComplicationType) = data(this, type, 2, "Claude", "The flights are booked.") { open(this, "waiting") }

    companion object {
        internal fun data(context: Context, type: ComplicationType, glance: Glance): ComplicationData? {
            val ask = glance.ask
            val message = glance.message
            return when {
                ask != null -> data(context, type, glance.waiting, ask.agentName, "Needs your OK") { open(context, "waiting") { putExtra(WatchActivity.EXTRA_ASK, ask.id) } }
                message != null -> data(context, type, glance.waiting, message.first.name, message.second.body.summary) { open(context, "waiting") }
                else -> data(context, type, 0, "OpenComs", if (glance.main.isNobody) "Tap to set up" else "Nothing new") { open(context, "waiting") }
            }
        }

        private fun data(context: Context, type: ComplicationType, count: Int, who: String, what: String, tap: () -> PendingIntent): ComplicationData? = when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(words("$count"), words(if (count == 1) "1 waits for you" else "$count wait for you"))
                .setMonochromaticImage(mark(context)).setTapAction(tap()).build()
            ComplicationType.LONG_TEXT -> LongTextComplicationData.Builder(words(what), words("$who. $what")).setTitle(words(who)).setMonochromaticImage(mark(context)).setTapAction(tap()).build()
            else -> null
        }

        private fun mark(context: Context) = MonochromaticImage.Builder(Icon.createWithResource(context, R.drawable.ic_notification)).build()
    }
}
