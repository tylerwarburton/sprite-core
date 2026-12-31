package dev.opencoms.protocol

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NewChatTest {
    private val words = Protocol.json.parseToJsonElement(File(System.getProperty("fixtures.dir") ?: "../../../packages/protocol/fixtures", "new-chat.json").readText()).jsonObject
    private fun list(name: String) = words[name]!!.jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun hearsWhoAsksForIt() {
        assertEquals(emptyList(), list("yes").filterNot(NewChat::isAsked))
        assertTrue(NewChat.isAsked(NewChat.WORDS))
    }

    @Test
    fun leavesTheRestToTheAgent() = assertEquals(emptyList(), list("no").filter(NewChat::isAsked))
}
