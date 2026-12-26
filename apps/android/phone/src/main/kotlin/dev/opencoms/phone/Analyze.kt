package dev.opencoms.phone

import dev.opencoms.protocol.Protocol
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/** How a line sounded: loudness in dB, pitch in Hz, letters a second. [notes] are "louder", "slower"... than this person usually is here. */
@Serializable
data class LineTone(val db: Float, val hz: Float? = null, val pace: Float? = null, val notes: List<String> = emptyList())

/** Something that is being worked out about a recording. [failed] = it isn't any more, and [what] says why. */
internal data class Working(val id: String, val what: String, val failed: Boolean = false)

/**
 * The same recording with a new text. Speakers are counted anew in every text, so names go to whoever talks at the same
 * moments, and only where that is clear.
 */
internal fun SavedRecording.rewritten(t: WrittenDown): SavedRecording {
    val shared = HashMap<Pair<Int, Int>, Long>()
    val total = HashMap<Int, Long>()
    val before = spans(lines.orEmpty())
    for ((who, from, to) in spans(t.lines)) {
        total.merge(who, to - from, Long::plus)
        for ((old, a, b) in before) {
            val both = minOf(to, b) - maxOf(from, a)
            if (both > 0) shared.merge(who to old, both, Long::plus)
        }
    }
    val was = total.keys.mapNotNull { who ->
        val old = shared.filterKeys { it.first == who }.maxByOrNull { it.value } ?: return@mapNotNull null
        (who to old.key.second).takeIf { old.value * 2 > total.getValue(who) }
    }.toMap()
    return copy(
        lines = t.lines, by = t.by, guesses = t.guesses, problem = null, tones = emptyMap(),
        names = was.mapNotNull { (who, old) -> names[old]?.let { who to it } }.toMap(),
        me = was.filterValues { it in me }.keys,
        voices = was.mapNotNull { (who, old) -> voices[old]?.let { who to it } }.toMap(),
    )
}

private fun spans(lines: List<TranscriptLine>) = lines.mapIndexed { i, l -> Triple(l.who, l.at, maxOf(l.end ?: lines.getOrNull(i + 1)?.at ?: (l.at + 1_000), l.at + 1)) }

/** Texts from before a recording was written down again, one page each with its words. The newest comes last. Without guesses by voice: a deleted voice must not live on here. */
internal class OldTexts(private val dir: File) {
    fun all(): List<File> = dir.listFiles { f -> f.extension == "page" }.orEmpty().sortedBy { it.name }

    fun add(r: SavedRecording, words: File, now: Long = System.currentTimeMillis()) {
        dir.mkdirs()
        if (words.exists()) words.copyTo(File(dir, "$now.words"), overwrite = true)
        File(dir, "$now.page").writeText(Protocol.json.encodeToString(SavedRecording.serializer(), r.copy(voices = emptyMap())))
    }

    fun read(page: File): Pair<SavedRecording, String?> =
        Protocol.json.decodeFromString(SavedRecording.serializer(), page.readText()) to File(dir, page.nameWithoutExtension + ".words").takeIf { it.exists() }?.readText()

    fun remove(page: File) {
        page.delete()
        File(dir, page.nameWithoutExtension + ".words").delete()
    }

    fun delete() { dir.deleteRecursively() }
}

/** A question about one recording. The first ones ran as written against long recordings; asking for few points keeps small models short. */
internal enum class Question(val title: String, val detail: String, private val ask: String) {
    PROMISED(
        "What was promised?", "Who, what, by when",
        "List every promise in this recording: who, what, by when. Give the weekday and the calendar date, counted from the day of the recording. " +
            "Step 1: go through to the last line and collect every “I'll”, “I will”, “you'll have”, “I can do that by”. " +
            "Step 2: check who really said it. Labels can be wrong where people talk over each other, and one line can hold two people. Look at the lines just before and after: who is asked, thanked or named? If that is not the label, name that person and add “labelled X”. " +
            "Leave out what was taken back later. If no day was said, write “no date”. End each with the clock time of its line.",
    ),
    DECIDED(
        "What was decided?", "And what is still open",
        "What was decided in this recording, and what is still open? Read to the last line first, because later talk can overturn an earlier decision. Give only the last state, and add what it replaced and why. " +
            "Three lists: decided; talked about but left open, with who has to do what next; numbers and dates that rested on something that changed afterwards. End each with the clock time of its line. If you are not sure it was agreed, say so.",
    ),
    HIGHLIGHTS(
        "What are my highlights about?", "The moments you marked",
        "For each highlight, read the minute before the tap and name the fact that mattered, with who said it and what follows from it. The tap comes just after the moment, so the last line before it may only be “okay”.",
    ),
    WHO(
        "Who is who?", "From what people call each other",
        "Work out who each speaker is from what is said: who is greeted, asked or thanked. Give the lines you rely on and how sure you are. A name that is mentioned often may belong to someone who is not there.",
    ),
    ;

    val text: String get() = "$ask At most 12 points, most important first."
}

/**
 * The text of a recording as files to send along. The bridge puts at most 100,000 characters of a file into a message
 * and AIs then answer wrongly about the rest, so a longer one goes in parts that each fit.
 */
internal fun inParts(text: String, name: String, most: Int = 90_000): List<Pair<String, String>> {
    if (text.length <= most) return listOf("$name.md" to text)
    val parts = mutableListOf(StringBuilder())
    text.lineSequence().forEach { l ->
        if (parts.last().isNotEmpty() && parts.last().length + l.length + 1 > most) parts += StringBuilder()
        parts.last().append(l).append('\n')
    }
    return parts.mapIndexed { i, p -> "$name, part ${i + 1} of ${parts.size}.md" to if (i == 0) p.toString() else "(Part ${i + 1} of ${parts.size}. Who is who is in part 1.)\n\n$p" }
}

/** Went wrong in a way that its message already explains to the person. */
internal class Told(message: String) : IOException(message)

/** For the screen. Android's and the network's own messages are for the log. Null when it had nothing to do with either. */
internal fun inWords(e: Exception): String? = when (e) {
    is Told -> e.message
    is IOException -> "No connection. Try again."
    else -> null
}
