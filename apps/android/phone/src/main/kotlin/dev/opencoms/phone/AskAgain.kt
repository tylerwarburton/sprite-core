package dev.opencoms.phone

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Brings back a question that was put off on the watch. After a restart of the phone it only waits in the inbox. */
class AskAgain : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(ID) ?: return
        val done = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                OpenComsApp.instance.hub.askAgainOnWatch(id, intent.getIntExtra(TIME, 1))
            } finally {
                done.finish()
            }
        }
    }

    companion object {
        private const val ID = "id"
        private const val TIME = "time"

        /** A few minutes more don't matter, so it needs no permission for exact alarms. */
        fun plan(context: Context, id: String, time: Int, at: Long) {
            val intent = Intent(context, AskAgain::class.java).setData(Uri.fromParts("ask", id, null)).putExtra(ID, id).putExtra(TIME, time)
            val then = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, then)
        }
    }
}
