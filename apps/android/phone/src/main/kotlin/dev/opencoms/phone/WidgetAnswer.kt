package dev.opencoms.phone

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import dev.opencoms.protocol.Approval
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Allow or Deny on a widget. Only for the request that was on it, and never while the phone is locked: some lock screens show widgets. */
class WidgetAnswer : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true) return say(context, R.string.widget_unlock)
        val id = intent.getStringExtra(ID) ?: return
        val seen = intent.getStringExtra(SEEN) ?: return
        val allow = intent.getBooleanExtra(ALLOW, false)
        val approvals = OpenComsApp.instance.hub.approvals
        val done = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                // Android may have ended the app since the widget was drawn. Then the computer first has to say what is open.
                val state = withTimeoutOrNull(WAIT_MS) { approvals.state.mapNotNull { it }.first() }
                val request = state?.open?.firstOrNull { it.id == id && it.seen == seen }
                if (request == null) return@launch say(context, R.string.widget_gone)
                approvals.answer(request, allow)
                // Keeps the app alive until the computer has it.
                withTimeoutOrNull(SEND_MS) { approvals.sending.first { id !in it } }
            } finally {
                done.finish()
            }
        }
    }

    private fun say(context: Context, text: Int) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    companion object {
        private const val ID = "id"
        private const val SEEN = "seen"
        private const val ALLOW = "allow"
        /** Together less than the 10 seconds Android gives. */
        private const val WAIT_MS = 5_000L
        private const val SEND_MS = 3_500L

        internal fun intent(context: Context, a: Approval, allow: Boolean): PendingIntent {
            val intent = Intent(context, WidgetAnswer::class.java).putExtra(ID, a.id).putExtra(SEEN, a.seen).putExtra(ALLOW, allow)
                // Told apart by this, so that one request's button never carries another one's answer.
                .setData(Uri.Builder().scheme("opencoms-widget").authority("answer").appendPath(a.id).appendPath(a.seen).appendPath("$allow").build())
            return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }
}
