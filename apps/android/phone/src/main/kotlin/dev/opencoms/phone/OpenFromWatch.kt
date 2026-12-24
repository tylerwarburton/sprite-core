package dev.opencoms.phone

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.opencoms.protocol.OpenAnswer
import dev.opencoms.protocol.OpenRequest
import dev.opencoms.protocol.OpenWire

/** The agents' own Android apps. Each opens where the person left it: none can show a chat that was held here. */
internal object AgentApps {
    private fun app(kind: String?): String? = Vendors.byId(kind)?.app

    fun open(context: Context, kind: String?): Intent? =
        app(kind)?.let { context.packageManager.getLaunchIntentForPackage(it) }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** As the phone's home screen calls it, or null if it isn't there. */
    fun name(context: Context, kind: String?): String? {
        if (open(context, kind) == null) return null
        val pm = context.packageManager
        return runCatching { pm.getApplicationLabel(pm.getApplicationInfo(app(kind)!!, 0)).toString() }.getOrNull()
    }
}

/** The watch wants something on this screen. Wear OS opens it; this says how that will go. */
internal class OpenFromWatch(private val context: Context, private val notifier: Notifier, private val contacts: () -> List<Hub.Contact>) {
    fun onRequest(r: OpenRequest): OpenAnswer {
        val contact = contacts().firstOrNull { it.id == r.chat }
        val locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val url = r.url
        if (locked && (url == null || OpenWire.isWeb(url))) notifier.notify(NOTIFICATION, contact?.name ?: url?.let { Uri.parse(it).host } ?: "OpenComs", "Tap to open", intent(context, r))
        return OpenAnswer(r.id, locked, if (r.app) null else AgentApps.name(context, contact?.kind))
    }

    companion object {
        const val NOTIFICATION = "open:watch"

        fun intent(context: Context, r: OpenRequest): Intent =
            Intent(Intent.ACTION_VIEW, Uri.parse(r.link)).apply { if (r.url == null) setClass(context, MainActivity::class.java) }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
