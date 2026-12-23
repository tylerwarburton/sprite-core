package dev.opencoms.protocol

/** A run of text with one look. [link] is only ever a web or mail address. */
data class Span(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val strike: Boolean = false,
    val link: String? = null,
)

sealed interface MdBlock {
    data class Heading(val level: Int, val spans: List<Span>) : MdBlock
    data class Paragraph(val spans: List<Span>) : MdBlock
    /** [marker] is "•" or a number such as "2." */
    data class Item(val depth: Int, val marker: String, val spans: List<Span>) : MdBlock
    data class Quote(val spans: List<Span>) : MdBlock
    data class Code(val text: String) : MdBlock
    /** The first row is the header. Every row has the same number of cells. */
    data class Table(val rows: List<List<List<Span>>>) : MdBlock
    data object Rule : MdBlock
}

/** The markdown AIs write in chats. Anything it doesn't know stays readable as plain text. */
object Markdown {
    private val HEADING = Regex("""^ {0,3}(#{1,6})\s+(.*?)\s*#*\s*$""")
    private val ITEM = Regex("""^(\s*)([-*+]|\d{1,4}[.)])\s+(.*)$""")
    private val TASK = Regex("""^\[([ xX])\]\s+""")
    private val FENCE = Regex("""^\s*(`{3,}|~{3,}).*$""")
    private val DIVIDER = Regex(""":?-+:?""")
    private val INLINE = Regex(
        """`([^`\n]+)`""" + // 1 code
            """|!?\[([^\]\n]+)\]\((?:<([^>\n]+)>|((?:[^()\s]++|\([^()\s]*\))+))[^)\n]*\)""" + // 2 label, 3-4 address
            """|\*\*(?=\S)(.+?)(?<=\S)\*\*(?!\*)""" + // 5 bold
            """|(?<!\w)__(?=\S)(.+?)(?<=\S)__(?!\w)""" + // 6 bold
            """|~~(?=\S)(.+?)(?<=\S)~~""" + // 7 strike
            """|(?<![\w*])\*(?=[^\s*])([^*\n]+?)(?<=\S)\*(?![\w*])""" + // 8 italic
            """|(?<!\w)_(?=[^\s_])([^_\n]+?)(?<=\S)_(?!\w)""" + // 9 italic
            """|(https?://[^\s<>()]+[^\s<>().,;:!?'"])""" + // 10 bare address
            """|\\([\\`*_{}\[\]()#+.!|~>-])""", // 11 a sign that means itself
    )

    /** Never throws: at worst the text shows as it came. */
    fun parse(md: String): List<MdBlock> = try {
        blocks(md)
    } catch (e: Exception) {
        listOf(MdBlock.Paragraph(listOf(Span(md))))
    } catch (e: StackOverflowError) {
        listOf(MdBlock.Paragraph(listOf(Span(md))))
    }

