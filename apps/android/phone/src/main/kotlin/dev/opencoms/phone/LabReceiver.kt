package dev.opencoms.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch

/** TEST BRANCH ONLY: does what a tap in "Look closer" does, and writes down when each step came. */
class LabReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val r = OpenComsApp.instance.hub.recorder
        val id = intent.getStringExtra("id").orEmpty()
        val from = SystemClock.elapsedRealtime()
        fun log(s: String) { Log.i("LAB", "${SystemClock.elapsedRealtime() - from} ms $s") }
        val what = intent.getStringExtra("what")
        log("$what $id")
        r.seen()
        when (what) {
            "tone" -> r.measureTone(id)
            "remember" -> r.rememberVoice(id, intent.getIntExtra("who", 1))
            "check" -> r.checkVoices(id)
            "list" -> { log("saved: " + r.book.all().joinToString { "${it.name} from ${it.from}" }); return }
            "alike" -> {
                // The scores themselves, which the app doesn't show.
                GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val s = RecordingShelf(java.io.File(context.filesDir, "recordings"))
                    val page = s.page(id) ?: return@launch
                    val v = voicesOf(page.lines.orEmpty(), page.speakers) { decodeSound(s.sound(id), it) }
                    val prints = VoiceModel(java.io.File(context.filesDir, "voice-model.onnx")).prints(page.speakers.map { v.getValue(it) })
                    prints.forEachIndexed { i, p -> log("score $id speaker ${page.speakers[i]}: " + r.book.all().joinToString { b -> "${b.name} %.2f".format(alike(b.print.toFloatArray(), p!!)) }) }
                }
                return
            }
        }
        GlobalScope.launch {
            var last = ""
            r.working.collect { w ->
                val now = w?.let { "${if (it.failed) "FAILED: " else ""}${it.what}" } ?: "done"
                if (now.substringBefore(',') != last.substringBefore(',') || w == null) log(now)
                last = now
                if (w == null || w.failed) throw kotlinx.coroutines.CancellationException()
            }
        }
    }
}
