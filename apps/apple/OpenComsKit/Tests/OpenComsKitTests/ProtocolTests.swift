import XCTest
@testable import OpenComsKit

/// packages/protocol in this repository: the examples and the schema that every copy of the protocol is tested with.
enum Shared {
    static let root = (0..<6).reduce(URL(fileURLWithPath: #filePath)) { u, _ in u.deletingLastPathComponent() }
        .appendingPathComponent("packages/protocol")

    static func fixture(_ name: String) throws -> Data {
        try Data(contentsOf: root.appendingPathComponent("fixtures/valid/\(name).json"))
    }

    static func validFixtures() throws -> [String] {
        try FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent("fixtures/valid").path)
            .filter { $0.hasSuffix(".json") }.map { String($0.dropLast(5)) }.sorted()
    }
}

final class ProtocolTests: XCTestCase {
    private static let bodies: [String: any (Codable & Sendable).Type] = [
        MessageType.agentsList: EmptyBody.self,
        MessageType.agentsListResult: AgentsListResultBody.self,
        MessageType.msgUser: MsgUserBody.self,
        MessageType.status: StatusBody.self,
        MessageType.stop: StopBody.self,
        MessageType.msgAgent: MsgAgentBody.self,
        MessageType.msgAgentPart: MsgAgentPartBody.self,
        MessageType.ask: AskBody.self,
        MessageType.answer: AnswerBody.self,
        MessageType.threadNew: ThreadNewBody.self,
        MessageType.threadNewResult: ThreadNewResultBody.self,
        MessageType.pairAccept: PairAcceptBody.self,
        MessageType.ping: EmptyBody.self,
        MessageType.pong: EmptyBody.self,
        MessageType.mood: MoodBody.self,
        MessageType.urgentStop: EmptyBody.self,
        MessageType.msgRead: MsgReadBody.self,
        MessageType.setupGet: EmptyBody.self,
        MessageType.setupDo: SetupDoBody.self,
        MessageType.setupState: SetupStateBody.self,
        MessageType.approvalsGet: EmptyBody.self,
        MessageType.approvalsDo: ApprovalsDoBody.self,
        MessageType.approvalsState: ApprovalsStateBody.self,
        MessageType.modelsGet: EmptyBody.self,
        MessageType.modelsSet: ModelsSetBody.self,
        MessageType.modelsState: ModelsStateBody.self,
        MessageType.noteGet: NoteGetBody.self,
        MessageType.noteState: NoteStateBody.self,
        MessageType.fileGet: FileGetBody.self,
        MessageType.filePart: FilePartBody.self,
        MessageType.deviceDo: DeviceDoBody.self,
        MessageType.deviceDid: DeviceDidBody.self,
        MessageType.about: AboutBody.self,
        MessageType.unsupported: UnsupportedBody.self,
    ]

    /// Reads every shared example into its Swift type and writes it again: a field this copy doesn't know shows up as lost.
    func testKeepsEveryFieldOfEveryExample() throws {
        let names = try Shared.validFixtures()
        XCTAssertGreaterThan(names.count, 30)
        for name in names {
            let env = try Envelope.decode(Shared.fixture(name))
            XCTAssertEqual(env.v, 0, name)
            XCTAssertTrue(Ulid.isValid(env.id), name)
            XCTAssertEqual(try Envelope.decode(env.encode()), env, name)
            if env.isEncrypted || MessageType.retired.contains(env.type) { continue }
            guard let type = Self.bodies[env.type] else {
                XCTFail("\(name): no Swift type for \(env.type)")
                continue
            }
            XCTAssertEqual(withoutEmptyLists(.object(try rewrite(env, as: type))), withoutEmptyLists(.object(env.body)), name)
        }
    }

    private func rewrite<T: Codable & Sendable>(_ env: Envelope, as type: T.Type) throws -> [String: JSONValue] {
        try Envelope(env.type, env.body(as: type), from: env.from).body
    }

    /// Missing and empty mean the same for the lists marked @EmptyIfMissing.
    private func withoutEmptyLists(_ v: JSONValue) -> JSONValue {
        switch v {
        case .array(let a): .array(a.map(withoutEmptyLists))
        case .object(let o): .object(o.filter { $0.value != .array([]) }.mapValues(withoutEmptyLists))
        default: v
        }
    }

