package dev.opencoms.protocol

import java.math.BigDecimal

/** One page an agent put together from fixed parts (SPEC.md, "Screens"). The device draws it. */
data class Screen(
    val parts: List<Part>,
    /** what its buttons say; a press sends the screen */
    val buttons: List<String>,
) {
    sealed interface Part

    data class Show(val block: MdBlock) : Part

    /** [id] of the message's attachment */
    data class Picture(val name: String, val id: String) : Part
    data class Progress(val label: String, val percent: Int) : Part

    /** A part the person can change. [start] is its value before that. */
    sealed interface Field : Part {
        val label: String
        val start: Int
        /** how many values there are, 0 until this */
        val count: Int

        /** the value as the person sees it and the agent gets it */
        fun shown(value: Int, time: (minutes: Int) -> String): String
        fun line(value: Int, time: (minutes: Int) -> String) = "$label: ${shown(value, time)}"
    }

    data class Number(override val label: String, override val start: Int, override val count: Int, val min: BigDecimal, val step: BigDecimal, val unit: String) : Field {
        override fun shown(value: Int, time: (Int) -> String): String {
            val n = (min + step * value.toBigDecimal()).stripTrailingZeros().toPlainString()
            return when {
                unit.isEmpty() -> n
                unit in "$€£¥" -> if (n.startsWith("-")) "-$unit${n.drop(1)}" else "$unit$n"
                unit == "%" || unit.startsWith("°") -> "$n$unit"
                else -> "$n $unit"
            }
        }
    }

    /** Its value is minutes after midnight. */
    data class Time(override val label: String, override val start: Int) : Field {
        override val count get() = 24 * 60
        override fun shown(value: Int, time: (Int) -> String) = time(value)
    }

    data class Pick(override val label: String, val options: List<String>) : Field {
        override val start get() = 0
        override val count get() = options.size
        override fun shown(value: Int, time: (Int) -> String) = options[value]
    }

    data class Tick(override val label: String, val on: Boolean) : Field {
        override val start get() = if (on) 1 else 0
        override val count get() = 2
        override fun shown(value: Int, time: (Int) -> String) = if (value == 1) "☑" else "☐"
        override fun line(value: Int, time: (Int) -> String) = "${shown(value, time)} $label"
    }

    val fields: List<Field> get() = parts.filterIsInstance<Field>()

    /** What goes back to the agent. [values] in the order of [fields]; [button] is null for a plain Send. */
    fun answer(values: List<Int>, button: String?, time: (minutes: Int) -> String): String =
        (fields.zip(values) { f, v -> f.line(v.coerceIn(0, f.count - 1), time) } + listOfNotNull(button)).joinToString("\n")

    companion object {
        private const val MAX_PARTS = 40
        private const val MAX_STEPS = 1000
        private const val LONGEST = 80
        private val FIELD = Regex("""^\s*(?:[-*+]\s+)?\[([^\]\n]+)\]\((number|time|pick|progress):([^)\n]*)\)\s*$""")
        private val ANY_FIELD = Regex("""\]\((?:number|time|pick|progress):""")
        private val TICK = Regex("""^\s*[-*+]\s+\[([ xX])\]\s+(.+)$""")
        private val PICTURE = Regex("""^\s*!\[([^\]\n]*)\]\(file:([\w.-]{1,64})\)\s*$""")
        private val AMOUNT = Regex("""-?\d{1,9}(\.\d{1,4})?""")
        private val CLOCK = Regex("""([01]?\d|2[0-3]):([0-5]\d)""")

        /** The inside of a ```screen block, or null when something in it is wrong: then it is ordinary text. */
        fun of(md: String): Screen? {
            val parts = mutableListOf<Part>()
            val buttons = mutableListOf<String>()
            val words = mutableListOf<String>()
            fun endWords() {
                Markdown.parse(words.joinToString("\n")).forEach { parts += Show(it) }
                words.clear()
            }
            for (line in md.replace("\r\n", "\n").split('\n')) {
                val offered = AnswerButton.line(line)
                val replies = offered?.filterIsInstance<AnswerButton.Reply>().orEmpty()
                val part = when {
                    replies.isNotEmpty() -> null
                    FIELD.matches(line) -> field(line) ?: return null
                    TICK.matches(line) -> TICK.matchEntire(line)!!.destructured.let { (x, label) -> Tick(label(label) ?: return null, x != " ") }
                    PICTURE.matches(line) -> PICTURE.matchEntire(line)!!.destructured.let { (name, id) -> Picture(name, id) }
                    ANY_FIELD.containsMatchIn(line) -> return null // two on a line, or a bracket too many
                    else -> {
                        words += line
                        continue
                    }
                }
                endWords()
                if (part != null) parts += part
                buttons += replies.map { it.label }
                offered?.filter { it !is AnswerButton.Reply }?.takeIf { replies.isNotEmpty() && it.isNotEmpty() }?.let { parts += Show(MdBlock.Buttons(it)) }
            }
            endWords()
            if (parts.isEmpty() || parts.size > MAX_PARTS || buttons.size > 4) return null
            return Screen(parts, buttons)
        }

        private fun label(md: String) = Markdown.inline(md).joinToString("") { it.text }.trim().takeIf { it.length in 1..LONGEST }

        private fun field(line: String): Part? {
            val (md, kind, value) = FIELD.matchEntire(line)!!.destructured
            val label = label(md) ?: return null
            return when (kind) {
                "number" -> number(label, value)
                "time" -> CLOCK.matchEntire(value.trim())?.destructured?.let { (h, m) -> Time(label, h.toInt() * 60 + m.toInt()) }
                "pick" -> value.split('|').map { it.trim() }.takeIf { o -> o.size in 2..12 && o.distinct().size == o.size && o.all { it.length in 1..LONGEST } }?.let { Pick(label, it) }
                else -> value.trim().toDoubleOrNull()?.takeIf { it in 0.0..100.0 }?.let { Progress(label, it.toInt()) }
            }
        }

        private fun number(label: String, value: String): Number? {
            val more = value.substringAfter('?', "").split('&').filter { it.isNotBlank() }.associate { it.substringBefore('=').trim() to it.substringAfter('=', "").trim() }
            fun amount(s: String) = s.trim().takeIf { AMOUNT.matches(it) }?.toBigDecimal()
            val start = amount(value.substringBefore('?')) ?: return null
            val min = amount(more["min"] ?: "0") ?: return null
            val max = amount(more["max"] ?: "100") ?: return null
            val step = amount(more["step"] ?: "1") ?: return null
            if (step.signum() <= 0 || max <= min || start < min || start > max) return null
            val steps = (max - min).divideToIntegralValue(step)
            if (steps < BigDecimal.ONE || steps > MAX_STEPS.toBigDecimal()) return null
            val at = (start - min).divideToIntegralValue(step)
            return Number(label, at.toInt(), steps.toInt() + 1, min, step, more["unit"].orEmpty().take(12))
        }
    }
}
