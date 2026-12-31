import Foundation

/// Swift copy of packages/protocol (SPEC.md §3). The TypeScript types and the JSON Schema are the source of
/// truth; the tests read the shared fixtures to keep them in step.
public enum OpenComsProtocol {
    public static let version = 0
    public static let maxEnvelopeBytes = 256 * 1024
    /// One piece of a file, so that it fits in an envelope once encrypted.
    public static let filePartBytes = 128 * 1024
    public static let maxFileBytes = 25 * 1024 * 1024
    public static let maxAttachments = 10
    public static let maxSummaryChars = 120
    /// What the app can show in a reply (msg.user `shows`).
    public static let shows = ["markdown", "image", "video", "audio", "file"]
    /// The phone rings for an urgent message at most this often in 24 hours, and not again within the gap.
    public static let urgentPerDay = 3
    public static let urgentGapMs: Int64 = 10 * 60_000
    /// Pair id between phone and watch before any computer is paired.
    public static let localPair = "p_local"

    static func encode(_ value: some Encodable) throws -> Data {
        let e = JSONEncoder()
        e.outputFormatting = .withoutEscapingSlashes
        return try e.encode(value)
    }

    static func decode<T: Decodable>(_ type: T.Type, from data: Data) throws -> T {
        try JSONDecoder().decode(type, from: data)
    }
}

public enum MessageType {
    public static let agentsList = "agents.list"
    public static let agentsListResult = "agents.list.result"
    public static let msgUser = "msg.user"
    public static let status = "status"
    /// stop working on a message
    public static let stop = "stop"
    public static let msgAgent = "msg.agent"
    public static let msgAgentPart = "msg.agent.part"
    public static let ask = "ask"
    public static let answer = "answer"
    public static let threadNew = "thread.new"
    public static let threadNewResult = "thread.new.result"
    public static let pairOffer = "pair.offer"
    public static let pairAccept = "pair.accept"
    public static let pairDone = "pair.done"
    public static let ping = "ping"
    public static let pong = "pong"
    public static let mood = "mood"
    public static let urgentStop = "urgent.stop"
    /// phone and watch: the person read these messages on the other one
    public static let msgRead = "msg.read"
    public static let setupGet = "setup.get"
    public static let setupDo = "setup.do"
    public static let setupState = "setup.state"
    public static let approvalsGet = "approvals.get"
    public static let approvalsDo = "approvals.do"
    public static let approvalsState = "approvals.state"
    public static let modelsGet = "models.get"
    public static let modelsSet = "models.set"
    public static let modelsState = "models.state"
    public static let noteGet = "note.get"
    public static let noteState = "note.state"
    public static let fileGet = "file.get"
    public static let filePart = "file.part"
    /// an agent does something on the phone, and what became of it
    public static let deviceDo = "device.do"
    public static let deviceDid = "device.did"
    public static let about = "about"
    public static let unsupported = "unsupported"

    /// Every type this app knows. Anything else gets one `unsupported` back.
    public static let known: Set<String> = [
        agentsList, agentsListResult, msgUser, status, stop, msgAgent, msgAgentPart, ask, answer, threadNew, threadNewResult,
        pairOffer, pairAccept, pairDone, ping, pong, mood, urgentStop, msgRead, setupGet, setupDo, setupState,
        approvalsGet, approvalsDo, approvalsState, modelsGet, modelsSet, modelsState, noteGet, noteState, fileGet, filePart,
        deviceDo, deviceDid,
        about, unsupported,
    ]

    /// In the protocol only for older versions (SPEC.md §3, `voice.*`). No Apple app was ever that old.
    public static let retired: Set<String> = ["voice.get", "voice.state"]
}

public enum Sender {
    public static let phone = "phone"
    public static let watch = "watch"
    public static let bridge = "bridge"
    public static let mcp = "mcp"
}

public enum EnvelopeError: Error, Equatable {
    case tooLarge(bytes: Int)
    case bodyIsNotAnObject
}

/// One message. `from`, `type` and the states inside bodies stay plain strings: a newer version may add some,
/// and one unknown word must not lose the whole message.
public struct Envelope: Codable, Equatable, Sendable {
    public var v: Int
    public var id: String
    public var ts: Int64
    public var pair: String
    public var from: String
    public var type: String
    public var agent: String?
    public var thread: String?
    public var body: [String: JSONValue]

    public init(
        v: Int = OpenComsProtocol.version, id: String = Ulid.next(), ts: Int64 = .nowMs, pair: String, from: String,
        type: String, agent: String? = nil, thread: String? = nil, body: [String: JSONValue] = [:]
    ) {
        self.v = v
        self.id = id
        self.ts = ts
        self.pair = pair
        self.from = from
        self.type = type
        self.agent = agent
        self.thread = thread
        self.body = body
    }

    /// An envelope around one of the body types in Messages.swift.
    public init(
        _ type: String, _ body: some Encodable, from: String, pair: String = OpenComsProtocol.localPair,
        agent: String? = nil, thread: String? = nil
    ) throws {
        guard case .object(let object) = try OpenComsProtocol.decode(JSONValue.self, from: OpenComsProtocol.encode(body))
        else { throw EnvelopeError.bodyIsNotAnObject }
        self.init(pair: pair, from: from, type: type, agent: agent, thread: thread, body: object)
    }

    public static func decode(_ data: Data) throws -> Envelope { try OpenComsProtocol.decode(Envelope.self, from: data) }

    public func encode() throws -> Data {
        let data = try OpenComsProtocol.encode(self)
        guard data.count <= OpenComsProtocol.maxEnvelopeBytes else { throw EnvelopeError.tooLarge(bytes: data.count) }
        return data
    }

    public func body<T: Decodable>(as type: T.Type) throws -> T {
        try OpenComsProtocol.decode(type, from: OpenComsProtocol.encode(body))
    }

    public var isEncrypted: Bool { body["$enc"] != nil }
}

extension Int64 {
    public static var nowMs: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
}

/// ULID: 48-bit time in ms and 80 random bits, in Crockford base32.
public enum Ulid {
    private static let alphabet = Array("0123456789ABCDEFGHJKMNPQRSTVWXYZ")

    public static func next(now: Int64 = .nowMs) -> String {
        var time: [Character] = []
        var t = now
        for _ in 0..<10 {
            time.append(alphabet[Int(t % 32)])
            t /= 32
        }
        var rnd = SystemRandomNumberGenerator()
        return String(time.reversed() + (0..<16).map { _ in alphabet[Int.random(in: 0..<32, using: &rnd)] })
    }

    public static func isValid(_ id: String) -> Bool { id.count == 26 && id.allSatisfy(alphabet.contains) }

    /// When `id` was made, in ms, or nil if it isn't one of these.
    public static func time(_ id: String) -> Int64? {
        guard isValid(id) else { return nil }
        return id.prefix(10).reduce(0) { $0 * 32 + Int64(alphabet.firstIndex(of: $1)!) }
    }
}
