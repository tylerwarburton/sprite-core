package dev.opencoms.phone

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Which agents elsewhere have the relay's address and use it. Nobody tells the phone that one was connected,
 * so the first message from it is the proof. By [Reach.brand], because that is what they say about themselves.
 */
class Connectors(context: Context) {
    private val prefs = context.getSharedPreferences("opencoms_connectors", Context.MODE_PRIVATE)

    private val _heard = MutableStateFlow(prefs.all.mapNotNull { (k, v) -> if (k.startsWith(HEARD) && v is Long) k.removePrefix(HEARD) to v else null }.toMap())
    /** when each wrote last */
    val heard: StateFlow<Map<String, Long>> = _heard.asStateFlow()

    private val _tried = MutableStateFlow(prefs.getStringSet(TRIED, emptySet())!!.toSet())
    /** the [Reach.id]s whose page the person opened to connect it */
    val tried: StateFlow<Set<String>> = _tried.asStateFlow()

    @Synchronized
    fun wrote(brand: String, at: Long) {
        if (at <= (_heard.value[brand] ?: 0)) return
        prefs.edit().putLong(HEARD + brand, at).apply()
        _heard.value += brand to at
    }

    fun tried(id: String) {
        _tried.value += id
        prefs.edit().putStringSet(TRIED, _tried.value).apply()
    }

    /** Messages from before this was kept, once. */
    fun first(old: Map<String, Long>) {
        if (prefs.getBoolean(STARTED, false)) return
        prefs.edit().putBoolean(STARTED, true).apply()
        old.forEach(::wrote)
    }

    /** The address was replaced or the computer unlinked: all of them have to be connected again. */
    @Synchronized
    fun clear() {
        prefs.edit().clear().putBoolean(STARTED, true).apply()
        _heard.value = emptyMap()
        _tried.value = emptySet()
    }

    private companion object {
        const val HEARD = "heard:"
        const val TRIED = "tried"
        const val STARTED = "started"
    }
}
