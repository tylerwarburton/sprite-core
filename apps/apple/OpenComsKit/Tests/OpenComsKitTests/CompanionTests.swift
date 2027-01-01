import Foundation
import Testing
@_spi(Tests) @testable import OpenComsKit

/// Keeps it in memory.
final class TestVault: Vault, @unchecked Sendable {
    private let lock = NSLock()
    private var data: Data?
    func read() -> Data? { lock.withLock { data } }
    func write(_ data: Data?) { lock.withLock { self.data = data } }
}

private let realLink = ProcessInfo.processInfo.environment["OPENCOMS_LINK"]

@MainActor
struct CompanionTests {
    private let secrets = TestVault()
    private let chats = TestVault()
    private let left = TestVault()

    private func companion(paired: Bool = true) throws -> Companion {
        if paired {
            let (mine, theirs) = (X1.generateKeyPair(), X1.generateKeyPair())
            // Port 9 answers nobody.
            let p = Pairing(relayUrl: "http://127.0.0.1:9", pair: "p", token: "t", priv: mine.priv, bridgePub: theirs.pub)
            secrets.write(try JSONEncoder().encode(p))
        }
        let c = Companion(secrets: secrets, chats: chats, left: left)
        c.receive(try fixture("agents-list-primary"))
        return c
    }

    private func fixture(_ name: String) throws -> Envelope { try Envelope.decode(Shared.fixture(name)) }

    private func message(_ type: String, agent: String = "openclaw", _ json: String) throws -> Envelope {
        let body = try JSONDecoder().decode([String: JSONValue].self, from: Data(json.utf8))
        return Envelope(pair: "p", from: Sender.bridge, type: type, agent: agent, body: body)
    }

