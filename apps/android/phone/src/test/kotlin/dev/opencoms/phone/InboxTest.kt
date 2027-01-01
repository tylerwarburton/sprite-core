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
import org.junit.Assert.assertNull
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
    @get:Rule val stopHub = StopHub()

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

    @Test fun `the answer to a message that the watch sends again is found`() {
        val a = open()
        a.add(ChatItem("q1", "pc:claude", true, "Will it rain?", "watch"))
        a.showPart(ChatItem(ChatItem.PART + "q1", "pc:claude", false, "It", "computer", reply = Emotions.reply("It", replyTo = "q1")))
        assertNull(a.chats.value.answerTo("q1"))
        a.add(ChatItem("a1", "pc:claude", false, "It rains.", "computer", reply = Emotions.reply("It rains.", replyTo = "q1")))
        assertEquals("a1", a.chats.value.answerTo("q1")?.id)
        assertNull(a.chats.value.answerTo("q2"))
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

    @Test fun `a new chat begins where the last message ended, and the old one stays`() {
        val a = open()
        fun mine(id: String) = ChatItem(id, "grok", true, id, "phone")
        a.add(mine("slow")); a.add(mine("old")); a.add(from("claude", "other"))
        a.add(from("grok", "started"))
        a.startOver("grok", "t_1")
        assertTrue(a.chats.value.thisChat("grok").isEmpty())
        a.add(mine("new"))
        // The relay may say it again, much later.
        a.startOver("grok", "t_1")
        a.add(ChatItem("late", "grok", false, "Done.", "phone", reply = Emotions.reply("Done.", replyTo = "slow")))
        a.add(ChatItem("answer", "grok", false, "Yes.", "phone", reply = Emotions.reply("Yes.", replyTo = "new")))
        fun now(box: Inbox) = box.chats.value.thisChat("grok").map { it.id }
        assertEquals(listOf("new", "answer"), now(a))
        assertEquals("others go on", listOf("other"), a.chats.value.thisChat("claude").map { it.id })
        a.delete("started")
        a.startOver("grok", "t_1") // changes nothing, but saves at once: deleting saves in the background
        assertEquals("deleting the message above the line keeps the line", listOf("new", "answer"), now(open()))
        assertEquals(6, open().chats.value.size)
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

    @Test fun `what is read here stops waiting on the watch, told once`() {
        val a = open()
        val told = mutableListOf<List<String>>()
        a.onRead = { told += it }
        a.add(from("pc:claude", "1"), unread = true)
        // A quick answer to the watch isn't new here, but may still wait there.
        a.add(from("pc:claude", "2"))
        a.add(ChatItem("mine", "pc:claude", true, "Thanks.", "phone"))
        a.add(from("pc:openclaw", "3"), unread = true)
        a.add(from("pc:openclaw", "4"), unread = true)
        a.markRead("pc:claude")
        a.markRead("pc:claude")
        a.markItemRead("3")
        a.delete("4")
        assertEquals(listOf(listOf("1", "2"), listOf("3"), listOf("4")), told)
        assertEquals("for a watch that was away", listOf("1", "2", "3", "4"), a.lastRead)
    }

    @Test fun `deleting everything takes it off the watch too`() {
        val a = open()
        a.add(from("pc:claude", "1"))
        a.deleteAll()
        assertEquals("still known after the app was closed", listOf("1"), open().lastRead)
    }

    @Test fun `what is read on the watch is read here`() {
        val a = open()
        a.add(from("pc:claude", "1"), unread = true)
        a.add(from("pc:claude", "2"), unread = true)
        assertEquals("another one is still new", emptySet<String>(), a.readOnWatch(listOf("1", "never seen")))
        assertEquals(setOf("2"), a.unread.value)
        assertEquals(setOf("pc:claude"), a.readOnWatch(listOf("2")))
        assertEquals("the other watch hears it too", listOf("1", "2"), a.lastRead)
    }

    @Test fun `saved errors from older versions can't be played any more`() {
        fun old(agent: String, text: String, problem: String? = null) = ChatItem("1", agent, false, text, "computer", reply = dev.opencoms.protocol.Emotions.reply(text, replyTo = "q"), problem = problem)
        val raw = Inbox.hushed(old("pc:copilot", "Error: Access denied by policy settings. Your Copilot CLI policy setting may be preventing access."))
        assertEquals("GitHub is blocking Copilot for this account.", raw.reply!!.summary)
        assertEquals("", raw.reply!!.spoken)
        assertTrue(raw.problem!!.startsWith("Access denied by policy settings."))
        val answer = old("pc:copilot", "Two pull requests were merged.")
        assertEquals(answer, Inbox.hushed(answer))
    }

    /** Duet and the Claude on the computer are one chat. Only a reply to one of Duet's messages goes to Duet. */
    @Test fun `one chat for an AI that writes from two places`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<OpenComsApp>()
        val hub = app.hub
        var state: kotlinx.coroutines.flow.MutableStateFlow<RelayState>? = null
        val server = okhttp3.mockwebserver.MockWebServer().apply {
            dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) = okhttp3.mockwebserver.MockResponse().setBody("{}")
            }
            start()
        }
        val prefs = app.getSharedPreferences("opencoms_relay", android.content.Context.MODE_PRIVATE)
        try {
            prefs.edit().putString("url", server.url("/").toString().trimEnd('/')).putString("pair", "p_1").putString("token", "d_p_1.x").commit()
            /** What was said next. Once it's connected the phone also asks for things by itself. */
            suspend fun sent(): Envelope {
                while (true) {
                    val r = kotlinx.coroutines.withContext(Dispatchers.IO) { server.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS) }!!
                    val env = runCatching { Envelope.decode(r.body.readByteArray()) }.getOrNull()
                    if (env != null && (env.type == Types.MSG_USER || env.type == Types.ANSWER)) return env
                }
            }
            fun agent(id: String, vendor: String) = dev.opencoms.protocol.AgentInfo(id, id, vendor, id, true, vendor = vendor)
            hub.onRelayEnvelope(Envelope.make(Types.AGENTS_LIST_RESULT, dev.opencoms.protocol.AgentsListResultBody(listOf(agent("claude-code", "claude"), agent("openclaw", "openclaw"))), from = "bridge"))
            fun wrote(from: String, text: String, via: String? = null): ChatItem {
                hub.onRelayEnvelope(Envelope.make(Types.MSG_AGENT, dev.opencoms.protocol.Emotions.reply(text).copy(via = via), from = "mcp", agent = from))
                return hub.items.value.last { it.text == text }
            }
            val duet = wrote("mcp:claude", "Two meetings clash.", "Duet")
            assertEquals(Triple("pc:claude-code", "mcp:claude", "Duet"), Triple(duet.agent, duet.askedBy, duet.via))
            assertEquals("the live relay doesn't pass the name yet", Hub.ELSEWHERE, wrote("mcp:claude", "And one more.").via)
            assertNull("the OpenClaw that writes is the one on the computer", wrote("mcp:openclaw", "Disk is full.").via)
            assertEquals("nobody else has this one", "pc:mcp:grok", wrote("mcp:grok", "Hi.").agent)

            hub.sendFromPhone("pc:claude-code", "Move the first", replyTo = duet.id)
            val out = sent()
            assertEquals(Types.MSG_USER to "mcp:claude", out.type to out.agent)
            val mine = withTimeout(20_000) { hub.items.first { l -> l.any { it.text == "Move the first" } } }.last { it.fromUser }
            assertEquals("Duet", mine.via)

            // A message or an open question from outside doesn't take over the chat.
            @Suppress("UNCHECKED_CAST")
            state = hub.relay.javaClass.getDeclaredField("_state").apply { isAccessible = true }.get(hub.relay) as kotlinx.coroutines.flow.MutableStateFlow<RelayState>
            state.value = RelayState.ONLINE
            hub.sendFromPhone("pc:claude-code", "Which agent are you?")
            assertEquals("claude-code", sent().agent)
            val question = ChatItem("ask", "pc:claude-code", false, "Book it?", "computer", kind = InboxKind.QUESTION, askedBy = "mcp:claude", via = "Duet", ask = AskBody("q_ask", "Book it?", listOf("Yes", "No"), true, System.currentTimeMillis() + 60_000))
            hub.inbox.add(question, unread = true)
            hub.sendFromPhone("pc:claude-code", "What's the weather?")
            assertEquals(Types.MSG_USER to "claude-code", sent().let { it.type to it.agent })
            hub.sendFromPhone("pc:claude-code", "Yes", replyTo = "ask")
            assertEquals(Types.ANSWER to "mcp:claude", sent().let { it.type to it.agent })

            assertEquals("Claude outside this chat", Hub.writer("Claude", Hub.ELSEWHERE))
            assertEquals("saved by an older app", "Claude · outside this chat", Hub.named("Claude", "another chat"))
            assertEquals("Duet", Hub.writer("Claude", "Duet"))
        } finally {
            state?.value = RelayState.UNPAIRED
            prefs.edit().clear().commit()
            server.shutdown()
        }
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

    /** A watch may still show an agent whose key is gone. Only the demo makes answers up. */
    @Test fun `an agent without its key says so instead of making something up`() = runBlocking {
        val hub = ApplicationProvider.getApplicationContext<OpenComsApp>().hub
        hub.sendFromPhone("openrouter", "Hello?")
        val said = withTimeout(20_000) { hub.inbox.chats.first { list -> list.any { !it.fromUser && it.agent == "openrouter" } } }.last { it.agent == "openrouter" }
        assertEquals("OpenRouter isn't connected.", said.reply?.summary)
        assertTrue(said.reply?.problem != null)
        assertEquals("nothing for the watch to show for it", 0, hub.agentsForWatch().bodyAs<dev.opencoms.protocol.AgentsListResultBody>().agents.count { it.id == "openrouter" })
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

    @Test fun `an answer is read out only where the person still is`() {
        val app = ApplicationProvider.getApplicationContext<OpenComsApp>()
        val power = shadowOf(app.getSystemService(android.os.PowerManager::class.java))
        val hub = app.hub
        hub.onShown("pc:claude")
        assertFalse(hub.elsewhere("pc:claude"))
        assertTrue(hub.elsewhere("pc:chatgpt"))
        hub.onHidden("pc:claude")
        assertTrue(hub.elsewhere("pc:claude"))
        // put down with the screen off, still waiting for it
        power.turnScreenOn(false)
        assertFalse(hub.elsewhere("pc:claude"))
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
