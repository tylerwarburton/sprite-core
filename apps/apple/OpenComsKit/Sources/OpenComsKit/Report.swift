import Foundation

/// An answer the person finds wrong. It goes to the project, whichever relay this device uses: the answer, the agent,
/// the reason and the note. Nothing about the person or the rest of the chat.
public struct Report: Encodable, Sendable {
    /// What the relay knows (packages/relay/src/reports.ts).
    public enum Reason: String, Encodable, CaseIterable, Identifiable, Sendable {
        case harmful, sexual, hateful, wrong, other

        public var id: String { rawValue }
        public var label: String {
            switch self {
            case .harmful: "Harmful or dangerous"
            case .sexual: "Sexual"
            case .hateful: "Hateful"
            case .wrong: "Wrong or misleading"
            case .other: "Something else"
            }
        }
    }

    public let agent: String
    public let reason: Reason
    public let text: String
    public let note: String?
    public let app: String

    public init(_ item: ChatItem, reason: Reason, note: String, app: String) {
        let note = note.trimmingCharacters(in: .whitespacesAndNewlines)
        agent = item.agent
        self.reason = reason
        text = String(item.text.prefix(4000))
        self.note = note.isEmpty ? nil : String(note.prefix(1000))
        self.app = app
    }

    /// Nil when it arrived, otherwise what to tell the person.
    public func send() async -> String? {
        await send { url, body in try await RelayCalls.standard.call("POST", url, body: body).status }
    }

    /// Tests answer for the relay in `post`.
    func send(_ post: (String, Data) async throws -> Int) async -> String? {
        guard let body = try? OpenComsProtocol.encode(self), let status = try? await post("\(Relay.address)/v0/reports", body) else {
            return "No connection. Try again."
        }
        if status == 429 { return "That's a lot of reports. Try again in an hour." }
        return 200..<300 ~= status ? nil : "That didn't work. Try again later."
    }
}
