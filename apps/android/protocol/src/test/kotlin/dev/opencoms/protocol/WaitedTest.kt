package dev.opencoms.protocol

import kotlin.test.Test
import kotlin.test.assertEquals

class WaitedTest {
    @Test fun aLongWaitShowsItsTime() {
        assertEquals("Thinking", withWait("Thinking", 9_900))
        assertEquals("Running a command 0:10", withWait("running a command", 10_000))
        assertEquals("Searching the web 5:43", withWait("searching the web", 343_700))
        assertEquals("Thinking", withWait("Thinking", -5_000))
    }
}
