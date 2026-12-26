package dev.opencoms.phone

import dev.opencoms.protocol.Happened
import dev.opencoms.protocol.Place
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.clock
import dev.opencoms.ui.RecorderCore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The recording's own time zone: the clock on the wall where it was made. */
internal fun Recording.zoneId(): ZoneId = zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()

/**
 * A recording as text, for people and for AIs. AIs were tested with this layout: they need to be told that names may be
 * guesses, that a highlight comes after what was said, and what a gap is. [answer] is the speech service's, for laughter
 * and the like. Each line stands for itself, with its time and speaker, so a part of the text can be read alone.
 */
internal fun SavedRecording.asText(answer: JsonObject? = null, hours24: Boolean = false): String {
    val rec = recording
    val zone = rec.zoneId()
    fun at(pattern: String, ms: Long) = DateTimeFormatter.ofPattern(pattern, Locale.US).format(Instant.ofEpochMilli(ms).atZone(zone))
    fun time(ms: Long) = at(if (hours24) "HH:mm:ss" else "h:mm:ss a", ms)
    /** what lies between two pauses: its start in the sound and on the clock */
    val parts = listOf(0L to rec.startedAt) + rec.resumed.map { it.at to it.time }
    fun endOf(i: Int) = parts.getOrNull(i + 1)?.first ?: rec.durationMs
    fun clockEnd(i: Int) = parts[i].let { (from, start) -> start + endOf(i) - from }

    return buildString {
        fun line(s: String = "") { append(s).append('\n') }
        line("# Recording, ${at("EEEE, MMMM d, yyyy", rec.startedAt)}, ${time(rec.startedAt)} to ${time(clockEnd(parts.lastIndex))} (${zone.id})")
        line()
        val pauses = rec.resumed.size
        line("${rec.device?.let { "Recorded with $it. " }.orEmpty()}${clock(rec.durationMs)} of sound, ${if (pauses == 0) "no pauses" else if (pauses == 1) "1 pause in between" else "$pauses pauses in between"}. Id ${rec.id}.")
        rec.events.lastOrNull { it.kind == Happened.ENDED }?.why?.takeIf { it != RecorderCore.STOPPED }?.let { line("It ended early: ${it.trimEnd('.')}.") }
        line()
        if (lines == null) line("Not written down yet.") else line("Written down by a machine: words can be misheard, and when people talk over each other a line can be under the wrong speaker.")

        if (speakers.isNotEmpty()) {
            line(); line("## Speakers"); line()
            speakers.forEach { s ->
                val words = lines.orEmpty().filter { it.who == s }.sumOf { l -> l.text.split(' ').count { it.isNotBlank() } }
                val name = known(s)
                val guess = guesses[s]
                val voice = voices[s]
                val who = when {
                    name == ME -> "Me, the person who made this recording (confirmed)"
                    name != null -> "$name (confirmed)"
                    voice != null -> "not confirmed. Maybe $voice: the voice sounds like theirs"
                    guess != null -> "not confirmed. Maybe $guess: that name was heard in the talk, but it may be someone else's"
                    else -> "unknown, nobody named this speaker"
                }
                line("- S$s: $who. $words words.")
            }
        }
        if (rec.marks.isNotEmpty()) {
            line(); line("## Highlights"); line()
            line("The person tapped just after hearing something important, so it is usually in the lines BEFORE the tap, not always the last one.")
            line()
            rec.marks.forEachIndexed { i, m -> line("- ★${i + 1} tapped at ${clock(m)} (${time(rec.timeOf(m))})") }
        }
        if (pauses > 0 || rec.places.isNotEmpty()) {
            fun Place.text() = "%.5f, %.5f".format(Locale.US, lat, lon) + accuracy?.let { " (within ${it.toInt()} m)" }.orEmpty()
            line(); line("## Parts"); line()
            line("Nothing was recorded during a pause.")
            line()
            parts.forEachIndexed { i, (from, start) ->
                val first = rec.placeOf(from)
                val last = rec.placeOf((endOf(i) - 1).coerceAtLeast(from))
                val where = when {
                    last == null -> "place not known"
                    first == null -> "from ${clock(last.at)} on at ${last.text()}"
                    first == last -> "at ${first.text()}"
                    else -> "at ${first.text()}, at the end at ${last.text()}"
                }
                line("- Part ${i + 1}: ${time(start)} to ${time(clockEnd(i))}, sound ${clock(from)} to ${clock(endOf(i))}, $where")
            }
        }
        val between = buildList {
            rec.marks.forEachIndexed { i, m -> add(m to "★${i + 1} (highlight tapped here)") }
            (answer?.get("words") as? JsonArray).orEmpty().forEach { w ->
                if (w is JsonObject && w.str("type") == "audio_event") add(((w.str("start")?.toDoubleOrNull() ?: 0.0) * 1000).toLong() to w.str("text").orEmpty().trim())
            }
            rec.events.forEach {
                if (it.kind == Happened.SILENCED) add(it.at to "--- the microphone was taken away or switched off at ${time(it.time)}: what was said from here on is missing ---")
                if (it.kind == Happened.HEARD) add(it.at to "--- the microphone is back at ${time(it.time)} ---")
            }
            rec.resumed.forEachIndexed { i, r -> add(r.at to "--- paused ${time(clockEnd(i))} to ${time(r.time)}, nothing recorded ---") }
        }.sortedBy { it.first }
        if (lines.isNullOrEmpty() && between.isEmpty()) return@buildString
        line(); line("## Transcript"); line()
        line("[time into the sound | clock time] speaker: words")
        if (tones.any { it.value.notes.isNotEmpty() }) line("Notes in {braces} say how a line sounded next to how that speaker usually sounds here. They are measured and say nothing about feelings.")
        line()
        var next = 0
        lines.orEmpty().forEachIndexed { i, l ->
            while (next < between.size && between[next].first <= l.at) line(between[next++].second)
            line("[${clock(l.at)} | ${time(rec.timeOf(l.at))}] ${known(l.who) ?: "S${l.who}"}${tones[i]?.notes?.takeIf { it.isNotEmpty() }?.joinToString(prefix = " {", postfix = "}").orEmpty()}: ${l.text}")
        }
        while (next < between.size) line(between[next++].second)
    }
}
