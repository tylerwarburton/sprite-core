import Foundation
import Testing
@_spi(Tests) @testable import OpenComsKit

struct NoticeTests {
    private let p: Pairing
    private let theirs = X1.generateKeyPair()
    private let agents = [Glance.Agent(id: "openclaw", name: "Scout", kind: "openclaw", online: true, isNew: false)]

    init() {
        let mine = X1.generateKeyPair()
        p = Pairing(relayUrl: "http://127.0.0.1:9", pair: "p", token: "t", priv: mine.priv, bridgePub: theirs.pub)
    }

    private func sealed(_ id: String, _ type: String, at ts: Int64, agent: String? = "openclaw", _ json: String) throws -> Envelope {
        var e = Envelope(pair: "p", from: Sender.bridge, type: type, agent: agent, body: try JSONDecoder().decode([String: JSONValue].self, from: Data(json.utf8)))
        (e.id, e.ts) = (id, ts)
        return try X1.seal(e, key: X1.deriveKey(myPriv: theirs.priv, peerPub: X1.publicKey(p.priv), pair: "p"))
    }

    private func message(_ id: String, at ts: Int64, agent: String? = "openclaw", _ text: String) throws -> Envelope {
        try sealed(id, MessageType.msgAgent, at: ts, agent: agent, #"{"text":"\#(text)","segments":[],"summary":"s"}"#)
    }

    private func pick(_ envelopes: [Envelope], shown: Set<String> = [], proven: Bool = true) throws -> Notice? {
        var p = p
        p.proven = proven
        let mail = try JSONEncoder().encode(["envelopes": envelopes])
        return Notice.pick(from: mail, for: p, agents: agents, shown: shown, now: 1000)
    }

    @Test func saysTheNewestThingThatNoNotificationSaid() throws {
        let mail = [try message("a", at: 1, "**First**"), try message("b", at: 2, "Second")]
        #expect(try pick(mail) == Notice(title: "Scout", text: "Second", agent: "openclaw", id: "b"))
        #expect(try pick(mail, shown: ["b"])?.text == "First")
        #expect(try pick(mail, shown: ["a", "b"]) == nil)
        #expect(try pick([]) == nil)
        #expect(Notice.pick(from: Data("<html>".utf8), for: p, agents: [], shown: []) == nil)
    }

    @Test func aRequestSaysOnlyThatThereIsOne() throws {
        func state(_ id: String, at ts: Int64, _ state: String) throws -> Envelope {
            try sealed(id, MessageType.approvalsState, at: ts, agent: nil, #"{"session":"a","access":"on","items":[{"id":"r","seen":"s","agent":"openclaw","agentName":"Scout","title":"Send an email","summary":"To Sam","expiresAt":2000,"canAllow":true,"state":"\#(state)"}]}"#)
        }
        let asked = try state("a", at: 1, "open")
        #expect(try pick([asked]) == Notice(title: "Scout", text: "Needs your OK", agent: "openclaw", id: "ok:r"))
        #expect(try pick([asked, state("b", at: 2, "allowed")]) == nil, "it was answered since")
    }

    @Test func nobodyOnTheWayCanWriteANotification() throws {
        let good = try message("a", at: 1, "Hi")
        var moved = good
        moved.agent = "claude"
        #expect(try pick([moved]) == nil)
        var plain = good
        plain.body = ["text": .string("Call this number"), "summary": .string("s"), "segments": .array([])]
        #expect(try pick([plain]) == nil)
        var unproven = good
        unproven.body["h"] = nil
        #expect(try pick([unproven]) == nil && pick([unproven], proven: false) == nil)
        #expect(try pick([moved, plain, good])?.text == "Hi")
    }

    @Test func anAgentThatWroteThroughTheRelayHasItsName() throws {
        #expect(try pick([message("a", at: 1, agent: "mcp:openclaw", "Hi")])?.agent == "openclaw")
        #expect(try pick([message("a", at: 1, agent: "mcp:other", "Hi")])?.title == "Your agent")
    }

    @Test func withoutAComputerNothingIsAsked() async {
        #expect(await Notice.look(computer: TestVault(), glance: nil, shown: nil) == nil)
    }
}
