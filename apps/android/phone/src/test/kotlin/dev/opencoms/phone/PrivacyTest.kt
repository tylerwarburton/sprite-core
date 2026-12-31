package dev.opencoms.phone

import android.content.pm.PackageManager
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.Attachment
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoReportsTest {
    /** The policy says the app has no analytics. The voice library would add its own through the manifest. */
    @Test fun noLibraryReportsWhatPeopleDo() {
        val app = RuntimeEnvironment.getApplication()
        val parts = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PROVIDERS).providers.orEmpty().map { it.name }
        assertTrue("androidx.core.content.FileProvider" in parts)
        assertEquals(emptyList<String>(), parts.filter { "Telemetry" in it || "analytics" in it.lowercase() })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PolicyLinkTest {
    @get:Rule val rule = createComposeRule()

    /** Google Play wants the policy inside the app. */
    @Test fun thePrivacyPageOpensThePolicy() {
        val app = ApplicationProvider.getApplicationContext<OpenComsApp>()
        // Like the other screen tests: the clock only moves when told to, or the test waits for it forever.
        rule.mainClock.autoAdvance = false
        rule.setContent { OpenComsTheme { PrivacyScreen(app.hub, onBack = {}) } }
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Privacy policy").performClick()
        rule.mainClock.advanceTimeBy(500)
        val opened = generateSequence { shadowOf(app).nextStartedActivity }.mapNotNull { it.dataString }.toList()
        assertEquals(listOf("https://opencoms.app/privacy/"), opened)
    }
}
