package dev.opencoms.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.mutableStateListOf
import dev.opencoms.protocol.Screen
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the person filled in on a [Screen] so far. It is kept, so a list can be ticked off over a day. */
class ScreenFill(val screen: Screen, saved: List<Int>? = null, private val keep: (List<Int>) -> Unit = {}) {
    private val fields = screen.fields
    private val now = mutableStateListOf<Int>().apply { addAll(saved?.takeIf { it.size == fields.size } ?: fields.map { it.start }) }

    operator fun get(f: Screen.Field) = now[place(f)]

    operator fun set(f: Screen.Field, value: Int) {
        val i = place(f)
        val v = value.coerceIn(0, f.count - 1)
        if (now[i] == v) return
        now[i] = v
        keep(now.toList())
    }

    /** The parts are compared by who they are: two that look the same are still two. */
    private fun place(f: Screen.Field) = fields.indexOfFirst { it === f }

    fun answer(button: String?, time: (Int) -> String) = screen.answer(now.toList(), button, time)
}

/** The latest screens the person touched, by message. */
class ScreenShelf(context: Context) {
    private val prefs = context.getSharedPreferences("opencoms_screens", Context.MODE_PRIVATE)

    fun open(id: String?, screen: Screen): ScreenFill {
        if (id == null) return ScreenFill(screen)
        val saved = all()[id]?.split(',')?.mapNotNull { it.toIntOrNull() }
        return ScreenFill(screen, saved) { values -> save(all() - id + (id to values.joinToString(","))) }
    }

    /** One line for each message, the latest last. */
    private fun all(): Map<String, String> =
        prefs.getString(KEY, null).orEmpty().lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

    private fun save(m: Map<String, String>) =
        prefs.edit().putString(KEY, m.entries.toList().takeLast(MOST).joinToString("\n") { "${it.key}=${it.value}" }).apply()

    private companion object {
        const val KEY = "filled"
        const val MOST = 30
    }
}

/** Minutes after midnight, the way this device shows the time. */
fun clockWords(context: Context): (Int) -> String {
    val format = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", Locale.US)
    return { m -> LocalTime.of(m / 60, m % 60).format(format) }
}
