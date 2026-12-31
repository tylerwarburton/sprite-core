package dev.opencoms.phone

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.DeviceDoBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AddConnectionFilledTest {
    @get:Rule val rule = createComposeRule()
    private val hub = ApplicationProvider.getApplicationContext<OpenComsApp>().hub

    private fun warnings() = rule.onAllNodesWithText("filled this in", substring = true).fetchSemanticsNodes().size

    @Test fun `shows who filled it in and the whole address, until the person changes it`() {
        val filled = DeviceDoBody("m", "open", page = "connect", url = "https://mcp.example.com/mcp", name = "notes", header = "X-API-Key")
        rule.setContent { OpenComsTheme { AddConnection(hub, "claude-code", filled) {} } }
        rule.onNodeWithContentDescription("Name").assertTextContains("notes")
        rule.onNodeWithContentDescription("Web address").assertTextContains("https://mcp.example.com/mcp")
        rule.onNodeWithContentDescription("Header, like X-API-Key").assertTextContains("X-API-Key")
        assertEquals(1, warnings())
        rule.onNodeWithContentDescription("Web address").performTextReplacement("https://other.example.com")
        assertEquals("their own address now", 0, warnings())
    }

    @Test fun `the page is empty without it, and only the hub knows what an agent filled in`() {
        rule.setContent { OpenComsTheme { AddConnection(hub, "claude-code") {} } }
        assertEquals(0, warnings())
        assertNull(hub.filledIn(null))
        assertNull("another app can open the page, but not fill it in", hub.filledIn("made-up"))
    }
}
