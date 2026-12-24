package dev.opencoms.phone

import dev.opencoms.protocol.AboutBody
import dev.opencoms.protocol.AppRelease
import dev.opencoms.protocol.SetupStateBody
import dev.opencoms.protocol.SetupUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UpdatesTest {
    @Test fun `the Google Play build sends people to Google Play for the watch app`() {
        assertEquals("https://play.google.com/store/apps/details?id=${BuildConfig.APPLICATION_ID}", watchAppPage(play = true))
        assertEquals("docs/INSTALL.md", watchAppPage(play = false).substringAfterLast("wgjjcl/"))
    }

    private val base = "https://github.com/tylerwarburton/sprite-core/releases/download/opencoms-v0.1.120/"
    private val sha = "a".repeat(64)
    private fun json(url: String = base + "phone.apk", hash: String = sha) =
        """{"version":"0.1.120","build":120,"phone":{"url":"$url","sha256":"$hash","size":10},"watch":{"url":"${base}watch.apk","sha256":"$sha","size":10},"later":1}"""

    @Test fun readsOnlyReleasesOfThisProject() {
        assertNotNull(AppRelease.parse(json()))
        assertNotNull(AppRelease.parse(json(url = "https://github.com/tylerwarburton/OpenComs/releases/download/opencoms-v0.1.120/phone.apk")))
        assertNull(AppRelease.parse(json(url = "https://github.com/tylerwarburton/OpenComs-x/releases/download/x/phone.apk")))
        assertNull(AppRelease.parse(json(url = "https://github.com/someone/else/releases/download/x/phone.apk")))
        assertNull(AppRelease.parse(json(url = base + "../../../../../else/phone.apk")))
        assertNull(AppRelease.parse(json(url = "http://github.com/tylerwarburton/sprite-core/releases/download/x.apk")))
        assertNull(AppRelease.parse(json(hash = "")))
        assertNull(AppRelease.parse("<html>not found</html>"))
    }

    @Test fun offersOnlyNewerPhoneApps() {
        val r = AppRelease.parse(json())
        assertEquals(PartState.UPDATE, phoneStatus("0.1.119", 119, r).state)
        assertEquals(PartState.GOOD, phoneStatus("0.1.120", 120, r).state)
        assertEquals(PartState.GOOD, phoneStatus("0.1.121", 121, r).state)
        assertEquals(PartState.GOOD, phoneStatus("0.1.119", 119, null).state)
    }

    @Test fun saysWhenTheWatchDoesNotMatch() {
        fun s(v: WatchVersion, link: WatchLink = WatchLink.NEARBY) = watchStatus(Watch("w", "Watch", link, v), "0.1.120", 120).state
        assertEquals(PartState.UPDATE, s(WatchVersion.TooOld))
        assertEquals(PartState.UPDATE, s(WatchVersion.Is(AboutBody("0.1.97", 97))))
        assertEquals(PartState.GOOD, s(WatchVersion.Is(AboutBody("0.1.120", 120))))
        assertEquals(PartState.PROBLEM, s(WatchVersion.Is(AboutBody("0.1.121", 121))))
        assertEquals(PartState.UNKNOWN, s(WatchVersion.Asking, WatchLink.NO_APP))
        assertEquals("Not connected", watchStatus(Watch("w", "Watch", WatchLink.LOST, WatchVersion.NoAnswer), "0.1.120", 120).detail)
        // Silence doesn't make it an old version.
        assertEquals(PartState.UNKNOWN, s(WatchVersion.NoAnswer, WatchLink.SILENT))
    }

    @Test fun saysHowTheComputerIsDoing() {
        fun s(u: SetupUpdate?, reach: ComputerReach = ComputerReach.READY) =
            computerStatus(RelayState.ONLINE, reach, SetupStateBody("s", "ok", "0.1.2", update = u))!!
        assertEquals(PartState.GOOD, s(SetupUpdate("current")).state)
        assertEquals("0.1.3 goes in at the next pause", s(SetupUpdate("waiting", "0.1.3")).note)
        assertEquals(PartState.BUSY, s(SetupUpdate("updating", "0.1.3")).state)
        assertEquals("0.1.3 didn't work: it didn't connect", s(SetupUpdate("failed", "0.1.3", "it didn't connect")).note)
        // no word about updates: show the version and promise nothing
        assertEquals(PartStatus(PartState.UNKNOWN, "Version 0.1.2"), s(null))
        assertEquals(PartState.PROBLEM, s(null, ComputerReach.OLD).state)
        assertNull(computerStatus(RelayState.UNPAIRED, ComputerReach.WAITING, null))
    }
}
