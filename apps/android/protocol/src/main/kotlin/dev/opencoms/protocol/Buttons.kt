package dev.opencoms.protocol

/** Something an answer offers to do. Nothing happens before a tap (SPEC.md, "Buttons"). */
sealed interface AnswerButton {
    val label: String
    /** What a tap will really use, shown next to [label], because an agent can call a button anything. */
    val detail: String?

    /** Sends exactly the words it shows. */
    data class Reply(
        override val label: String,
        /** puts a question off instead of answering it. The phone adds this one. */
        val later: Boolean = false,
    ) : AnswerButton {
        override val detail: String? get() = null
    }

    data class Timer(override val label: String, val seconds: Int) : AnswerButton {
        override val detail: String
            get() = listOf(seconds / 3600 to "h", seconds / 60 % 60 to "min", seconds % 60 to "s").filter { it.first > 0 }.joinToString(" ") { "${it.first} ${it.second}" }
    }

    data class Call(override val label: String, val number: String) : AnswerButton {
        override val detail: String get() = number
    }

    data class Place(override val label: String, val place: String) : AnswerButton {
        override val detail: String get() = place
    }

    companion object {
        /** The addresses above, for msg.user `shows`. */
        val KINDS = listOf("reply", "timer", "tel", "geo")

        private const val ONE = """\[([^\]\n]+)\]\(((?:reply|timer|tel|geo):[^)\n]*)\)"""
        private val EACH = Regex(ONE)
        private val LINE = Regex("""^\s*(?:[-*+]\s+)?(?:$ONE[\s,|·]*)+$""")
        /** No * or #: those make the dialer run codes. */
        private val NUMBER = Regex("""\+?[0-9][0-9 .-]{1,18}[0-9]""")
        private val SPOT = Regex("""-?\d{1,3}(\.\d+)?,-?\d{1,3}(\.\d+)?""")

        /** The buttons on a line that holds nothing else, or null when it's an ordinary line. */
        fun line(line: String): List<AnswerButton>? {
            if (!LINE.matches(line)) return null
            return EACH.findAll(line).toList().map { of(it.groupValues[1], it.groupValues[2]) ?: return null }
        }

        private fun of(md: String, address: String): AnswerButton? {
            val label = Markdown.inline(md).joinToString("") { it.text }.trim().ifEmpty { return null }
            val value = address.substringAfter(':').trim()
            return when (address.substringBefore(':')) {
                "reply" -> Reply(label, later = value == "later")
                "timer" -> value.toIntOrNull()?.takeIf { it in 1..86_400 }?.let { Timer(label, it) }
                "tel" -> value.takeIf { NUMBER.matches(it) }?.let { Call(label, it) }
                "geo" -> place(value)?.let { Place(label, it) }
                else -> null
            }
        }

        private fun place(value: String): String? {
            val q = value.substringAfter('?', "").split('&').firstOrNull { it.startsWith("q=") }?.drop(2)
            val name = q?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }
                ?.filter { it.isLetterOrDigit() || it in " .,'’&/#()-" }?.trim()?.take(120)
            return name?.ifEmpty { null } ?: value.substringBefore('?').takeIf { SPOT.matches(it) && it != "0,0" }
        }
    }
}

/** Whether it is a question that can wait ("reply:later"). */
val MsgAgentBody.later: AnswerButton.Reply?
    get() = Markdown.parse(text).filterIsInstance<MdBlock.Buttons>().flatMap { it.buttons }.filterIsInstance<AnswerButton.Reply>().firstOrNull { it.later }

/** Answers to tap right under a short answer: only when there are one or two that fit. */
val MsgAgentBody.choices: List<AnswerButton.Reply>
    get() = Markdown.parse(text).filterIsInstance<MdBlock.Buttons>().flatMap { it.buttons }.filterIsInstance<AnswerButton.Reply>().filter { !it.later }
        .takeIf { r -> r.size <= 2 && r.all { it.label.length <= 9 } }.orEmpty()
