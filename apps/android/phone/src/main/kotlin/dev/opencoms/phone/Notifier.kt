package dev.opencoms.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.opencoms.protocol.AiBrand

/** Tells the person about something while the app isn't on screen. */
class Notifier(private val context: Context) {
    enum class Channel(val id: String, val label: String) {
        MESSAGES("messages.buzz", "Messages"),
        APPROVALS("approvals", "Needs your OK"),
        COMPUTER("computer", "Your computer"),
    }

    val allowed: Boolean
        get() = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Same [id] again replaces the earlier one. A tap runs [open]. [silent]: something else makes the noise. [watchToo]: the watch app doesn't know about it. [from]: whose logo it shows. */
    @SuppressLint("MissingPermission") // allowed
    fun notify(id: String, title: String, text: String, open: Intent, channel: Channel = Channel.MESSAGES, silent: Boolean = false, watchToo: Boolean = false, from: AiBrand? = null) {
        if (!allowed) return
        createChannel(channel)
        val tap = PendingIntent.getActivity(context, id.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, channel.id)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(from?.let { Widgets.logoBitmap(context, it) })
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            // The same request again, after the app was restarted, isn't news.
            .setOnlyAlertOnce(channel == Channel.APPROVALS)
            // The watch app has its own, with the voice.
            .setLocalOnly(!watchToo)
            .setSilent(silent)
            .setContentIntent(tap)
            .build()
        NotificationManagerCompat.from(context).notify(id, 0, n)
    }

    private fun createChannel(channel: Channel) {
        val nm = context.getSystemService(NotificationManager::class.java)
        // How a channel buzzes can't be changed later, so messages got a new one. What the person had set stays.
        val before = if (channel == Channel.MESSAGES) nm.getNotificationChannel(OLD_MESSAGES) else null
        nm.createNotificationChannel(
            NotificationChannel(channel.id, channel.label, before?.importance ?: NotificationManager.IMPORTANCE_HIGH).apply {
                if (channel != Channel.MESSAGES) return@apply
                vibrationPattern = BUZZES
                if (before != null) setSound(before.sound, before.audioAttributes)
            },
        )
        if (before != null) nm.deleteNotificationChannel(OLD_MESSAGES)
    }

    fun cancel(id: String) = NotificationManagerCompat.from(context).cancel(id, 0)

    /** Takes away the notifications whose id starts with [prefix], except [keep]. */
    fun keepOnly(prefix: String, keep: Set<String>) =
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .mapNotNull { it.tag }.filter { it.startsWith(prefix) && it !in keep }.forEach(::cancel)

    companion object {
        private const val OLD_MESSAGES = "messages"
        /** Buzz, buzz, buzz, as on the watch: an AI writes. */
        internal val BUZZES = longArrayOf(0, 180, 170, 180, 170, 180)

        const val EXTRA_CONTACT = "contact"
        const val EXTRA_ASK = "ask"
        const val EXTRA_CONNECT = "connect"
        const val EXTRA_FILLED = "filled"

        /** Opens the app on this AI's chat. */
        fun openChat(context: Context, contactId: String): Intent =
            Intent(context, MainActivity::class.java).putExtra(EXTRA_CONTACT, contactId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** Opens the app on the page to add a connection for this agent of the computer. [id]: where the hub finds what the agent filled in. */
        fun openConnect(context: Context, agent: String, id: String): Intent =
            Intent(context, MainActivity::class.java).putExtra(EXTRA_CONNECT, agent).putExtra(EXTRA_FILLED, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** Opens the app on the page of a request that needs an OK. */
        fun openAsk(context: Context, id: String): Intent =
            Intent(context, MainActivity::class.java).putExtra(EXTRA_ASK, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