    @Test func anAnswerIsWrittenShownAndKept() throws {
        let c = try companion()
        #expect(c.contacts.map(\.name) == ["Scout", "Writer"])
        c.send("  hello ", to: "openclaw")
        let id = c.items[0].id
        #expect(c.items[0].text == "hello")
        #expect(c.doing["openclaw"] == "Sending")
        c.receive(try message("status", #"{"state":"working","note":"Reading mail","ref":"\#(id)"}"#))
        #expect(c.doing["openclaw"] == "Reading mail")
        // Out of order, and one after the end.
        c.receive(try message("msg.agent.part", #"{"replyTo":"\#(id)","seq":1,"text":"Two."}"#))
        c.receive(try message("msg.agent.part", #"{"replyTo":"\#(id)","seq":0,"text":"One."}"#))
        #expect(c.writing["openclaw"] == "One. Two.")
        #expect(c.doing["openclaw"] == nil)
        let answer = try message("msg.agent", #"{"text":"One. Two. Three.","segments":[],"summary":"One.","replyTo":"\#(id)"}"#)
        c.receive(answer)
        c.receive(answer)
        c.receive(try message("msg.agent.part", #"{"replyTo":"\#(id)","seq":2,"text":"Three."}"#))
        #expect(c.writing["openclaw"] == nil)
        #expect(c.items.map(\.text) == ["hello", "One. Two. Three."])
        #expect(c.unread == ["openclaw"])
        c.showing = "openclaw"
        #expect(c.unread == [])

        let again = Companion(secrets: secrets, chats: chats, left: left)
        #expect(again.items == c.items)
        #expect(again.contacts == c.contacts)
        #expect(again.link == .connecting)
        c.deleteChats()
        #expect(Companion(secrets: secrets, chats: chats, left: left).items == [])
    }

    @Test func theAgentThatOnlyRepeatsIsNotShownAsAnAI() throws {
        let c = try companion(paired: false)
        let echo = #"{"agents":[{"id":"echo","name":"echo","kind":"mock","characterId":"echo","online":true}]}"#
        c.receive(try message("agents.list.result", echo))
        #expect(c.contacts == [])
    }

    private func agents(_ ids: String...) throws -> Envelope {
        let all = ids.map { #"{"id":"\#($0)","name":"\#($0)","kind":"cli","characterId":"\#($0)","online":true}"# }
        return try message("agents.list.result", #"{"agents":[\#(all.joined(separator: ","))]}"#)
    }

    @Test func agentsStayInThePersonsOrder() throws {
        let c = Companion(secrets: secrets, chats: chats, left: left)
        c.receive(try agents("openrouter", "mine", "grok", "claude"))
        #expect(c.contacts.map(\.id) == ["claude", "grok", "openrouter", "mine"], "Claude first until the person says otherwise")
        // A new one goes last, wherever the computer lists it.
        c.receive(try agents("chatgpt", "openrouter", "mine", "grok", "claude"))
        #expect(c.contacts.map(\.id) == ["claude", "grok", "openrouter", "mine", "chatgpt"])
        c.arrange(["mine", "chatgpt", "claude", "grok", "openrouter"])
        #expect(c.contacts.map(\.id) == ["mine", "chatgpt", "claude", "grok", "openrouter"])
        // Away for a while, and moved around meanwhile: it comes back where it was.
        c.receive(try agents("openrouter", "mine", "grok", "claude"))
        c.arrange(["openrouter", "mine", "claude", "grok"])
        c.receive(try agents("claude", "grok", "chatgpt", "openrouter", "mine"))
        #expect(c.contacts.map(\.id) == ["openrouter", "chatgpt", "mine", "claude", "grok"])
        let again = Companion(secrets: secrets, chats: chats, left: left)
        #expect(again.contacts == c.contacts)
    }

    @Test func whatAnEarlierVersionKeptStillOpens() throws {
        chats.write(Data(#"{"agents":[],"items":[{"id":"1","agent":"claude","mine":true,"text":"hi","at":1}],"unread":[]}"#.utf8))
        #expect(Companion(secrets: secrets, chats: chats, left: left).items.map(\.text) == ["hi"])
    }

    @Test func aMessageThatNeverLeftSaysSoAndCanGoAgain() async throws {
        let c = try companion()
        c.activate()
        c.send("hello", to: "openclaw")
        // The app itself gives up only after three tries of up to 20 s, and a slow simulator needs them.
        try await until(70) { c.items[0].unsent == true }
        #expect(c.doing["openclaw"] == nil)
        c.resend(c.items[0])
        #expect(c.items[0].unsent == nil)
        #expect(c.items.count == 1)
        c.deactivate()
    }

    @Test func anAgentsQuestionTakesTheNextWords() throws {
        let c = try companion()
        let later = Int64.nowMs + 60_000
        let ask = #"{"questionId":"q1","text":"Send it?","options":["Yes","No"],"allowFreeText":true,"expiresAt":\#(later)}"#
        c.receive(try message("ask", agent: "mcp:openclaw", ask))
        #expect(c.items[0].agent == "openclaw", "the agent we already know")
        #expect(c.items[0].askedBy == "mcp:openclaw")
        c.send("yes!", to: "openclaw")
        #expect(c.items.count == 1)
        #expect(c.items[0].answer == "Yes")
        #expect(!c.items[0].isOpenQuestion())
        c.receive(try message("ask", agent: "mcp:notes", ask))
        #expect(c.contacts.last == Contact(id: "mcp:notes", name: "Notes", online: true))
    }

    @Test func aRequestIsAnsweredOnceAndOnlyWhenAllOfItCanBeRead() throws {
        let c = try companion()
        c.receive(try fixture("approvals-state"))
        var request = try #require(c.requests.first)
        c.decide(request, allow: true)
        #expect(c.deciding == ["plugin:1"])
        request.canAllow = false
        request.id = "plugin:2"
        let state = ApprovalsStateBody(session: "a_1", access: "on", items: [request], modes: [], tools: [])
        c.receive(try Envelope(MessageType.approvalsState, state, from: Sender.bridge))
        #expect(c.deciding == [], "the computer said how the first one ended")
        c.decide(request, allow: true)
        #expect(c.deciding == [])
        c.decide(request, allow: false)
        #expect(c.deciding == ["plugin:2"])
    }

    @Test func aMessageItCannotReadIsPassedOver() throws {
        let c = try companion()
        c.receive(try message("msg.agent", #"{"text":5}"#))
        c.receive(try message("something.new", "{}"))
        #expect(c.items == [])
    }

    @Test func takesOnlyEncryptedCodes() throws {
        let c = try companion(paired: false)
        #expect(c.link == .unpaired)
        #expect(throws: Trouble.notACode) { try c.check("hello") }
        #expect(throws: Trouble.notEncrypted) { try c.check("opencoms://pair?r=http://192.168.1.2:8787&p=p&c=c&e=1&k=a&s=b") }
        _ = try c.check("opencoms://pair?r=https://relay.example&p=p&c=c&e=1&k=a&s=b")
    }

    @Test func readsWhyTheRelayCannotWork() {
        let now: Int64 = 1_734_650_000_000
        func of(_ status: Int, _ body: String) -> Trouble? { Trouble.of(status: status, body: Data(body.utf8), now: now) }
        #expect(of(503, #"{"error":"x","reason":"full","until":1734650000001}"#) == .relayFull(until: 1_734_650_000_001))
        #expect(of(503, #"{"error":"x","reason":"full","until":5}"#) == .relayFull(until: nil))
        #expect(of(429, "error code: 1027") == .relayFull(until: 1_734_652_800_000))
        #expect(of(500, "oops") == .relayDown)
        #expect(of(403, "{}") == nil)
    }

    /// Against the real relay and the real computer program: ci/apple-e2e.sh starts both and gives the link.
    @Test(.enabled(if: realLink != nil, "needs ci/apple-e2e.sh"))
    func aWholeConversationWithTheRealComputerProgram() async throws {
        let text = try #require(realLink)
        let c = Companion(secrets: secrets, chats: chats, left: left)
        c.allowsPlainHttp = true
        c.showsTestAgent = true
        let code = try c.check(text)
        try await c.pair(code)
        c.activate()
        try await until(20) { c.link == .online && c.contacts.contains { $0.id == "echo" } }
        c.send("The café opens at 9.", to: "echo")
        try await until(20) { c.items.count == 2 }
        #expect(c.items[1].text.contains("The café opens at 9."), "\(c.items[1].text)")
        #expect(c.items[1].replyTo == c.items[0].id)
        #expect(c.doing == [:])
        let kept = try JSONDecoder().decode(Pairing.self, from: #require(secrets.read()))
        #expect(kept.proven, "the computer proves its headers, and the app remembers it")

        // While the app is closed: a notification says what the agent wrote, once, and leaves it for the app.
        c.deactivate()
        #expect(await RelayLink(kept) { _ in }.register(push: "apns:00ff"))
        let key = try X1.deriveKey(myPriv: kept.priv, peerPub: kept.bridgePub, pair: kept.pair)
        let asked = try Envelope(MessageType.msgUser, MsgUserBody(text: "While you were away", shows: [], device: "phone"), from: Sender.phone, pair: kept.pair, agent: "echo")
        #expect(try await RelayCalls.standard.post(X1.seal(asked, key: key).encode(), to: "\(kept.relayUrl)/v0/pairs/\(kept.pair)", token: kept.token) == nil)
        let (glance, shown) = (TestVault(), TestVault())
        c.glance.keep(in: glance)
        var notice: Notice?
        for _ in 0..<40 where notice == nil {
            notice = await Notice.look(computer: secrets, glance: glance, shown: shown)
            try await Task.sleep(for: .milliseconds(250))
        }
        #expect(notice?.agent == "echo" && notice?.text.contains("While you were away") == true, "\(String(describing: notice))")
        #expect(await Notice.look(computer: secrets, glance: glance, shown: shown) == nil)

        // Back from the background, with what was kept.
        let again = Companion(secrets: secrets, chats: chats, left: left)
        again.activate()
        try await until(30) { again.items.last?.text.contains("While you were away") == true }
        again.send("Still there?", to: "echo")
        try await until(30) { again.items.count == 5 }
        #expect(again.trouble == nil)

        do {
            try await again.pair(code)
            Issue.record("a code works once")
        } catch {
            #expect(error == .codeUsed)
        }
        await again.unpair()
        #expect(again.link == .unpaired)
        #expect(secrets.read() == nil)
        let answer = try await RelayCalls.standard.call("GET", "\(kept.relayUrl)/v0/pairs/\(kept.pair)", token: kept.token)
        #expect(!answer.ok, "the relay forgot this phone")
        #expect(left.read() == nil)

        // As if the relay couldn't be reached then: opening the app asks again, until the relay doesn't know this phone.
        left.write(try JSONEncoder().encode([Farewell(relayUrl: kept.relayUrl, pair: kept.pair, token: kept.token)]))
        again.activate()
        try await until(20) { left.read() == nil }
    }

    private func farewells() throws -> [Farewell] { try left.read().map { try JSONDecoder().decode([Farewell].self, from: $0) } ?? [] }

    @Test func unlinkingWithoutAConnectionIsRemembered() async throws {
        let c = try companion()
        await c.unpair()
        #expect(c.link == .unpaired && secrets.read() == nil)
        #expect(try farewells() == [Farewell(relayUrl: "http://127.0.0.1:9", pair: "p", token: "t")])
        // With the address for its pushes, which a relay only drops when it hears it.
        let other = try companion()
        other.pushAddress = "apns:00ff"
        await other.unpair()
        #expect(try farewells().last?.push == "apns:00ff")
        left.write(try JSONEncoder().encode([Farewell(relayUrl: "http://127.0.0.1:9", pair: "p", token: "t")]))
        // Still there after the app was closed, and after another try that failed.
        let again = try companion(paired: false)
        await again.unpair()
        #expect(try farewells().count == 1)
    }

    @Test func aNewInstallStartsClean() throws {
        _ = try companion()
        let c = Companion(secrets: secrets, chats: TestVault(), left: left, isNewInstall: true)
        #expect(c.link == .unpaired && secrets.read() == nil)
        #expect(try farewells().map(\.pair) == ["p"], "its relay hears that the phone is gone")
    }

    @Test func onlyAnAnswerAboutThePairingEndsAFarewell() {
        func forgot(_ status: Int, _ body: String = "") -> Bool { RelayCalls.hasForgotten(.init(status: status, body: Data(body.utf8))) }
        #expect(forgot(200) && forgot(401) && forgot(404, #"{"error":"unknown pairing"}"#))
        #expect(!forgot(404) && !forgot(429) && !forgot(500))
    }

    @Test func filesStayOutOfBackupsAndTellANewInstall() throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        #expect(FileVault.isNew(folder))
        #expect(!FileVault.isNew(folder))
        let url = folder.appendingPathComponent("chats.json")
        for text in ["one", "two"] {
            FileVault(url: url).write(Data(text.utf8))
            #expect(FileVault(url: url).read() == Data(text.utf8))
            #if canImport(Darwin)
            let now = URL(fileURLWithPath: url.path)
            #expect(try now.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
            #endif
        }
    }

    @Test func theExamplesShowEverythingAndSendNothing() async throws {
        let c = Companion.withExamples(pause: .milliseconds(1))
        #expect(c.isExample && c.link == .online && c.unread == [])
        #expect(c.contacts.map(\.name) == ["Example", "Example 2"])
        c.send("hello", to: "example")
        try await until(5) { c.items.contains { $0.text.contains("You wrote: hello") } }
        c.answer(try #require(c.items.last { $0.agent == "example-2" }), "a request for my ok")
        try await until(5) { !c.requests.isEmpty }
        c.decide(c.requests[0], allow: false)
        try await until(5) { c.requests.isEmpty && c.items.contains { $0.agent == "example-2" && $0.text.contains("nothing is sent") } }
        #expect(c.items.last { $0.agent == "example-2" }?.isOpenQuestion() == true, "there is always something to try next")
        #expect(c.trouble == nil)
        // Nothing of it comes back.
        c.deactivate()
        #expect(Companion.withExamples().items.count == 2)
    }

    private func until(_ seconds: Double, _ done: () -> Bool, at place: SourceLocation = #_sourceLocation) async throws {
        let end = Date().addingTimeInterval(seconds)
        while !done() {
            try #require(Date() < end, "took too long", sourceLocation: place)
            try await Task.sleep(for: .milliseconds(50))
        }
    }
}

struct ReportTests {
    @Test func aReportHoldsTheAnswerAndNothingElse() async throws {
        let item = ChatItem(id: "1", agent: "claude", mine: false, text: String(repeating: "x", count: 5000), at: 1)
        let report = Report(item, reason: .wrong, note: "  ", app: "iOS 1")
        let said = await report.send { url, body in
            #expect(url == "https://relay.opencoms.app/v0/reports")
            let sent = try JSONDecoder().decode([String: String].self, from: body)
            #expect(sent == ["agent": "claude", "reason": "wrong", "text": String(repeating: "x", count: 4000), "app": "iOS 1"])
            return 201
        }
        #expect(said == nil)
        #expect(await report.send { _, _ in 429 } == "That's a lot of reports. Try again in an hour.")
        #expect(await report.send { _, _ in throw URLError(.timedOut) } == "No connection. Try again.")
    }
}

struct RelayAddressTests {
    private func moved(_ p: Pairing, status: Int = 200, _ body: String) async -> String? {
        await RelayCalls.newAddress(for: p) { url, token in
            #expect(url == "https://relay.opencoms.app/v0/pairs/p_1")
            #expect(token == "t")
            return RelayCalls.Answer(status: status, body: Data(body.utf8))
        }
    }

    @Test func aPairingMovesOnlyOnceTheRelayKnowsItAtItsOwnAddress() async {
        var p = Pairing(relayUrl: Relay.former, pair: "p_1", token: "t", priv: "", bridgePub: "")
        #expect(await moved(p, status: 404, #"{"pair":"p_1"}"#) == nil)
        #expect(await moved(p, #"{"pair":"p_2"}"#) == nil)
        #expect(await moved(p, "<html>Sign in to this Wi-Fi</html>") == nil)
        let offline = await RelayCalls.newAddress(for: p) { _, _ in throw URLError(.notConnectedToInternet) }
        #expect(offline == nil)
        #expect(await moved(p, #"{"pair":"p_1"}"#) == Relay.address)
        p.relayUrl = "https://mine.example"
        let asked = await RelayCalls.newAddress(for: p) { _, _ in
            Issue.record("someone's own relay is left alone")
            throw URLError(.cancelled)
        }
        #expect(asked == nil)
    }
}
