package dev.opencoms.wear

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneFinderTest {
    private var listed: String? = null
    private var nearby = listOf<String>()
    private var near = true
    private val asked = mutableListOf<String>()
    private val wifi = mutableListOf<Boolean>()

    private fun TestScope.finder() = PhoneFinder(backgroundScope, { listed?.let { PhoneFinder.Listed(it, near) } }, { nearby }, { asked += it }, { wifi += it }, { currentTime })
    private fun TestScope.after(ms: Long) { advanceTimeBy(ms); runCurrent() }

    @Test fun aPhoneListedLateIsStillFound() = runTest {
        val f = finder()
        f.open(); runCurrent()
        assertEquals(PhoneLink.UNKNOWN, f.link.value)
        after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.NONE, f.link.value)
        listed = "flip"; after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        assertEquals("flip", f.node())
        // its agents are asked for once, not at every look
        after(PhoneFinder.CALM_MS * 3)
        assertEquals(listOf("flip"), asked)
    }

    @Test fun aPhoneThatIsNeverListedCountsWhenItAnswers() = runTest {
        val f = finder()
        nearby = listOf("flip")
        f.open(); runCurrent()
        assertEquals(listOf("flip"), asked)
        f.onHeard("flip")
        after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        assertEquals("flip", f.node())
        // out of reach: nothing can be sent there, whatever it said before
        nearby = emptyList()
        assertNull(f.node())
        assertEquals(PhoneLink.NONE, f.link.value)
    }

    @Test fun aPhoneWithoutOpenComsStaysSilent() = runTest {
        val f = finder()
        nearby = listOf("other")
        f.open(); after(PhoneFinder.LOOK_MS * 2)
        assertEquals(PhoneLink.NONE, f.link.value)
        assertNull(f.node())
    }

    @Test fun aPhoneThatLeavesIsNoticed() = runTest {
        val f = finder()
        listed = "flip"
        f.open(); runCurrent()
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        listed = null
        after(PhoneFinder.CALM_MS + PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.NONE, f.link.value)
    }

    @Test fun wifiIsOnOnlyWhileBluetoothIsGone() = runTest {
        val f = finder()
        listed = "flip"
        f.open(); runCurrent()
        assertEquals(emptyList<Boolean>(), wifi)
        listed = null; after(PhoneFinder.CALM_MS + PhoneFinder.LOOK_MS)
        assertEquals(listOf(true), wifi)
        // the phone is there again, over the internet: that still needs Wi-Fi
        listed = "flip"; near = false; after(PhoneFinder.LOOK_MS)
        assertEquals(PhoneLink.CONNECTED, f.link.value)
        assertEquals(listOf(true), wifi)
        near = true; after(PhoneFinder.CALM_MS)
        assertEquals(listOf(true, false), wifi)
        near = false; after(PhoneFinder.CALM_MS); f.close(); after(60_000)
        assertEquals(listOf(true, false, true, false), wifi)
    }

    @Test fun closedMeansNoMoreLooking() = runTest {
        val f = finder()
        nearby = listOf("flip")
        f.open(); runCurrent(); f.close()
        after(60_000)
        assertEquals(1, asked.size)
    }
}
