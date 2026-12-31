package dev.opencoms.protocol

import java.io.File
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtocolTest {
    private val fixtures = File(System.getProperty("fixtures.dir") ?: "../../../packages/protocol/fixtures")

    @Test
    fun decodesAllValidFixtures() {
        val files = File(fixtures, "valid").listFiles()!!.filter { it.extension == "json" }
        assertTrue(files.isNotEmpty(), "no fixtures found at $fixtures")
        for (f in files) {
            val env = Envelope.decode(f.readText())
            assertEquals(0, env.v, f.name)
            assertTrue(Ulid.REGEX.matches(env.id), f.name)
            if (env.isEncrypted) continue
            when (env.type) {
                Types.MSG_USER -> assertEquals(if (f.name == "msg-user-can.json") listOf("timer", "alarm", "look") else null, env.bodyAs<MsgUserBody>().can, f.name)
                Types.STATUS -> {
                    val plan = f.name == "status-progress.json"
                    val s = env.bodyAs<StatusBody>()
                    assertEquals(if (plan) Progress(3, 5) else null, s.progress, f.name)
                    assertEquals(if (plan) true else null, s.canStop, f.name)
                }
                Types.STOP -> assertEquals(StopBody("01JFAAAAAAAAAAAAAAAAAAAAH0"), env.bodyAs())
                Types.DEVICE_DO -> env.bodyAs<DeviceDoBody>().let { d ->
                    assertEquals("01JFAAAAAAAAAAAAAAAAAAAAH0", d.ref)
                    assertTrue(d.action in DeviceDoBody.ACTIONS, f.name)
                    if (d.action == "open") assertTrue(d.page in DeviceDoBody.PAGES)
                    if (d.page == "connect") assertEquals(listOf("notes", "https://mcp.example.com/mcp", "X-API-Key"), listOf(d.name, d.url, d.header))
                    if (d.action == "music") assertEquals(listOf("play", "jazz"), listOf(d.press, d.find))
                    if (d.action == "volume") assertEquals(40, d.percent)
                    if (d.action == "quiet") assertEquals(true, d.on)
                    if (d.action == "event") assertEquals(listOf("Dinner with Sam", "2027-01-05T19:00", "2027-01-05T21:00", "Corner Bakery", "Bring the book"), listOf(d.title, d.start, d.end, d.place, d.notes))
                }
                Types.DEVICE_DID -> env.bodyAs<DeviceDidBody>().let { d ->
                    assertEquals(if (f.name == "device-did-look.json") DeviceLook("phone", "Settings", 64, false, 40, 1734694200000, "America/New_York") else null, d.look, f.name)
                }
                // Only an error has nothing to say.
                Types.MSG_AGENT -> env.bodyAs<MsgAgentBody>().let { assertEquals(it.problem != null, it.segments.isEmpty(), f.name) }
                Types.ASK -> env.bodyAs<AskBody>()
                Types.ANSWER -> env.bodyAs<AnswerBody>()
                Types.AGENTS_LIST_RESULT -> assertTrue(env.bodyAs<AgentsListResultBody>().agents.isNotEmpty())
                Types.PAIR_ACCEPT -> assertEquals(43, env.bodyAs<PairAcceptBody>().proof.length)
                Types.SETUP_DO -> assertEquals("s_1", env.bodyAs<SetupDoBody>().session)
                Types.VOICE_GET -> assertEquals(VoiceGetBody(1, 3, true), env.bodyAs())
                Types.VOICE_STATE -> {
                    val s = env.bodyAs<VoiceStateBody>()
                    assertEquals(if (s.available) 3 else 0, s.speak.size)
                }
                Types.APPROVALS_DO -> {
                    val d = env.bodyAs<ApprovalsDoBody>()
                    assertEquals("a_1", d.session)
                    if (f.name == "approvals-do-add.json") {
                        assertEquals(NewConnection("notes", "https://example.com/mcp", "k-1"), d.server)
                        assertFalse("k-1" in "$d", "the key stays out of logs")
                    }
                }
                Types.APPROVALS_STATE -> {
                    val s = env.bodyAs<ApprovalsStateBody>()
                    if (f.name == "approvals-state-connections.json") {
                        assertEquals(listOf("ready", "ready", "idle"), s.connections?.map { it.state })
                        assertEquals(listOf(AgentConnection("notes", "ok", 12, "some"), AgentConnection("my mail", "signin"), AgentConnection("old", "off")), s.connections?.first()?.servers)
                    } else if (f.name == "approvals-state-change.json") {
                        val c = s.connections!!.single()
                        assertTrue(c.add)
                        assertEquals(ConnectionChange("add", "notes", "failed", "exists"), c.change)
                        assertEquals(listOf(listOf("switch", "remove"), emptyList()), c.servers.map { it.can })
                    } else if (s.tools.isNotEmpty()) {
                        assertNull(s.connections)
                        assertEquals(listOf(AgentTools("grok-build", "ready", listOf(AgentTool("notes__search", true), AgentTool("notes__delete", false)), acts = if (f.name == "approvals-state-acts.json") false else null, servers = if (f.name == "approvals-state-servers.json") listOf(ToolServer("notes", true)) else null)), s.tools)
                    } else if (s.modes.isEmpty()) {
                        val a = s.open.single()
                        assertEquals(listOf("sam@example.com"), a.to)
                        assertTrue(a.canAllow)
                    } else {
                        assertEquals(listOf(AgentModeInfo("claude-code", AgentModes.ASK, listOf(AgentModes.ASK, AgentModes.AUTO, AgentModes.FULL), cantAsk = f.name == "approvals-state-cant-ask.json")), s.modes)
                    }
                }
                Types.MSG_READ -> assertEquals(MsgReadBody(listOf("01JFAAAAAAAAAAAAAAAAAAAAR2", "01JFAAAAAAAAAAAAAAAAAAAAR3")), env.bodyAs())
                Types.ABOUT -> assertEquals(AboutBody("0.1.120", 120), env.bodyAs())
                Types.UNSUPPORTED -> assertEquals("setup.get", env.bodyAs<UnsupportedBody>().type)
                Types.SETUP_STATE -> {
                    val s = env.bodyAs<SetupStateBody>()
                    if (f.name == "setup-state-looking.json") {
                        assertEquals(true, s.looking)
                        assertEquals(listOf(SetupVendorInfo("grok", "not_installed")), s.vendors)
                        continue
                    }
                    if (f.name == "setup-state-awake.json") {
                        assertEquals(SetupAwake(true), s.awake)
                        assertEquals(listOf(SetupVendorInfo("chatgpt", "off", anyPlan = true)), s.vendors)
                        continue
                    }
                    if (f.name == "setup-state-jobs.json") {
                        assertEquals(listOf("opencode" to "testing", "kimi" to "confirm_install"), s.jobs?.map { it.vendor to it.step })
                        assertEquals(s.jobs?.last(), s.job)
                        continue
                    }
                    if (f.name == "setup-state-sign-in.json") {
                        assertEquals(listOf(SignInInfo(SignInInfo.ENDING, 1734900000000), SignInInfo(SignInInfo.ENDED), SignInInfo("ok")), s.vendors.map { it.signIn })
                        assertEquals("https://home-server.example.ts.net:8443/", s.screen)
                        continue
                    }
                    if (f.name == "setup-state-reach-tools.json") {
                        assertEquals(listOf(ReachTool("claude", false), ReachTool("hermes", true)), s.reach?.tools)
                        continue
                    }
                    assertEquals(null, s.looking)
                    assertEquals(null, s.jobs)
                    assertEquals(null, s.vendors[0].signIn)
                    assertEquals("ABCD-1234", s.job?.code)
                    assertEquals(81.5, s.vendors[0].usage?.limits?.first()?.usedPercent)
                    assertEquals(null, s.vendors[1].usage)
                    assertEquals(SetupVendorInfo("chatgpt", "off", account = "me@example.com", plan = "Free", canSwitch = true), s.vendors[1])
                    assertEquals(false, s.vendors[0].canSwitch)
                    assertEquals(SetupUpdate("waiting", "0.2.1"), s.update)
                }
            }
        }
    }

    @Test
    fun roundTripsMsgAgentFixture() {
        val raw = File(fixtures, "valid/msg-agent.json").readText()
        val env = Envelope.decode(raw)
        val again = Envelope.decode(env.encode())
        assertEquals(env, again)
        val body = again.bodyAs<MsgAgentBody>()
        assertEquals("happy", body.segments[0].emotion)
    }

    @Test
    fun readsWhyAMessageIsUrgent() {
        val env = Envelope.decode(File(fixtures, "valid/msg-agent-urgent.json").readText())
        assertEquals("The server is down", env.bodyAs<MsgAgentBody>().urgent)
        assertNull(env.bodyAs<MsgAgentBody>().via)
        assertEquals("Duet", Envelope.decode(File(fixtures, "valid/msg-agent-via.json").readText()).bodyAs<MsgAgentBody>().via)
        assertEquals("Duet", Envelope.decode(File(fixtures, "valid/ask-via.json").readText()).bodyAs<AskBody>().via)
        assertNull(env.bodyAs<MsgAgentBody>().problem)
        val problem = Envelope.decode(File(fixtures, "valid/msg-agent-problem.json").readText()).bodyAs<MsgAgentBody>()
        assertEquals("https://github.com/settings/copilot", problem.problem?.url)
        assertEquals(2, problem.problem?.steps?.size)
        assertEquals("", problem.spoken)
        assertEquals("01JFAAAAAAAAAAAAAAAAAAAAAC", Envelope.decode(File(fixtures, "valid/msg-user-reply.json").readText()).bodyAs<MsgUserBody>().replyTo)
    }

    @Test
    fun aMessageSaysWhereItComesFromAndHowToAnswer() {
        val said = Envelope.decode(File(fixtures, "valid/msg-user-watch.json").readText()).bodyAs<MsgUserBody>()
        assertEquals("watch", said.device)
        assertEquals("Call me Sam. Metric units.", said.wishes)
        assertEquals(null, Envelope.decode(File(fixtures, "valid/note-state-none.json").readText()).bodyAs<NoteStateBody>().note)
    }

    @Test
    fun makeOmitsNullsAndKeepsVersion() {
        val env = Envelope.make(Types.MSG_USER, MsgUserBody(text = "hi"), from = Senders.WATCH, agent = "echo")
        val s = env.encode()
        assertTrue("\"v\":0" in s, s)
        assertTrue("null" !in s, s)
        assertTrue(Ulid.REGEX.matches(env.id))
    }

    @Test
    fun enforcesSizeLimit() {
        val env = Envelope.make(Types.MSG_USER, MsgUserBody(text = "x".repeat(300 * 1024)), from = Senders.PHONE)
        assertFailsWith<IllegalArgumentException> { env.encode() }
    }

    @Test
    fun parsesEmotionMarkersLikeTs() {
        val s = Emotions.parse("<<<happy>>> Done! <<<focused-2>>> Next up: tests.")
        assertEquals(listOf(Segment("Done!", "happy"), Segment("Next up: tests.", "focused")), s)
        assertEquals(
            listOf(Segment("Hello", "talking"), Segment("bye", "sad")),
            Emotions.parse("Hello <<<sad>>> bye", "talking"),
        )
        assertEquals("Yes no", Emotions.strip("<<<happy>>>Yes <<<sad-3>>> no"))
    }

    @Test
    fun summarizeCaps() {
        val s = Emotions.summarize("word ".repeat(60))
        assertTrue(s.length <= Protocol.MAX_SUMMARY_CHARS)
        assertTrue(s.endsWith("…"))
    }

    @Test
    fun demoRepliesUseKnownEmotions() {
        val raw = MockAgent.reply(Cast.default, "what time is it", LocalTime.of(9, 5))
        assertTrue("9:05" in raw, raw)
        val body = Emotions.reply(raw)
        assertTrue(body.segments.isNotEmpty())
        assertTrue("<<<" !in body.text)
        assertTrue(Emotions.parse(MockAgent.DEMO_GREETING).all { it.emotion in CORE_EMOTIONS })
        assertTrue(MockAgent.reply(Cast.default, "build me a rocket").contains("rocket"))
    }

    @Test
    fun everyAiIsSpokenAsTheNeutralCharacter() {
        for (id in listOf("claude", "pc:codex", null)) assertEquals("agent", Cast.byId(id).id)
    }
}