    func testKnowsEveryMessageTypeInTheSchema() throws {
        struct Schema: Decodable {
            struct Properties: Decodable { let type: Words }
            struct Words: Decodable { let `enum`: Set<String> }
            let properties: Properties
        }
        let data = try Data(contentsOf: Shared.root.appendingPathComponent("schema/envelope.schema.json"))
        let types = try JSONDecoder().decode(Schema.self, from: data).properties.type.enum
        XCTAssertEqual(MessageType.known.union(MessageType.retired), types)
    }

    func testReadsWhatMatters() throws {
        let setup = try Envelope.decode(Shared.fixture("setup-state")).body(as: SetupStateBody.self)
        XCTAssertEqual(setup.job?.code, "ABCD-1234")
        XCTAssertEqual(setup.vendors[0].usage?.limits.first?.usedPercent, 81.5)
        XCTAssertEqual(setup.vendors[1].canSwitch, true)
        XCTAssertNil(setup.vendors[1].usage)
        XCTAssertEqual(setup.reach?.agents, ["Claude Code", "Codex"])
        XCTAssertNil(setup.vendors[0].signIn, "an older bridge leaves it out")

        XCTAssertNil(setup.jobs, "an older bridge leaves it out")
        XCTAssertEqual(try Envelope.decode(Shared.fixture("setup-state-jobs")).body(as: SetupStateBody.self).jobs?.map(\.step), ["testing", "confirm_install"])

        XCTAssertNil(setup.reach?.tools, "an older bridge leaves it out")
        XCTAssertEqual(try Envelope.decode(Shared.fixture("setup-state-reach-tools")).body(as: SetupStateBody.self).reach?.tools?.map(\.on), [false, true])

        let ending = try Envelope.decode(Shared.fixture("setup-state-sign-in")).body(as: SetupStateBody.self)
        XCTAssertEqual(ending.vendors.map(\.signIn?.state), ["ending", "ended", "ok"])
        XCTAssertEqual(ending.vendors[0].signIn?.endsAt, 1_734_900_000_000)
        XCTAssertEqual(ending.screen, "https://home-server.example.ts.net:8443/")

        let approvals = try Envelope.decode(Shared.fixture("approvals-state")).body(as: ApprovalsStateBody.self)
        XCTAssertEqual(approvals.open.map(\.to), [["sam@example.com"]])
        XCTAssertEqual(approvals.modes, [], "an older bridge leaves modes out")
        let servers = try Envelope.decode(Shared.fixture("approvals-state-servers")).body(as: ApprovalsStateBody.self)
        XCTAssertEqual(servers.tools.first?.servers, [ToolServer(name: "notes", on: true)])
        XCTAssertNil(servers.connections, "an older bridge leaves connections out")
        let linked = try Envelope.decode(Shared.fixture("approvals-state-connections")).body(as: ApprovalsStateBody.self)
        XCTAssertEqual(linked.connections?.first?.servers.map(\.status), ["ok", "signin", "off"])
        XCTAssertEqual(linked.connections?.first?.servers.first?.tools, 12)
        XCTAssertNil(linked.connections?.first?.add, "only shown")
        let changed = try Envelope.decode(Shared.fixture("approvals-state-change")).body(as: ApprovalsStateBody.self)
        XCTAssertEqual(changed.connections?.first?.change?.why, "exists")
        XCTAssertEqual(changed.connections?.first?.servers.map(\.can), [["switch", "remove"], nil])
        let added = try Envelope.decode(Shared.fixture("approvals-do-add")).body(as: ApprovalsDoBody.self)
        XCTAssertEqual(added.server, NewConnection(name: "notes", url: "https://example.com/mcp", key: "k-1"))

        let awake = try Envelope.decode(Shared.fixture("setup-state-awake")).body(as: SetupStateBody.self)
        XCTAssertEqual(awake.awake?.on, true)
        XCTAssertEqual(awake.vendors.first?.anyPlan, true)

        let urgent = try Envelope.decode(Shared.fixture("msg-agent-urgent")).body(as: MsgAgentBody.self)
        XCTAssertEqual(urgent.urgent, "The server is down")
        XCTAssertNil(urgent.via)
        XCTAssertEqual(try Envelope.decode(Shared.fixture("msg-agent-via")).body(as: MsgAgentBody.self).via, "Duet")
        XCTAssertEqual(try Envelope.decode(Shared.fixture("ask-via")).body(as: AskBody.self).via, "Duet")
        XCTAssertNil(urgent.problem)
        let problem = try Envelope.decode(Shared.fixture("msg-agent-problem")).body(as: MsgAgentBody.self)
        XCTAssertEqual(problem.problem?.steps.count, 2)
        XCTAssertEqual(problem.problem?.url, "https://github.com/settings/copilot")
        XCTAssertEqual(problem.spoken, "")
    }

