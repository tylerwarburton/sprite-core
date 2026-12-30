package dev.opencoms.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneOffset

class LogBookTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun staysSmallAndKeepsTheNewest() {
        val book = LogBook(tmp.newFolder(), most = 1_000)
        repeat(500) { book.add('I', "T", "line number $it") }
        val text = book.read()
        assertTrue(text.length < 2_200)
        assertTrue("line number 499" in text)
        assertFalse("line number 1\n" in text)
        book.clear()
        assertTrue(book.isEmpty)
        assertEquals("", book.read())
    }

    @Test fun aNewStartGoesOnWhereTheLastOneStopped() {
        val dir = tmp.newFolder()
        LogBook(dir).add('I', "T", "before")
        LogBook(dir).add('I', "T", "after")
        assertEquals(2, LogBook(dir).read().lines().count { it.isNotEmpty() })
    }

    @Test fun phoneAndWatchBecomeOneStory() {
        val phone = LogBook(tmp.newFolder())
        val watch = LogBook(tmp.newFolder())
        watch.add('I', "Voice", "pressed", 1_798_485_678_000)
        phone.add('W', "Voice", "no answer\njava.io.IOException: gone\n\tat a.b(C.kt:1)", 1_798_485_679_500)
        watch.add('I', "Voice", "let go", 1_798_485_680_000)
        assertEquals(
            """
            12-28 19:21:18.000  watch  I Voice: pressed
            12-28 19:21:19.500  phone  W Voice: no answer
            	java.io.IOException: gone
            		at a.b(C.kt:1)
            12-28 19:21:20.000  watch  I Voice: let go
            """.trimIndent() + "\n",
            LogBook.merge(mapOf("phone" to phone.read(), "watch" to watch.read()), ZoneOffset.UTC),
        )
    }

    @Test fun messagesAndKeysStayOut() {
        val out = LogBook.scrub(
            """
            Unexpected JSON token at offset 5: Expected end of the object at path: ${'$'}
            JSON input: {"text":"my private words
            and more of them"}
            	at kotlinx.serialization.json.Json.decode(Json.kt:1)
            """.trimIndent(),
        )
        assertFalse("private" in out || "more of them" in out)
        assertTrue("offset 5" in out && "Json.kt:1" in out)
        val secrets = listOf(
            "opencoms://pair?r=x&p=p_1&c=123456" to "123456",
            "wss://relay/v0/ws?token=d_abc.def123456" to "def123456",
            "Authorization: Bearer abcdef-ghi" to "abcdef-ghi",
            "xi-api-key: 0123456789abcdef" to "0123456789abcdef",
            """{"api_key":"hunter22222"}""" to "hunter22222",
            "sk-proj-abcdefghijklmnopqrst was refused" to "abcdefghijklmnopqrst",
            "https://relay/mcp/p_1/verysecret" to "verysecret",
            "got 9f8e7d6c5b4a39281706f5e4d3c2b1a0 back" to "9f8e7d6c",
            "signed in as someone@example.com" to "someone",
        )
        for ((text, secret) in secrets) assertFalse(LogBook.scrub(text), secret in LogBook.scrub(text))
    }

    @Test fun takesOutTheEntriesOfOneTag() {
        val log = "1798485678000 I Voice: a\n1798485679000 I Mine: x: 1\n1798485679001 W Voice: b\n\tat Mine: no\n1798485679002 I Mine: y\n"
        val (found, rest) = LogBook.lift("Mine", log)
        assertEquals(listOf("x: 1", "y"), found)
        assertEquals("1798485678000 I Voice: a\n1798485679001 W Voice: b\n\tat Mine: no\n", rest)
    }

    @Test fun ordinaryLinesStayAsTheyAre() {
        for (line in listOf(
            "01KDJ6Z8Q2W3E4R5T6Y7V8X9Z0 final +5321ms",
            "phone speech to text failed: HTTP 401, code: quota_exceeded",
            "\tat dev.opencoms.phone.VoiceChannelService\$listen\$2.invokeSuspend(VoiceChannelService.kt:79)",
            "Unable to resolve host \"api.elevenlabs.io\": No address associated with hostname",
        )) assertEquals(line, LogBook.scrub(line))
    }
}
