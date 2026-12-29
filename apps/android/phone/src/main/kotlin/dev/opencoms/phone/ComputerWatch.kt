package dev.opencoms.phone

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import dev.opencoms.ui.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Says when the computer stops answering, which it can't do itself. Only when the person asked for it:
 * many computers are switched off every night.
 */
class ComputerWatch(context: Context, private val notifier: Notifier) {
    private val context = context.applicationContext
    private val prefs = context.getSharedPreferences("opencoms_away", Context.MODE_PRIVATE)
    private val _on = MutableStateFlow(prefs.getBoolean(ON, false))
    val on: StateFlow<Boolean> = _on.asStateFlow()

    /** What the computer calls itself. It can change without a new pairing, when OpenComs moves to another one. */
    fun named(computer: String) {
        if (prefs.getString(NAME, null) != computer) prefs.edit().putString(NAME, computer).apply()
    }

    fun set(on: Boolean) {
        prefs.edit().putBoolean(ON, on).remove(MISSED).apply()
        _on.value = on
        if (on) ComputerWatchJob.schedule(context) else ComputerWatchJob.stop(context)
        notifier.cancel(ID)
    }

    /** [there]: null when nobody could say, which counts for nothing. One miss can be a restart, so it takes two in a row. */
    @Synchronized
    fun looked(there: Boolean?) {
        if (!_on.value || there == null) return
        val missed = prefs.getInt(MISSED, 0)
        if (there) {
            if (missed > 0) prefs.edit().remove(MISSED).apply()
            if (missed >= TWICE) notifier.cancel(ID)
            return
        }
        if (missed >= TWICE) return
        prefs.edit().putInt(MISSED, missed + 1).apply()
        if (missed + 1 < TWICE) return
        notifier.notify(
            ID, "${prefs.getString(NAME, null) ?: "Your computer"} stopped answering",
            "Your agents there can't answer. Check that it's on and that OpenComs is running.",
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), Notifier.Channel.COMPUTER, watchToo = true,
        )
    }

    companion object {
        const val ID = "computer-away"
        private const val TWICE = 2
        private const val ON = "on"
        private const val NAME = "name"
        private const val MISSED = "missed"
    }
}

/** Asks the relay every half hour, or when Android next allows it. */
class ComputerWatchJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val hub = OpenComsApp.instance.hub
        scope.launch {
            hub.away.looked(hub.relay.computerThere())
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    companion object {
        private const val ID = 42
        private const val EVERY_MS = 30 * 60_000L
        private val scope = CoroutineScope(Dispatchers.IO)

        fun schedule(context: Context) {
            val job = JobInfo.Builder(ID, ComponentName(context, ComputerWatchJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(EVERY_MS).setPersisted(true).build()
            runCatching { context.getSystemService(JobScheduler::class.java).schedule(job) }.onFailure { Log.w("OpenComs", "can't plan to look for the computer", it) }
        }

        fun stop(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(ID)
    }
}