    func testANewerVersionsFieldsAndWordsDoNotLoseTheMessage() throws {
        let json = """
            {"v":0,"id":"01JFAAAAAAAAAAAAAAAAAAAAAA","ts":1,"pair":"p","from":"bridge","type":"status","later":{"a":1},
             "body":{"state":"daydreaming","mood":[1,2.5,null]}}
            """
        let env = try Envelope.decode(Data(json.utf8))
        XCTAssertEqual(try env.body(as: StatusBody.self).state, "daydreaming")
        XCTAssertEqual(env.body["mood"], .array([.int(1), .double(2.5), .null]))
    }

    func testMakesEnvelopesTheOthersCanRead() throws {
        let env = try Envelope(
            MessageType.msgUser, MsgUserBody(text: "see https://a.example/b"), from: Sender.watch, agent: "echo")
        let s = String(decoding: try env.encode(), as: UTF8.self)
        XCTAssertTrue(s.contains("\"v\":0"), s)
        XCTAssertFalse(s.contains("null"), s)
        XCTAssertTrue(s.contains("https://a.example/b"), s)
        XCTAssertTrue(Ulid.isValid(env.id))
    }

    func testEnforcesTheSizeLimit() throws {
        let env = try Envelope(
            MessageType.msgUser, MsgUserBody(text: String(repeating: "x", count: 300 * 1024)), from: Sender.phone)
        XCTAssertThrowsError(try env.encode())
    }

    func testUlidsSortByTimeAndTellIt() {
        XCTAssertEqual(Ulid.time(Ulid.next(now: 1_734_650_000_000)), 1_734_650_000_000)
        XCTAssertLessThan(Ulid.next(now: 1000).prefix(10), Ulid.next(now: 2000).prefix(10))
        XCTAssertNil(Ulid.time("not-a-ulid"))
        XCTAssertFalse(Ulid.isValid("01JFAAAAAAAAAAAAAAAAAAAAAI"))
    }

    func testReadsEmotionMarkersLikeTheOthers() {
        XCTAssertEqual(
            Emotions.parse("<<<happy>>> Done! <<<focused-2>>> Next up:\n tests."),
            [Segment(text: "Done!", emotion: "happy"), Segment(text: "Next up: tests.", emotion: "focused")])
        XCTAssertEqual(
            Emotions.parse("Hello <<<sad>>> bye", default: "talking"),
            [Segment(text: "Hello", emotion: "talking"), Segment(text: "bye", emotion: "sad")])
        XCTAssertEqual(Emotions.strip("<<<happy>>>Yes <<<sad-3>>> no"), "Yes no")
    }

    func testSummariesStayShortAndWhole() {
        for text in [String(repeating: "word ", count: 60), String(repeating: "👨‍👩‍👧‍👦", count: 60)] {
            let s = Emotions.summarize(text)
            XCTAssertLessThanOrEqual(s.utf16.count, OpenComsProtocol.maxSummaryChars)
            XCTAssertTrue(s.hasSuffix("…"))
            XCTAssertTrue(s.dropLast().allSatisfy { text.contains($0) }, s)
        }
        XCTAssertEqual(Emotions.reply("<<<happy>>> Hi").summary, "Hi")
    }
}
