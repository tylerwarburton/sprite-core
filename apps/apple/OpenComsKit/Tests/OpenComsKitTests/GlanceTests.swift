import Foundation
import Testing
@_spi(Tests) @testable import OpenComsKit

@MainActor
struct GlanceTests {
    private let secrets = TestVault()

    private func companion() throws -> Companion {
        let (mine, theirs) = (X1.generateKeyPair(), X1.generateKeyPair())
        secrets.write(try JSONEncoder().encode(Pairing(relayUrl: "http://127.0.0.1:9", pair: "p", token: "t", priv: mine.priv, bridgePub: theirs.pub)))
        let c = Companion(secrets: secrets, chats: TestVault(), left: TestVault())
        c.receive(try Envelope.decode(Shared.fixture("agents-list-primary")))
        return c
    }

    private func message(_ type: String, _ json: String) throws -> Envelope {
        Envelope(pair: "p", from: Sender.bridge, type: type, agent: "openclaw", body: try JSONDecoder().decode([String: JSONValue].self, from: Data(json.utf8)))
    }

    @Test func showsTheLatestAndWhatWaits() throws {
        let c = try companion()
        #expect(c.glance.agents.map(\.name) == ["Scout", "Writer"])
        #expect(c.glance.agents[0].brand.letters == "OC")
        #expect(c.glance.latest == nil && c.glance.main?.name == "Scout" && c.glance.waiting == 0)
        c.receive(try message("msg.agent", ##"{"text":"# Today\n- **Dentist** at [3](https://example.com)","segments":[],"summary":"s"}"##))
        #expect(c.glance.latest?.text == "Today • Dentist at 3")
        #expect(c.glance.waiting == 1 && c.glance.agents[0].isNew)
        c.receive(try message("approvals.state", #"{"session":"a","access":"on","items":[{"id":"r","seen":"s","agent":"openclaw","agentName":"Scout","title":"Send an email","summary":"To Sam","expiresAt":2000,"canAllow":true,"state":"open"}]}"#))
        #expect(c.glance.waiting == 2)
        #expect(c.glance.at(1999).requests.first?.title == "Send an email")
        #expect(c.glance.at(2000).requests.isEmpty)
        let kept = TestVault()
        c.glance.keep(in: kept)
        #expect(Glance.read(from: kept) == c.glance)
        #expect(Glance.read(from: TestVault()) == nil)
    }

    @Test func aTapOpensAChatAndNothingElse() async throws {
        let c = try companion()
        #expect(c.open(Glance.link(to: "openclaw:writer", writing: true)))
        #expect(c.showing == "openclaw:writer" && c.writeTo == "openclaw:writer")
        c.writeTo = nil
        #expect(c.open(Glance.link(to: "openclaw")))
        #expect(c.showing == "openclaw" && c.writeTo == nil)
        #expect(c.open(Glance.link(to: "gone", writing: true)), "an old widget")
        #expect(c.showing == "openclaw" && c.writeTo == nil)
        #expect(!c.open(URL(string: "opencoms://pair?r=x&p=y&c=z")!), "a pairing code still has to be confirmed")
        #expect(!c.open(URL(string: "https://chat?with=openclaw")!))
        await c.unpair()
        #expect(c.glance == Glance(), "nothing of an old computer stays on the home screen")
    }

    @Test func wordsAreShortAndPlain() {
        #expect(Glance.words("Hi *there*, `x`") == "Hi *there*, x")
        #expect(Glance.words("```\nlet a = 1\n```") == " let a = 1 ".trimmingCharacters(in: .whitespaces))
        #expect(Glance.words(String(repeating: "word ", count: 500)).utf16.count <= 400)
    }

    /// The colours exist twice because Kotlin and Swift can't share a file.
    @Test func looksLikeTheAndroidApps() throws {
        let folder = Shared.root.deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("apps/android/protocol/src/main/kotlin/dev/opencoms/protocol")
        let brands = try String(contentsOf: folder.appendingPathComponent("Brands.kt"), encoding: .utf8)
        let marks = try String(contentsOf: folder.appendingPathComponent("BrandMarks.kt"), encoding: .utf8)
        var faces: [String: (String, String)] = [:]
        for m in marks.matches(of: #/val (\w+) = BrandMark\(.*BrandFace\(0xFF(\w{6}), ink = 0xFF(\w{6})\)\)/#) { faces[String(m.1)] = (String(m.2), String(m.3)) }
        var mark: [String: String] = [:]
        for m in marks.matches(of: #/"([\w-]+)" to (\w+),/#) { mark[String(m.1)] = String(m.2) }
        var seen: Set<String> = []
        for m in brands.matches(of: #/AiBrand\("([\w-]+)", "([^"]+)", 0xFF(\w{6})(?:, monogram = "([^"]+)")?/#) {
            guard let brand = Brand.all[String(m.1)] else { continue }
            let face = try #require(mark[String(m.1)].flatMap { faces[$0] })
            #expect(brand == Brand(letters: m.4.map(String.init) ?? String(m.2.prefix(1)), color: UInt32(m.3, radix: 16)!, card: UInt32(face.0, radix: 16)!, accent: UInt32(face.1, radix: 16)!), "\(m.1)")
            seen.insert(String(m.1))
        }
        #expect(seen == Set(Brand.all.keys))
    }

    @Test func everythingCanBeRead() {
        func light(_ c: UInt32) -> Double {
            func part(_ v: UInt32) -> Double { let s = Double(v & 0xFF) / 255; return s <= 0.03928 ? s / 12.92 : pow((s + 0.055) / 1.055, 2.4) }
            return 0.2126 * part(c >> 16) + 0.7152 * part(c >> 8) + 0.0722 * part(c)
        }
        func contrast(_ a: UInt32, _ b: UInt32) -> Double { (max(light(a), light(b)) + 0.05) / (min(light(a), light(b)) + 0.05) }
        for (kind, b) in Brand.all.merging(["other": Brand.of(nil, name: "My helper")], uniquingKeysWith: { a, _ in a }) {
            for (front, back) in [(Brand.onColor, b.color), (b.ink, b.card), (b.muted, b.card), (b.accent, b.card)] {
                #expect(contrast(front, back) >= 4.5, "\(kind)")
            }
        }
        #expect(Brand.of("new-one", name: "My helper").letters == "MH")
    }
}
