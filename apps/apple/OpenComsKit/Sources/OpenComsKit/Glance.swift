import Foundation

/// What the widgets show. The app writes it down while it is open: a widget never talks to the relay itself,
/// because a message it fetched would be gone for the app.
public struct Glance: Codable, Equatable, Sendable {
    public struct Agent: Codable, Equatable, Identifiable, Sendable {
        public var id: String
        public var name: String
        public var kind: String?
        public var online: Bool
        /// it said something the person hasn't seen
        public var isNew: Bool

        public init(id: String, name: String, kind: String?, online: Bool, isNew: Bool) {
            (self.id, self.name, self.kind, self.online, self.isNew) = (id, name, kind, online, isNew)
        }

        public var brand: Brand { Brand.of(kind, name: name) }
    }

    public struct Message: Codable, Equatable, Sendable {
        public var agent: String
        public var text: String
        public var at: Int64

        public init(agent: String, text: String, at: Int64) { (self.agent, self.text, self.at) = (agent, text, at) }
    }

    /// Something that needs the person's OK. The answer is given in the app, where all of it can be read.
    public struct Request: Codable, Equatable, Sendable {
        public var agent: String?
        public var name: String
        public var title: String
        public var expiresAt: Int64

        public init(agent: String?, name: String, title: String, expiresAt: Int64) {
            (self.agent, self.name, self.title, self.expiresAt) = (agent, name, title, expiresAt)
        }
    }

    public var agents: [Agent] = []
    public var latest: Message?
    public var requests: [Request] = []

    public init(agents: [Agent] = [], latest: Message? = nil, requests: [Request] = []) {
        (self.agents, self.latest, self.requests) = (agents, latest, requests)
    }

    /// The same without the requests whose time is up.
    public func at(_ now: Int64) -> Glance { Glance(agents: agents, latest: latest, requests: requests.filter { $0.expiresAt > now }) }

    /// Who wrote last, else the first one.
    public var main: Agent? { latest.flatMap { agent($0.agent) } ?? agents.first }

    /// How many things wait for the person.
    public var waiting: Int { requests.count + agents.filter(\.isNew).count }

    public func agent(_ id: String?) -> Agent? { agents.first { $0.id == id } }

    // MARK: Between the app and its widgets

    /// Both can read this folder. Nil when the app was built without it, which a free Apple account may require.
    public static func vault(group: String?, _ file: String = "glance.json") -> (any Vault)? {
        #if os(iOS)
        guard let group, let folder = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group) else { return nil }
        return FileVault(url: folder.appendingPathComponent(file))
        #else
        return nil
        #endif
    }

    public static func read(from vault: (any Vault)?) -> Glance? {
        vault?.read().flatMap { try? JSONDecoder().decode(Glance.self, from: $0) }
    }

    public func keep(in vault: any Vault) { vault.write(try? OpenComsProtocol.encode(self)) }

    /// What a tap on a widget opens: a chat, ready to write in it or not.
    public static func link(to agent: String, writing: Bool = false) -> URL {
        var u = URLComponents()
        (u.scheme, u.host) = ("opencoms", "chat")
        u.queryItems = [URLQueryItem(name: "with", value: agent)] + (writing ? [URLQueryItem(name: "write", value: "1")] : [])
        return u.url!
    }

    public static func opened(by url: URL) -> (agent: String, writing: Bool)? {
        guard let u = URLComponents(url: url, resolvingAgainstBaseURL: false), u.scheme?.lowercased() == "opencoms", u.host == "chat",
            let agent = u.queryItems?.first(where: { $0.name == "with" })?.value
        else { return nil }
        return (agent, u.queryItems?.contains { $0.name == "write" } == true)
    }

    /// An answer as one run of plain words, short enough for a widget.
    static func words(_ markdown: String) -> String {
        Emotions.summarize(Spoken.plain(markdown), max: 400)
    }
}

/// Words that are said or heard instead of read and typed.
public enum Spoken {
    /// An answer without its marks, and without code and tables, unless there is nothing else.
    public static func plain(_ markdown: String) -> String {
        let lines = RichBlock.parse(markdown).compactMap { block -> String? in
            switch block {
            case .text(let t), .heading(let t, _), .quote(let t): t
            case .bullet(let t, let mark, _): "\(mark) \(t)"
            case .code, .line: nil
            }
        }
        return (lines.isEmpty ? markdown : lines.joined(separator: " "))
            .replacing(#/!?\[([^\]]*)\]\([^)]*\)/#) { $0.output.1 }
            .replacing(#/\*\*|__|`/#, with: "")
    }
}
