package dev.opencoms.protocol

/** A web page an answer points to. [label] is empty when the answer gave only its address. */
data class WebLink(val url: String, val label: String) {
    val site: String get() = runCatching { java.net.URI(url).host }.getOrNull().orEmpty().removePrefix("www.")
}

/** One piece of an answer, for a screen with room for one thing at a time. */
sealed interface Card {
    data class Words(val block: MdBlock) : Card
    data class Link(val link: WebLink) : Card
    data class Buttons(val buttons: List<AnswerButton>) : Card
    /** Amounts of one kind: rows to compare at a glance. [title] is what is counted. */
    data class Numbers(val title: String, val rows: List<Row>) : Card {
        /** [part] = share of the biggest, 0 to 1. [shown] is the amount as the agent wrote it. */
        data class Row(val name: String, val shown: String, val part: Float)
    }
    /** Each row on its own: its first cell is the title, the others go by the name of their column. */
    data class Rows(val header: List<List<Span>>, val rows: List<List<List<Span>>>) : Card
}

object Cards {
    fun of(md: String): List<Card> = Markdown.parse(md).flatMap(::of)

    private fun of(b: MdBlock): List<Card> = when (b) {
        is MdBlock.Table -> listOf(numbers(b) ?: Card.Rows(b.rows[0], b.rows.drop(1))) + links(b.rows.drop(1).flatten().flatten()).map { Card.Link(it) }
        is MdBlock.Buttons -> listOf(Card.Buttons(b.buttons))
        else -> {
            val spans = when (b) {
                is MdBlock.Heading -> b.spans
                is MdBlock.Paragraph -> b.spans
                is MdBlock.Item -> b.spans
                is MdBlock.Quote -> b.spans
                else -> emptyList()
            }
            val links = links(spans)
            // Nothing but the link: its card says it all.
            val only = links.isNotEmpty() && spans.all { s -> links.any { it.url == s.link } || s.text.none { it.isLetterOrDigit() } }
            (if (only) emptyList() else listOf(Card.Words(b))) + links.map { Card.Link(it) }
        }
    }

    /** The web pages in [spans], each once. A label can come in several pieces, when part of it is bold. */
    private fun links(spans: List<Span>): List<WebLink> =
        spans.filter { it.link != null && OpenWire.isWeb(it.link) }.groupBy { it.link!! }.map { (url, parts) ->
            WebLink(url, parts.joinToString("") { it.text }.trim().takeIf { it != url && !it.startsWith("http", true) }.orEmpty())
        }

    private val AMOUNT = Regex("""([$€£¥]?)\s?(\d{1,3}(?:,\d{3})+|\d+)(\.\d+)?\s?(%|°?\p{L}{0,5})""")

    private fun numbers(t: MdBlock.Table): Card.Numbers? {
        val rows = t.rows.drop(1)
        if (t.rows[0].size != 2 || rows.size < 2) return null
        val texts = rows.map { r -> r[1].joinToString("") { it.text }.trim() }
        val found = texts.map { AMOUNT.matchEntire(it)?.groupValues ?: return null }
        // $ next to €, or MB next to GB, can't be compared by length
        if (found.distinctBy { it[1] to it[4] }.size > 1) return null
        val values = found.map { (it[2].replace(",", "") + it[3]).toDouble() }
        val bare = found[0][1].isEmpty() && found[0][4].isEmpty()
        val years = bare && values.all { it in 1900.0..2100.0 && it % 1 == 0.0 }
        val max = values.max()
        if (years || max <= 0) return null
        return Card.Numbers(
            t.rows[0][1].joinToString("") { it.text }.trim(),
            rows.mapIndexed { i, r -> Card.Numbers.Row(r[0].joinToString("") { it.text }, texts[i], (values[i] / max).toFloat()) },
        )
    }
}

/** Whether all of the answer has more than its short spoken version and [choices]: longer, or something to open or tap. */
val MsgAgentBody.hasCards: Boolean
    get() {
        val under = choices + listOfNotNull(later)
        return hasMore || Cards.of(text).any { it is Card.Link || it is Card.Buttons && it.buttons.any { b -> b !in under } }
    }
