package dev.opencoms.phone

import dev.opencoms.protocol.AboutBody
import dev.opencoms.protocol.SignInInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupReportTest {
    private val claude = AgentSetup("pc:claude", "Claude", "through the computer, with the plan", model = "Opus 5", permission = "ask", signIn = "ok")
    private val fine = SetupReport(
        relay = RelayState.ONLINE, reach = ComputerReach.READY, agents = listOf(claude), listener = "OpenAI", phoneVersion = "0.1.5",
        watches = listOf(Watch("w", "Galaxy Watch8", WatchLink.NEARBY, WatchVersion.Is(AboutBody("0.1.5")))),
    )

    @Test fun aGoodSetupHasNothingToLookAt() = assertEquals(emptyList<String>(), fine.problems())

    @Test fun oneWithoutAComputerIsFineToo() =
        assertEquals(emptyList<String>(), SetupReport(agents = listOf(claude.copy(id = "claude", signIn = null)), reach = ComputerReach.SILENT, secure = false).problems())

    private fun only(r: SetupReport, words: String) {
        val p = r.problems()
        assertTrue(p.toString(), p.size == 1 && words in p[0])
    }

    @Test fun saysWhatIsPlainlyWrong() {
        only(fine.copy(notifications = false), "Notifications are off")
        only(fine.copy(muted = listOf("Needs your OK")), "\"Needs your OK\"")
        only(fine.copy(backgroundData = false), "background data")
        only(fine.copy(reach = ComputerReach.SILENT), "isn't answering")
        only(fine.copy(control = false), "scans a new code")
        only(fine.copy(listener = null), "speech into text")
        only(fine.copy(listener = null, watches = emptyList(), hearsAlone = false), "no speech recognition of its own")
        assertEquals(emptyList<String>(), fine.copy(listener = null, watches = emptyList()).problems())
        only(fine.copy(speaksAlone = false), "Android's own voice")
        only(fine.copy(phoneVersion = "0.1.6"), "Galaxy Watch8 has version 0.1.5")
        only(fine.copy(agents = listOf(claude.copy(signIn = SignInInfo.ENDED))), "Claude is signed out")
        only(fine.copy(agents = listOf(claude.copy(model = "opus-3", modelGone = true))), "opus-3 isn't on the computer's list")
        only(fine.copy(agents = listOf(claude.copy(cantAsk = true))), "forbids it to ask")
        only(fine.copy(agents = listOf(claude.copy(voiceGone = "OpenAI"))), "isn't connected any more")
        only(fine.copy(fullScreen = false, agents = listOf(claude.copy(rings = true))), "small pop-up")
        // Nobody rings, so it doesn't matter.
        assertEquals(emptyList<String>(), fine.copy(fullScreen = false).problems())
    }
}
