package dev.opencoms.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpenWireTest {
    private fun there(r: OpenRequest) = OpenRequest.fromLink(r.link)

    @Test fun linksComeBackTheSame() {
        for (r in listOf(OpenRequest("", chat = "pc:openclaw:ronnie & co"), OpenRequest("", chat = "pc:claude", app = true), OpenRequest("", ask = "a=1&b"))) assertEquals(r, there(r))
    }

    @Test fun onlyWebPagesOpen() {
        for (l in listOf("https://example.com/a?b=1#c", "HTTP://example.com")) assertTrue(OpenWire.isWeb(l), l)
        for (l in listOf("", "example.com", "https://", "javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/a", "tel:123", "opencoms://open?chat=a")) assertFalse(OpenWire.isWeb(l), l)
        assertEquals("https://example.com", OpenRequest("", url = "https://example.com").link)
    }

    @Test fun otherLinksAreIgnored() {
        for (l in listOf(null, "", "opencoms://pair?r=1", "opencoms://open", "opencoms://open?", "opencoms://open?chat=", "opencoms://open?chat=%", "opencoms://opener?chat=a", "https://open?chat=a")) assertNull(OpenRequest.fromLink(l), "$l")
    }
}
