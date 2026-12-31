package dev.opencoms.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test fun theWatchFaceHasItsOwnActions() {
        val face = quick.copy(id = "face1", preset = ButtonActions.OPEN, face = true)
        assertEquals(ButtonActions.OPEN, ButtonChoices().of(face))
        assertEquals(ButtonActions.NORMAL, ButtonChoices(mapOf("face1" to ButtonActions.NEXT)).of(face))
        assertEquals(ButtonActions.NORMAL, ButtonChoices(mapOf("quick" to ButtonActions.OPEN)).of(quick))
    }

    /** A watch with an older version doesn't say [WatchButton.face]. */
    @Test fun olderWatchesStillWork() {
        val old = Protocol.json.decodeFromString(WatchButtons.serializer(), """{"buttons":[{"id":"quick","name":"Middle button","preset":"talk"}]}""")
        assertEquals(false, old.buttons.single().face)
        assertEquals(ButtonActions.TALK, ButtonChoices().of(old.buttons.single()))
    }

    /** The app and the guide give the same commands. */
    @Test fun theGuideHasTheSameCommands() {
        val guide = java.io.File("../../../docs/INSTALL.md").readText()
        assertTrue(ButtonSetup.COMMAND in guide)
        assertTrue(ButtonSetup.UNDO in guide)
    }
}
