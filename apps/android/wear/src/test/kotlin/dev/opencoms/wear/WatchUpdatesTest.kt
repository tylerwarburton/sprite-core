package dev.opencoms.wear

import dev.opencoms.protocol.AppFile
import dev.opencoms.protocol.AppRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchUpdatesTest {
    private val file = AppFile("https://example.invalid/watch.apk", "0".repeat(64), 10)
    private val release = AppRelease("0.1.120", 120, file, file)

    @Test fun offersOnlyANewerApp() {
        assertEquals("Update to 0.1.120", updateLabel(UpdateStep.Idle, release, 119))
        assertNull(updateLabel(UpdateStep.Idle, release, 120))
        assertNull(updateLabel(UpdateStep.Idle, release, 121))
        assertNull(updateLabel(UpdateStep.Idle, null, 119))
        assertEquals("Update to 0.1.120", updateLabel(UpdateStep.Failed("no"), release, 119))
        assertEquals("Downloading 42%", updateLabel(UpdateStep.Downloading(0.425f), release, 119))
        assertEquals("Installing…", updateLabel(UpdateStep.Installing, release, 119))
    }
}
