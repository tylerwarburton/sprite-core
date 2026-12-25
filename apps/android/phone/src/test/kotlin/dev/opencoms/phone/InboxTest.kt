package dev.opencoms.phone

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.AnswerBody
import dev.opencoms.protocol.AskBody
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.Emotions
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.Types
import dev.opencoms.protocol.Ulid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InboxTest {
    @get:Rule val dir = TemporaryFolder()
    private val file by lazy { File(dir.root, "messages.json") }
    private fun open() = Inbox(file, CoroutineScope(Dispatchers.Unconfined))
    private fun from(agent: String, id: String, text: String = "Done.") = ChatItem(id, agent, false, text, "computer", reply = Emotions.reply(text))

    @Test fun `messages are still there after the app was closed`() {
        val a = open()
        a.add(from("pc:claude", "1", "All set.").copy(attachments = listOf(Attachment(kind = "image"))), unread = true)
        a.add(from("pc:openclaw", "2").copy(kind = InboxKind.TASK_DONE))
        a.showPart(from("pc:claude", ChatItem.PART + "x"))
        a.add(from("pc:claude", "3"))

        val b = open()
        assertEquals(listOf("3", "2", "1"), b.items.value.map { it.id })
        assertEquals(listOf(true, true, false), b.items.value.map { it.read })
        assertEquals(InboxKind.TASK_DONE, b.items.value[1].kind)
        assertEquals("All set.", b.chats.value.first().reply?.text)
        assertEquals("image", b.chats.value.first().attachments.single().kind)
    }

    @Test fun `deleting everything leaves nothing on disk`() {
        val a = open()
        val dropped = mutableListOf<String>()
        a.onDropped = { old -> dropped += old.map { it.id } }
        a.add(from("pc:claude", "1"), unread = true)
        a.add(from("grok", "2"))
        File(file.path + ".unreadable").writeText("older messages")
        a.deleteAll()
        assertEquals(listOf("1", "2"), dropped)
        assertTrue(a.chats.value.isEmpty() && a.unread.value.isEmpty())
        assertFalse(File(file.path + ".unreadable").exists())
        assertTrue(open().chats.value.isEmpty())
        assertFalse("Done." in file.readText())
    }

    @Test fun `a message the relay repeats counts once`() {
        val a = open()
        assertTrue(a.add(from("pc:claude", "1"), unread = true))
        a.markRead("pc:claude")
        assertFalse(a.add(from("pc:claude", "1"), unread = true))
        assertEquals(1, a.items.value.size)
        assertTrue(a.items.value.single().read)
    }

    @Test fun `opening one AI leaves the others unread`() {
        val a = open()
        a.add(from("pc:claude", "1"), unread = true)
        a.add(from("pc:openclaw", "2"), unread = true)
        a.markRead("pc:claude")
        assertEquals(listOf("2"), a.items.value.filter { !it.read }.map { it.id })
    }

    @Test fun `the inbox holds what came while nobody looked, by day`() {
        val a = open()
        val noon = 1_800_014_400_000 // 2027-01-15 12:00 UTC
        a.add(from("pc:claude", "chat").copy(ts = noon))
        a.add(from("pc:claude", "missed").copy(ts = noon + 1), unread = true)
        a.add(from("pc:claude", "task").copy(ts = noon - 86_400_000, kind = InboxKind.TASK_DONE))
        fun ids(box: Inbox) = mailByDay(box.items.value, java.time.ZoneOffset.UTC).map { d -> d.second.map { it.id } }
        assertEquals("also after the app was closed", listOf(listOf("missed"), listOf("task")), ids(open()))
        a.markAllRead()
        assertTrue(a.items.value.all { it.read })
        assertEquals("a quick answer stays in its chat; what was missed stays after reading", listOf(listOf("missed"), listOf("task")), ids(a))
    }

    @Test fun `a preview shows words, not markdown`() = assertEquals("Done. All 14 pages are in the report.", preview("## Done. **All 14 pages** are in [the report](https://example.com)."))

    @Test fun `one message can be read or deleted by itself`() {
        val a = open()
        a.add(from("pc:claude", "1"), unread = true)
        a.add(from("pc:claude", "2"), unread = true)
        assertFalse("another one is still new", a.markItemRead("1"))
        assertTrue(a.markItemRead("2"))
        a.delete("1")
        assertEquals(listOf("2"), a.items.value.map { it.id })
    }

    /** What ask_me waits for. Said in the chat, on the phone or the watch, or tapped. */
    @Test fun `the next words answer an agent's question`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<OpenComsApp>()
        val hub = app.hub
        val server = okhttp3.mockwebserver.MockWebServer().apply { start() }
        val prefs = app.getSharedPreferences("opencoms_relay", android.content.Context.MODE_PRIVATE)
        try {
            prefs.edit().putString("url", server.url("/").toString().trimEnd('/')).putString("pair", "p_1").putString("token", "d_p_1.x").commit()
            fun ask(id: String) = hub.inbox.add(ChatItem(id, "pc:mcp:claude", false, "Book it?", "computer", kind = InboxKind.QUESTION, askedBy = "mcp:claude", ask = AskBody("q_$id", "Book it?", listOf("Yes", "No"), true, System.currentTimeMillis() + 60_000)), unread = true)
            suspend fun sent(): Envelope {
                val r = kotlinx.coroutines.withContext(Dispatchers.IO) { server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS) }!!
                return Envelope.decode(r.body.readByteArray())
            }
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("{}"))
            ask("1")
            hub.sendFromPhone("pc:mcp:claude", "yes.")
            val first = sent()
            assertEquals(Types.ANSWER to "mcp:claude", first.type to first.agent)
            assertEquals(AnswerBody("q_1", choice = "Yes"), first.bodyAs<AnswerBody>())
            withTimeout(10_000) { hub.inbox.chats.first { list -> list.any { it.id == "1" && it.answer == "Yes" } } }
            withTimeout(10_000) { hub.inbox.items.first { list -> list.all { it.read } } }

            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("{}"))
            ask("2")
            hub.sendFromPhone("pc:mcp:claude", "Only if it's under 200")
            assertEquals(AnswerBody("q_2", text = "Only if it's under 200"), sent().bodyAs<AnswerBody>())
        } finally {
            prefs.edit().clear().commit()
            server.shutdown()
        }
    }

    @Test fun `a busy AI doesn't push out another's messages`() {
        val a = open()
        val dropped = mutableListOf<String>()
        a.onDropped = { list -> dropped += list.map { it.id } }
        a.add(from("pc:openclaw", "first"))
        repeat(Inbox.KEEP + 5) { a.add(from("pc:claude", "$it")) }
        assertEquals(Inbox.KEEP, a.items.value.count { it.contactId == "pc:claude" })
        assertEquals("${Inbox.KEEP + 4}", a.items.value.first().id)
        assertEquals("first", a.items.value.last().id)
        assertEquals(listOf("0", "1", "2", "3", "4"), dropped)
    }

    @Test fun `a file from a newer version still opens, a broken one is kept aside`() {
        file.writeText("""{"items":[{"id":"1","agent":"pc:claude","fromUser":false,"text":"Hi","origin":"computer","ts":5,"kind":"SONG","files":[1]}],"later":true}""")
        assertEquals("Hi", open().items.value.single().text)
        file.writeText("{nope")
        assertTrue(open().items.value.isEmpty())
        assertEquals("{nope", File(file.path + ".unreadable").readText())
    }

    @Test fun `an answer that took a while is a finished task`() {
        val now = 1_800_000_000_000
        assertEquals(InboxKind.REPLY, Inbox.kindOf(Ulid.next(now - 5_000), now))
        assertEquals(InboxKind.TASK_DONE, Inbox.kindOf(Ulid.next(now - 5 * 60_000), now))
        assertEquals(InboxKind.NOTE, Inbox.kindOf(null, now))
        assertEquals(InboxKind.REPLY, Inbox.kindOf("something else", now))
    }

    /** Ask, leave the app, get a notification, open the chat: read, and the notification is gone. */
    @Test fun `an answer nobody sees is announced until its chat is opened`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<OpenComsApp>()
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val shown = shadowOf(app.getSystemService(NotificationManager::class.java))
        val hub = app.hub

        hub.onShown(Hub.DEMO)
        hub.sendFromPhone(Hub.DEMO, "hello")
        withTimeout(20_000) { hub.inbox.items.first { it.size == 1 } }
        assertTrue(hub.inbox.items.value.single().read)
        assertEquals(0, shown.size())

        hub.onHidden(Hub.DEMO)
        hub.sendFromPhone(Hub.DEMO, "and again")
        withTimeout(20_000) { hub.inbox.items.first { list -> list.any { !it.read } } }
        withTimeout(20_000) { while (shown.size() == 0) kotlinx.coroutines.delay(20) }

        hub.onShown(Hub.DEMO)
        withTimeout(20_000) { hub.inbox.items.first { list -> list.all { it.read } } }
        assertEquals(0, shown.size())
    }

    @Test fun `the watch hears about a long task the phone asked for, but not a quick answer`() {
        assertTrue(Hub.answerGoesToWatch(askedOnWatch = false, quiet = true))
        assertFalse(Hub.answerGoesToWatch(askedOnWatch = false, quiet = false))
        assertTrue(Hub.answerGoesToWatch(askedOnWatch = true, quiet = false))
        assertTrue(Hub.answerGoesToWatch(askedOnWatch = null, quiet = false))
    }

    @Test fun `a picture stays in the chat, and a real AI out of reach never gets a made-up answer`() = runBlocking {
        val hub = ApplicationProvider.getApplicationContext<OpenComsApp>().hub
        hub.sendFromPhone("pc:claude", "", listOf(Attachment("image", id = "01JFAAAAAAAAAAAAAAAAAAAAG0", name = "a.jpg", size = 3)))
        val chat = withTimeout(20_000) { hub.items.first { list -> list.any { it.agent == "pc:claude" && !it.fromUser } } }.filter { it.agent == "pc:claude" }
        assertEquals("a.jpg", chat.first().attachments.single().name)
        assertTrue(chat.last().text, chat.last().text.startsWith("**Your computer isn't answering.**"))
    }
}
