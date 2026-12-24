package dev.opencoms.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class ButtonWireTest {
    private val quick = WatchButton("quick", "Middle button", 0f, "Samsung shortcut", ButtonActions.TALK)

    @Test fun presetUntilChosen() {
        assertEquals(ButtonActions.TALK, ButtonChoices().of(quick))
        assertEquals(ButtonActions.NEXT, ButtonChoices(mapOf("quick" to ButtonActions.NEXT)).of(quick))
    }

    @Test fun homeStaysHomeAndUnknownActionsDoNothing() {
        assertEquals(ButtonActions.NORMAL, ButtonChoices(mapOf("quick" to ButtonActions.TALK)).of(quick.copy(fixed = true)))
        assertEquals(ButtonActions.NORMAL, ButtonChoices(mapOf("quick" to "from-the-future")).of(quick))
    }
}