    private fun blocks(md: String): List<MdBlock> {
        val out = mutableListOf<MdBlock>()
        val lines = md.replace("\r\n", "\n").split('\n')
        val text = mutableListOf<String>()
        fun endText() {
            if (text.isNotEmpty()) out += MdBlock.Paragraph(inline(text.joinToString("\n") { it.trim() }))
            text.clear()
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val fence = FENCE.matchEntire(line)
            val heading = HEADING.matchEntire(line)
            val item = ITEM.matchEntire(line)
            when {
                fence != null -> {
                    endText()
                    val mark = fence.groupValues[1]
                    val code = mutableListOf<String>()
                    i++
                    // Still being written, or never closed: the rest is code.
                    while (i < lines.size && !(lines[i].trim().startsWith(mark) && lines[i].trim().all { it == mark[0] })) code += lines[i++]
                    out += MdBlock.Code(code.joinToString("\n").trimEnd())
                }
                line.isBlank() -> endText()
                heading != null -> {
                    endText()
                    out += MdBlock.Heading(heading.groupValues[1].length, inline(heading.groupValues[2]))
                }
                isRule(line) -> {
                    endText()
                    out += MdBlock.Rule
                }
                '|' in line && i + 1 < lines.size && '|' in lines[i + 1] && cells(lines[i + 1]).all { DIVIDER.matches(it) } -> {
                    endText()
                    val rows = mutableListOf(cells(line))
                    i += 2
                    while (i < lines.size && '|' in lines[i]) rows += cells(lines[i++])
                    val n = rows[0].size
                    out += MdBlock.Table(rows.map { r -> List(n) { c -> inline(r.getOrElse(c) { "" }) } })
                    continue
                }
                item != null -> {
                    endText()
                    val (indent, marker, rest) = item.destructured
                    val depth = (indent.replace("\t", "    ").length / 2).coerceAtMost(3)
                    val task = TASK.find(rest)
                    val sign = when {
                        task != null -> if (task.groupValues[1] == " ") "☐" else "☑"
                        marker[0].isDigit() -> marker.dropLast(1) + "."
                        else -> "•"
                    }
                    var body = if (task != null) rest.substring(task.range.last + 1) else rest
                    // Lines that go on under an item belong to it.
                    while (i + 1 < lines.size && lines[i + 1].startsWith("  ") && lines[i + 1].isNotBlank() && ITEM.matchEntire(lines[i + 1]) == null && FENCE.matchEntire(lines[i + 1]) == null) {
                        body += "\n" + lines[++i].trim()
                    }
                    out += MdBlock.Item(depth, sign, inline(body))
                }
                line.trimStart().startsWith(">") -> {
                    endText()
                    val quote = mutableListOf<String>()
                    while (i < lines.size && lines[i].trimStart().startsWith(">")) quote += lines[i++].trimStart().removePrefix(">").trim()
                    out += MdBlock.Quote(inline(quote.joinToString("\n").trim()))
                    continue
                }
                else -> text += line
            }
            i++
        }
        endText()
        return out
    }

    private fun isRule(line: String): Boolean {
        val marks = line.filterNot { it.isWhitespace() }
        return marks.length >= 3 && marks[0] in "-*_" && marks.all { it == marks[0] }
    }

    private fun cells(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split(Regex("""(?<!\\)\|""")).map { it.trim().replace("\\|", "|") }

    fun inline(s: String): List<Span> = spans(s, Span(""), 0).filter { it.text.isNotEmpty() }

    private fun spans(s: String, look: Span, depth: Int): List<Span> {
        val out = mutableListOf<Span>()
        var last = 0
        if (depth < 5) {
            for (m in INLINE.findAll(s)) {
                out += look.copy(text = s.substring(last, m.range.first))
                fun g(n: Int) = m.groups[n]?.value
                when {
                    g(1) != null -> out += look.copy(text = g(1)!!, code = true)
                    g(2) != null -> {
                        val url = (g(3) ?: g(4)).orEmpty()
                        out += spans(g(2)!!, if (safe(url)) look.copy(link = url) else look, depth + 1)
                    }
                    g(5) != null || g(6) != null -> out += spans((g(5) ?: g(6))!!, look.copy(bold = true), depth + 1)
                    g(7) != null -> out += spans(g(7)!!, look.copy(strike = true), depth + 1)
                    g(8) != null || g(9) != null -> out += spans((g(8) ?: g(9))!!, look.copy(italic = true), depth + 1)
                    g(11) != null -> out += look.copy(text = g(11)!!)
                    else -> out += look.copy(text = g(10)!!, link = look.link ?: g(10))
                }
                last = m.range.last + 1
            }
        }
        out += look.copy(text = s.substring(last))
        // neighbours that look the same are one
        return out.fold(mutableListOf()) { all, x ->
            val prev = all.lastOrNull()
            if (prev != null && prev.copy(text = "") == x.copy(text = "")) all[all.size - 1] = prev.copy(text = prev.text + x.text) else all += x
            all
        }
    }

    /** Nothing but the web and mail opens from a chat, so a reply can't start other apps or read files. */
    fun safe(url: String) = Regex("""^(https?://|mailto:).+""", RegexOption.IGNORE_CASE).matches(url)
}
