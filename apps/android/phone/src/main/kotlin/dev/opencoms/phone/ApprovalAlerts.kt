package dev.opencoms.phone

import android.content.Context
import dev.opencoms.protocol.Approval

/**
 * One notification for each request that waits for the person's OK, for as long as it's open and not on screen.
 * The lock screen shows it, so it says who asks and nothing else, and it can't be answered there.
 */
class ApprovalAlerts(private val context: Context, private val notifier: Notifier) {
    private var open = emptyList<Approval>()
    /** Rings once: the computer sends the whole list again after every change and every reconnect. */
    private val told = HashSet<String>()
    private var onScreen: (String) -> Boolean = { false }

    /** [now] = every request that is open now. */
    @Synchronized
    fun onOpen(now: List<Approval>) {
        val gone = open.map { it.id } - now.map { it.id }.toSet()
        open = now
        for (a in now) {
            if (!told.add(a.id) || onScreen(a.id)) continue
            notifier.notify(PREFIX + a.id, "${a.agentName} needs your OK", "Open to read it", Notifier.openAsk(context, a.id), Notifier.Channel.APPROVALS)
        }
        gone.forEach { notifier.cancel(PREFIX + it) }
        // Also those that were answered or ran out while the app wasn't running.
        notifier.keepOnly(PREFIX, now.map { PREFIX + it.id }.toSet())
    }

    /** The home screen shows every open request, a request's own page ([reading]) only that one. */
    @Synchronized
    fun onShown(reading: String?) {
        onScreen = { reading == null || it == reading }
        open.filter { onScreen(it.id) }.forEach { notifier.cancel(PREFIX + it.id) }
    }

    @Synchronized
    fun onHidden() {
        onScreen = { false }
    }

    companion object {
        /** Keeps these apart from message notifications, which are named after the AI. */
        internal const val PREFIX = "ask:"
    }
}
