package dev.opencoms.phone

import dev.opencoms.protocol.Attachment
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyTest {
    private val answer = ChatItem("1", "pc:claude", false, "A bad answer", "computer")

    @Test fun aReportHoldsOnlyTheAnswerAndWhatThePersonAdded() {
        assertEquals(
            """{"agent":"claude","reason":"harmful","text":"A bad answer","note":"Why","app":"$versionLabel"}""",
            reportBody(answer, "claude", ReportReason.HARMFUL, " Why "),
        )
        val picture = answer.copy(text = "", attachments = listOf(Attachment(kind = "image", name = "cat.png")))
        assertTrue("[image: cat.png]" in reportBody(picture, "claude", ReportReason.OTHER, ""))
    }

    @Test fun aReportGoesToTheRelay() = runBlocking {
        val server = MockWebServer().apply { start() }
        val url = server.url("/").toString().trimEnd('/')
        server.enqueue(MockResponse().setResponseCode(201))
        server.enqueue(MockResponse().setResponseCode(429))
        val body = reportBody(answer, "claude", ReportReason.WRONG, "")
        assertTrue(sendReport(body, url).isSuccess)
        val got = server.takeRequest()
        assertEquals("/v0/reports", got.path)
        assertEquals(body, got.body.readUtf8())
        assertFalse(sendReport(body, url).isSuccess)
        server.shutdown()
    }
}
