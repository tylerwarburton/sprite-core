package dev.opencoms.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OpenWireTest {
    private fun there(r: OpenRequest) = OpenRequest.fromLink(r.link)

    @Test fun linksComeBackTheSame() {
        for (r in listOf(OpenRequest("", chat = "pc:openclaw:ronnie & co"), OpenRequest("", chat = "pc:claude", app = true), OpenRequest("", ask = "a=1&b"))) assertEquals(r, there(r))
    }

    @Test fun otherLinksAreIgnored() {
        for (l in listOf(null, "", "opencoms://pair?r=1", "opencoms://open", "opencoms://open?", "opencoms://open?chat=", "opencoms://open?chat=%", "opencoms://opener?chat=a", "https://open?chat=a")) assertNull(OpenRequest.fromLink(l), "$l")
    }
}
