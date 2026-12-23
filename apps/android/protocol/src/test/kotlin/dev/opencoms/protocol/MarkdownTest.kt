package dev.opencoms.protocol

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MarkdownTest {
    private fun p(vararg s: Span) = MdBlock.Paragraph(s.toList())

    @Test fun blocks() {
        val md = "Too much **water**.\nLess.\n\n## Plan ##\n- one\n  more\n  - two\n1) three\n- [x] done\n> quote\n> more\n---\n```kt\nval a = \"**b**\"\n```\nEnd"
        assertEquals(
            listOf(
                p(Span("Too much "), Span("water", bold = true), Span(".\nLess.")),
                MdBlock.Heading(2, listOf(Span("Plan"))),
                MdBlock.Item(0, "•", listOf(Span("one\nmore"))),
                MdBlock.Item(1, "•", listOf(Span("two"))),
                MdBlock.Item(0, "1.", listOf(Span("three"))),
                MdBlock.Item(0, "☑", listOf(Span("done"))),
                MdBlock.Quote(listOf(Span("quote\nmore"))),
                MdBlock.Rule,
                MdBlock.Code("val a = \"**b**\""),
                p(Span("End")),
            ),
            Markdown.parse(md),
        )
    }

    @Test fun tables() {
        val t = Markdown.parse("| Week | Water |\n|:--|--:|\n| 1 | **None** |\n| 2 |\nafter").first() as MdBlock.Table
        assertEquals(listOf(listOf("Week", "Water"), listOf("1", "None"), listOf("2", "")), t.rows.map { r -> r.map { c -> c.joinToString("") { it.text } } })
        assertEquals(1, Markdown.parse("a | b is not a table").size)
    }

    @Test fun inline() {
        assertEquals(listOf(Span("a "), Span("b ", bold = true), Span("c", bold = true, italic = true)), Markdown.inline("a **b *c***"))
        assertEquals(listOf(Span("2 * 3 * 4, snake_case_name, 5*6*7")), Markdown.inline("2 * 3 * 4, snake_case_name, 5*6*7"))
        assertEquals(listOf(Span("x_y", code = true), Span(" and "), Span("it", italic = true)), Markdown.inline("`x_y` and _it_"))
        assertEquals(listOf(Span("not *this*")), Markdown.inline("not \\*this\\*"))
        assertEquals(listOf(Span("See "), Span("https://a.b/c", link = "https://a.b/c"), Span(".")), Markdown.inline("See https://a.b/c."))
    }

    @Test fun onlyWebAndMailLinksOpen() {
        assertEquals(listOf(Span("docs", link = "https://x.y/a_(b)")), Markdown.inline("[docs](https://x.y/a_(b))"))
        for (bad in listOf("file:///sdcard/x", "intent://x#Intent;end", "javascript:alert(1)", "opencoms://pair?x", "/etc/passwd")) {
            assertEquals(listOf(Span("tap")), Markdown.inline("[tap]($bad)"), bad)
        }
    }

    /** Replies are cut at any point while they stream, and an AI can write anything. */
    @Test fun neverFailsOrHangs() {
        val md = "# A\n**b `c\n| x | y |\n|--|--|\n| 1 |\n```\ncode\n- [ ] [l](u\n~~~"
        for (n in 0..md.length) Markdown.parse(md.take(n))
        val t0 = System.nanoTime()
        for (s in listOf("*", "_", "[", "**a", "`", "(", "|", "> ", "~~", "[a](", "- ", "|-", "[a](b(c)", "[x](https://a.b/" + "y")) assertTrue(Markdown.parse(s.repeat(4000)).isNotEmpty(), s)
        // a long address is still an address
        assertEquals("https://a.b/" + "y".repeat(9000), Markdown.inline("[x](https://a.b/${"y".repeat(9000)})").single().link)
        assertTrue((System.nanoTime() - t0) / 1e9 < 10)
    }
}
