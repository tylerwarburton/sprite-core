package dev.opencoms.protocol

/**
 * What the watch says out loud: the first sentences of an answer, never more than
 * someone can listen to and act on. The phone's chat keeps all of it.
 */
class ShortReply {
    private var sentences = 0
    private var length = 0
    private var full = false

    /** The sentences of [text] that still fit, for text that comes in pieces. The first one always does, cut if it must be. */
    fun take(text: String): List<String> {
        val out = mutableListOf<String>()
        for (s in sentences(text)) {
            if (full) break
            val t = withoutAddresses(s)
            if (sentences > 0 && (sentences == MAX_SENTENCES || length + t.length > MAX_CHARS)) {
                full = true
                break
            }
            out += if (t.length > MAX_CHARS) t.take(MAX_CHARS).substringBeforeLast(' ') + "…" else t
            sentences++
            length += t.length
        }
        return out
    }

    companion object {
        /** two for the answer, one for what to do next */
        const val MAX_SENTENCES = 3
        /** about 20 seconds of speech */
        const val MAX_CHARS = 280

        private val END = Regex("""[.!?…]+["'”’)\]]*(?=\s)|\n+""")
        /** "Dr. Smith", "e.g. this": not the end of a sentence. */
        private val NOT_END = Regex("""(?:^|[\s(])(?:Mr|Mrs|Ms|Dr|St|vs|etc|e\.g|i\.e|a\.m|p\.m|No|[A-Z])\.$""")
        /** "1. First" starts a point, but "It's at 3." is a whole sentence. */
        private val POINT = Regex("""^\s*\d{1,3}\.$""")
        private val ADDRESS = Regex("""https?://(?:www\.)?([^\s/<>()?#]+)[^\s<>()]*?(?=[.,;:!?'"]*(?:[\s<>()]|$))""")

        fun sentences(text: String): Sequence<String> = sequence {
            var from = 0
            for (m in END.findAll(text)) {
                val end = m.range.last + 1
                if (NOT_END.containsMatchIn(text.substring(maxOf(from, end - 8), end))) continue
                if (end - from < 8 && POINT.matches(text.substring(from, end))) continue
                yield(text.substring(from, end).trim())
                from = end
            }
            yield(text.substring(from).trim())
        }.filter { it.isNotEmpty() }

        /** Nobody wants to hear or read a whole web address on a watch: only the site's name stays. */
        fun withoutAddresses(text: String) = ADDRESS.replace(text) { it.groupValues[1] }
    }
}

/** One segment for each sentence, so the words can follow the voice. */
fun MsgAgentBody.bySentence(): MsgAgentBody =
    copy(segments = segments.flatMap { s -> ShortReply.sentences(s.text).map { s.copy(text = it) } })

/** The same answer with only its first sentences read aloud. [MsgAgentBody.text] stays whole. */
fun MsgAgentBody.short(): MsgAgentBody {
    val short = ShortReply()
    return copy(segments = segments.flatMap { s -> short.take(s.text).map { s.copy(text = it) } })
}

/** Whether there is more to read than what is said out loud. */
val MsgAgentBody.hasMore: Boolean
    get() {
        fun letters(t: String) = ShortReply.withoutAddresses(t).filter { it.isLetterOrDigit() }
        val all = letters(Markdown.parse(text).joinToString(" ") { it.plain })
        return all !in letters(spoken)
    }

private val MdBlock.plain: String
    get() = when (this) {
        is MdBlock.Heading -> spans.plain
        is MdBlock.Paragraph -> spans.plain
        is MdBlock.Item -> spans.plain
        is MdBlock.Quote -> spans.plain
        is MdBlock.Code -> text
        is MdBlock.Table -> rows.joinToString(" ") { r -> r.joinToString(" ") { it.plain } }
        MdBlock.Rule -> ""
    }

private val List<Span>.plain: String get() = joinToString("") { it.text }
