package dev.opencoms.protocol

import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The debug log between watch and phone, only while the person has it switched on. Like [VoiceWire] this never goes
 * through envelopes or the relay.
 * - [PATH_ON]: a data item from the phone, so it also reaches a watch that is away: whether to keep a log ([ON]), and
 *   when the person last deleted it ([CLEARED], phone time).
 * - [PATH_GET]: a message from the phone: send me yours.
 * - [PATH_LOG]: a channel from the watch with its [LogBook] text, gzipped. The phone answers with one byte once it has it all.
 */
object DebugWire {
    const val PATH_ON = "/opencoms/debug/on"
    const val PATH_GET = "/opencoms/debug/get"
    const val PATH_LOG = "/opencoms/debug/log"
    const val ON = "on"
    const val CLEARED = "cleared"
    const val GOT = 1

    /**
     * The watch's settings come at the end of its log, as entries with this tag, so an older phone shows them there. What is
     * plainly wrong starts with [WRONG].
     */
    const val SETTINGS = "OpenComsSettings"
    const val WRONG = "! "
}

/**
 * What went on in one app, on its disk. Two files of at most [most] bytes; when the second is full, the older one goes.
 * One entry is `time level tag: text`, with the time in ms and every further line of the text after a tab.
 */
class LogBook(private val dir: File, private val most: Long = 1_000_000) {
    private val now get() = File(dir, "now.log")
    private val before get() = File(dir, "before.log")

    /** Not worth failing anything over, so a full disk only means a gap. */
    @Synchronized fun add(level: Char, tag: String, text: String, time: Long = System.currentTimeMillis()) {
        try {
            dir.mkdirs()
            if (now.length() >= most) {
                before.delete()
                now.renameTo(before)
            }
            now.appendText("$time $level $tag: ${scrub(text.take(MOST_TEXT)).trimEnd().replace("\n", "\n\t")}\n")
        } catch (_: IOException) {
        }
    }

    @Synchronized fun read(): String = listOf(before, now).filter { it.exists() }.joinToString("") { it.readText() }

    @Synchronized fun clear() {
        before.delete()
        now.delete()
    }

    val isEmpty: Boolean get() = now.length() == 0L && before.length() == 0L

    companion object {
        private const val MOST_TEXT = 8_000
        private const val GONE = "[removed]"
        private val entry = Regex("""^(\d{13}) (.*)$""")
        private val clock = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS")

        // An error about unreadable JSON quotes it, and that can be a whole message.
        private val quoted = Regex("""JSON input:[\s\S]*?(?=\n\s+at |\nCaused by|\z)""")
        private val secrets = listOf(
            Regex("""opencoms://\S+"""),
            Regex("""(?<=/mcp/)\S+"""),
            Regex("""(?i)(?<=\bbearer )\S+"""),
            Regex("""(?i)(?<=(?:token|key|secret|password|authorization)["']?[=:] ?["']?)[^\s"'&,}]{6,}"""),
            Regex("""\b(?:sk|xai|gsk|AIza)[-_]?[\w-]{16,}"""),
            // Long and with a few digits in it: a key, whoever's it is. An envelope's id has 26.
            Regex("""(?<![\w-])(?=(?:[A-Za-z_-]*\d){3})[\w-]{32,}"""),
            Regex("""[\w.+-]+@[\w-]+\.[\w.-]+"""),
        )

        /** Takes out what must not leave the device, whatever an error message happened to quote. */
        fun scrub(text: String): String = secrets.fold(quoted.replace(text, "JSON input: $GONE")) { t, r -> r.replace(t, GONE) }

        /** What entries with [tag] say, and the log without them. */
        fun lift(tag: String, text: String): Pair<List<String>, String> {
            val (found, rest) = text.lines().partition { entry.find(it)?.groupValues?.get(2)?.drop(2)?.startsWith("$tag: ") == true }
            return found.map { it.substringAfter("$tag: ") } to rest.joinToString("\n")
        }

        /** Several logs as one, in the order things happened, each line with the device it is from. */
        fun merge(logs: Map<String, String>, zone: ZoneId = ZoneId.systemDefault()): String {
            val width = logs.keys.maxOfOrNull { it.length } ?: 0
            val all = mutableListOf<Pair<Long, StringBuilder>>()
            for ((device, text) in logs) for (line in text.lineSequence()) {
                val m = entry.find(line)
                if (m != null) {
                    val time = m.groupValues[1].toLong()
                    all += time to StringBuilder("${clock.format(Instant.ofEpochMilli(time).atZone(zone))}  ${device.padEnd(width)}  ${m.groupValues[2]}\n")
                } else if (line.isNotBlank()) all.lastOrNull()?.second?.append(line)?.append('\n')
            }
            return all.sortedBy { it.first }.joinToString("") { it.second }
        }
    }
}
