import Foundation
import Observation

public enum Agents {
    /// It writes through the relay's address for agents instead of the computer ("mcp" or "mcp:name").
    public static func isConnector(_ id: String?) -> Bool { id == "mcp" || id?.hasPrefix("mcp:") == true }

    /// The order before the person changes it: the same as in the Android app (Vendors.kt).
    static let usual = ["claude", "chatgpt", "gemini", "grok", "copilot", "opencode", "kimi", "microsoft365", "copilot-studio",
                        "openrouter", "openclaw", "hermes", "ollama", "lmstudio"]
}

/// Somebody to talk to: an agent on the computer, or one that wrote through the relay.
public struct Contact: Identifiable, Hashable, Sendable {
    public var id: String
    public var name: String
    public var online: Bool
}

/// One line of a chat.
public struct ChatItem: Codable, Equatable, Identifiable, Sendable {
    public var id: String
    /// the contact it belongs to
    public var agent: String
    public var mine: Bool
    public var text: String
    public var at: Int64
    /// mine: it never left this phone
    public var unsent: Bool?
    /// theirs: the message it answers
    public var replyTo: String?
    /// theirs: names of what came with it; this version can't open those
    public var files: [String]?
    /// theirs: a question the agent waits for, who really asked, and what the person said
    public var ask: AskBody?
    public var askedBy: String?
    public var answer: String?

    public func isOpenQuestion(at now: Int64 = .nowMs) -> Bool { ask != nil && answer == nil && ask!.expiresAt > now }
}

/// The whole app without its screens: pairing, agents, chats and requests for the person's OK.
@MainActor @Observable
public final class Companion {
    public private(set) var link = LinkState.unpaired
    public private(set) var trouble: Trouble?
    public private(set) var items: [ChatItem] = []
    /// what each agent is doing about the last message, by contact
    public private(set) var doing: [String: String] = [:]
    /// the start of an answer that is still being written, by contact
    public private(set) var writing: [String: String] = [:]
    /// what agents want to do that needs the person's OK
    public private(set) var requests: [Approval] = []
    /// requests whose answer is on its way
    public private(set) var deciding: Set<String> = []
    /// contacts with something the person hasn't seen
    public private(set) var unread: Set<String> = []
    /// the chat on the screen
    public var showing: String? { didSet { markRead() } }
    /// a chat that a widget opened to write in, until its keyboard is up
    public var writeTo: String?
    private var agents: [AgentInfo] = []
    /// the contacts from first to last, as the person wants them
    private var order: [String] = []

    private struct Kept: Codable {
        var agents: [AgentInfo] = []
        var items: [ChatItem] = []
        var unread: Set<String> = []
        /// missing in what an earlier version kept
        var order: [String]?
    }

    private struct Writing {
        var contact: String
        var parts: [Int: String] = [:]
    }

    @ObservationIgnored private let secrets: any Vault
    @ObservationIgnored private let chats: any Vault
    /// the pairings this phone left and whose relay hasn't heard it yet
    @ObservationIgnored private let left: any Vault
    @ObservationIgnored private var leaving = false
    /// Where Apple reaches this device, once the person allowed notifications. The relay hears it each time the app connects.
    @ObservationIgnored public var pushAddress: String? { didSet { if pushAddress != oldValue { registerPush() } } }
    /// the address the relay has already
    @ObservationIgnored private var registered: String?
    @ObservationIgnored private let calls: RelayCalls
    /// only for tests against a relay on the same computer
    @ObservationIgnored @_spi(Tests) public var allowsPlainHttp = false
    /// The computer always offers the agent that only repeats. It isn't an AI, so people don't see it.
    @ObservationIgnored @_spi(Tests) public var showsTestAgent = false
    @ObservationIgnored private var pairing: Pairing?
    @ObservationIgnored private var relay: RelayLink?
    /// messages without an answer so far, id to contact
    @ObservationIgnored private var pending: [String: String] = [:]
    @ObservationIgnored private var unheard: Set<String> = []
    @ObservationIgnored private var parts: [String: Writing] = [:]
    @ObservationIgnored private var session: String?
    @ObservationIgnored private var active = false
    /// answers in the computer's place
    @ObservationIgnored private var example: Example?

    static let maxItems = 2000

    /// `isNewInstall`: what `secrets` still holds is from before the app was deleted, and the person expects it to be gone.
    public convenience init(secrets: any Vault, chats: any Vault, left: any Vault, isNewInstall: Bool = false) {
        self.init(secrets: secrets, chats: chats, left: left, isNewInstall: isNewInstall, calls: .standard)
    }

    /// For looking around without a computer. It keeps nothing and sends nothing.
    public static func withExamples() -> Companion { withExamples(pause: .milliseconds(700)) }

    static func withExamples(pause: Duration) -> Companion {
        let c = Companion(secrets: NoVault(), chats: NoVault(), left: NoVault())
        c.link = .online
        let example = Example(pause: pause) { [weak c] in c?.receive($0) }
        c.example = example
        example.start()
        c.unread = []
        return c
    }

    public var isExample: Bool { example != nil }

    init(secrets: any Vault, chats: any Vault, left: any Vault, isNewInstall: Bool, calls: RelayCalls) {
        self.secrets = secrets
        self.chats = chats
        self.left = left
        self.calls = calls
        if let kept = chats.read().flatMap({ try? JSONDecoder().decode(Kept.self, from: $0) }) {
            (agents, items, unread) = (kept.agents, kept.items, kept.unread)
            order = kept.order ?? []
        }
        if let p = secrets.read().flatMap({ try? JSONDecoder().decode(Pairing.self, from: $0) }) {
            if isNewInstall {
                rememberLeaving(p)
                secrets.write(nil)
            } else {
                pairing = p
                link = .connecting
            }
        }
    }

    /// In the person's order. Anyone who isn't in it yet comes last.
    public var contacts: [Contact] {
        let usual = agents.enumerated().sorted { a, b in (rank(a.element), a.offset) < (rank(b.element), b.offset) }.map(\.element)
        let known = usual.filter { $0.kind != "mock" || showsTestAgent }.map { Contact(id: $0.id, name: $0.name, online: $0.online) }
        // An agent that was unlinked, or wrote from elsewhere: what it said is still there.
        let others = Set(items.map(\.agent)).subtracting(agents.map(\.id)).sorted()
        let all = known + others.map { Contact(id: $0, name: name(of: $0), online: Agents.isConnector($0)) }
        let places = Dictionary(order.enumerated().map { ($1, $0) }) { a, _ in a }
        return all.filter { places[$0.id] != nil }.sorted { places[$0.id]! < places[$1.id]! } + all.filter { places[$0.id] == nil }
    }

    private func rank(_ a: AgentInfo) -> Int { Agents.usual.firstIndex(of: a.vendor ?? a.id) ?? Agents.usual.count }

    /// The person's own order, with everyone who is in `contacts`.
    public func arrange(_ ids: [String]) {
        var next = ids.makeIterator()
        let moved = Set(ids)
        let all = order + ids.filter { !order.contains($0) }
        // An agent that isn't here right now keeps its place.
        order = all.map { moved.contains($0) ? next.next()! : $0 }
        keep()
    }

    /// For the widgets. Without a computer there is nothing to show.
    public var glance: Glance {
        if link == .unpaired { return Glance() }
        let kinds = Dictionary(agents.map { ($0.id, $0.vendor ?? $0.kind) }) { a, _ in a }
        let last = items.last { !$0.mine }
        return Glance(
            agents: contacts.map { c in
                let kind = kinds[c.id] ?? (c.id.hasPrefix("mcp:") ? String(c.id.dropFirst(4)) : nil)
                return Glance.Agent(id: c.id, name: c.name, kind: kind, online: c.online, isNew: unread.contains(c.id))
            },
            latest: last.map { Glance.Message(agent: $0.agent, text: Glance.words($0.text), at: $0.at) },
            requests: requests.sorted { $0.expiresAt < $1.expiresAt }
                .map { Glance.Request(agent: $0.agent, name: $0.agentName, title: $0.title, expiresAt: $0.expiresAt) })
    }

    /// Opens the chat a widget names, if there is one.
    public func open(_ url: URL) -> Bool {
        guard let (agent, writing) = Glance.opened(by: url) else { return false }
        if contacts.contains(where: { $0.id == agent }) {
            showing = agent
            if writing { writeTo = agent }
        }
        return true
    }

    public func name(of contact: String) -> String {
        if let known = agents.first(where: { $0.id == contact }) { return known.name }
        return contact.hasPrefix("mcp:") ? String(contact.dropFirst(4)).capitalized : contact == "mcp" ? "Agent" : contact
    }

    public func chat(with contact: String) -> [ChatItem] { items.filter { $0.agent == contact } }

    // MARK: Pairing

    /// Is this text from an OpenComs code that this app can use?
    public func check(_ text: String) throws(Trouble) -> PairingLink {
        guard let link = try? PairingLink(text) else { throw .notACode }
        guard link.isEncrypted || (allowsPlainHttp && link.secure) else { throw .notEncrypted }
        return link
    }

    /// Takes the place of an earlier computer. The chats stay.
    public func pair(_ link: PairingLink) async throws(Trouble) {
        let new: Pairing
        do { new = try await calls.claim(link) } catch { throw error as? Trouble ?? .pairingFailed }
        // Also for a new code of the same computer: this phone just joined that pairing again, with a new key.
        if let pairing { rememberLeaving(pairing, pushToo: pairing.pair != new.pair) }
        let old = relay
        relay = nil
        forget()
        pairing = new
        save(new)
        await old?.stop()
        self.link = .connecting
        if active { connect() }
        Task { await sayGoodbye() }
    }

    public func unpair() async {
        if let pairing { rememberLeaving(pairing) }
        let old = relay
        relay = nil
        pairing = nil
        secrets.write(nil)
        forget()
        agents = []
        keep()
        link = .unpaired
        await old?.stop()
        await sayGoodbye()
    }

    private var farewells: [Farewell] {
        get { left.read().flatMap { try? JSONDecoder().decode([Farewell].self, from: $0) } ?? [] }
        set { left.write(newValue.isEmpty ? nil : try? JSONEncoder().encode(newValue)) }
    }

    private func rememberLeaving(_ p: Pairing, pushToo: Bool = true) {
        farewells = (farewells + [Farewell(relayUrl: p.relayUrl, pair: p.pair, token: p.token, push: pushToo ? pushAddress : nil)]).suffix(5)
    }

    /// Asks each relay this phone left to forget it. What fails is tried again when the app opens or the network is back.
    private func sayGoodbye() async {
        if leaving { return }
        leaving = true
        defer { leaving = false }
        var asked: [Farewell] = []
        while let old = farewells.first(where: { !asked.contains($0) }) {
            asked.append(old)
            if await calls.leave(old) { farewells.removeAll { $0 == old } }
        }
    }

    private func forget() {
        (trouble, session, registered) = (nil, nil, nil)
        (doing, writing, parts, pending) = ([:], [:], [:], [:])
        (requests, deciding, unheard) = ([], [], [])
    }

    // MARK: While the app is open

    /// The app came to the front.
    public func activate() {
        active = true
        connect()
        Task { await sayGoodbye() }
    }

    /// The app left the screen. Answers wait at the relay for up to a day.
    public func deactivate() {
        active = false
        guard let relay else { return }
        Task { await relay.stop() }
        if pairing != nil { link = .connecting }
    }

    private func connect() {
        guard let pairing else { return }
        if relay == nil {
            // Told apart from an earlier computer's, whose last words may still be on their way.
            relay = RelayLink(pairing, calls: calls) { [weak self, pair = pairing.pair, token = pairing.token] event in
                await self?.on(event, pair: pair, token: token)
            }
        }
        let relay = relay
        Task { await relay?.nudge() }
    }

    private func on(_ event: RelayLink.Event, pair: String, token: String) async {
        guard pairing?.pair == pair, pairing?.token == token else { return }
        switch event {
        case .state(let s, let t):
            let back = s == .online && link != .online
            (link, trouble) = (active ? s : .connecting, t)
            if back {
                refresh()
                registerPush()
            }
        case .proven:
            pairing?.proven = true
            if let pairing { save(pairing) }
        case .moved(let to):
            pairing?.relayUrl = to
            if let pairing { save(pairing) }
        case .message(let e): receive(e)
        }
    }

    private func registerPush() {
        guard let pushAddress, pushAddress != registered, link == .online, let relay else { return }
        Task {
            if await relay.register(push: pushAddress), self.relay === relay { registered = pushAddress }
        }
    }

    /// Asks the computer which agents it has and what waits for an OK.
    public func refresh() {
        for type in [MessageType.agentsList, MessageType.approvalsGet] {
            Task { _ = await post(type, EmptyBody()) }
        }
    }

    /// Nil when the relay has it.
    private func post(_ type: String, _ body: some Encodable, id: String = Ulid.next(), agent: String? = nil) async -> Trouble? {
        if let example {
            guard var e = try? Envelope(type, body, from: Sender.phone, pair: "example", agent: agent) else { return nil }
            e.id = id
            await example.hear(e)
            return nil
        }
        guard let relay, let pairing else { return .noInternet }
        guard var e = try? Envelope(type, body, from: Sender.phone, pair: pairing.pair, agent: agent) else { return .relayDown }
        e.id = id
        return await relay.send(e)
    }

    // MARK: Talking

    public func send(_ text: String, to contact: String) {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        // The agent waits for an answer to its question, so that is what the next words are.
        if let question = items.last(where: { $0.agent == contact && !$0.mine }), question.isOpenQuestion() {
            answer(question, text)
            return
        }
        let item = ChatItem(id: Ulid.next(), agent: contact, mine: true, text: text, at: .nowMs)
        add(item)
        send(item)
    }

    /// Once more, with the same id, so the computer can't take it for a second message.
    public func resend(_ item: ChatItem) {
        guard item.mine, item.unsent == true else { return }
        change(item.id) { $0.unsent = nil }
        send(item)
    }

    private func send(_ item: ChatItem) {
        let contact = item.agent
        let waits = !Agents.isConnector(contact)
        if waits {
            pending[item.id] = contact
            unheard.insert(item.id)
            doing[contact] = "Sending"
        }
        Task {
            let trouble = await post(MessageType.msgUser, MsgUserBody(text: item.text, shows: ["markdown"], device: "phone"), id: item.id, agent: contact)
            if let trouble {
                change(item.id) { $0.unsent = true }
                finish(item.id)
                if link != .unpaired { self.trouble = trouble }
                return
            }
            guard waits else { return }
            try? await Task.sleep(for: .seconds(8))
            if unheard.contains(item.id), pending[item.id] != nil { doing[contact] = "Waiting for your computer" }
        }
    }

    public func answer(_ question: ChatItem, _ said: String) {
        guard let ask = question.ask, question.isOpenQuestion() else { return }
        let said = said.trimmingCharacters(in: .whitespacesAndNewlines)
        let bare = said.trimmingCharacters(in: CharacterSet(charactersIn: ".!?")).lowercased()
        let choice = ask.options?.first { $0.trimmingCharacters(in: .whitespaces).lowercased() == bare }
        // At once, so a second tap can't answer again.
        change(question.id) { $0.answer = choice ?? said }
        Task {
            let body = AnswerBody(questionId: ask.questionId, choice: choice, text: choice == nil ? said : nil)
            if let trouble = await post(MessageType.answer, body, agent: question.askedBy) {
                change(question.id) { $0.answer = nil }
                self.trouble = trouble
            }
        }
    }

    /// Allow or deny what an agent wants to do.
    public func decide(_ request: Approval, allow: Bool) {
        // One answer at a time: a second tap never turns a Deny into an Allow.
        guard let session, requests.contains(request), !deciding.contains(request.id), request.canAllow || !allow else { return }
        deciding.insert(request.id)
        Task {
            _ = await post(MessageType.approvalsDo, ApprovalsDoBody(session: session, action: allow ? .allow : .deny, id: request.id, seen: request.seen))
            // It stays until the computer says how it ended. Without a word, offer the buttons again and look at how it stands.
            try? await Task.sleep(for: .seconds(12))
            if deciding.remove(request.id) != nil { refresh() }
        }
    }

    public func deleteChats() {
        (items, unread) = ([], [])
        keep()
    }

    // MARK: Hearing

    @_spi(Tests) public func receive(_ e: Envelope) {
        do {
            switch e.type {
            case MessageType.agentsListResult:
                agents = try e.body(as: AgentsListResultBody.self).agents
                keep()
            case MessageType.approvalsState:
                let s = try e.body(as: ApprovalsStateBody.self)
                session = s.session
                requests = s.open
                deciding.formIntersection(requests.map(\.id))
            case MessageType.status:
                let s = try e.body(as: StatusBody.self)
                guard let about = s.about else { return }
                unheard.remove(about)
                guard let contact = pending[about] else { return }
                switch s.state {
                case "received": doing[contact] = "Received"
                case "thinking": doing[contact] = "Thinking"
                case "working": doing[contact] = s.note ?? "Working"
                default: break // the answer itself says the rest
                }
            case MessageType.msgAgentPart:
                let p = try e.body(as: MsgAgentPartBody.self)
                // The whole answer is here already.
                if items.contains(where: { $0.replyTo == p.replyTo }) { return }
                let contact = pending[p.replyTo] ?? self.contact(for: e.agent)
                parts[p.replyTo, default: Writing(contact: contact)].parts[p.seq] = p.text
                doing[contact] = nil
                writing[contact] = parts[p.replyTo]!.parts.sorted { $0.key < $1.key }.map(\.value).joined(separator: " ")
            case MessageType.msgAgent:
                let m = try e.body(as: MsgAgentBody.self)
                let contact = m.replyTo.flatMap { pending[$0] } ?? self.contact(for: e.agent)
                if let replyTo = m.replyTo { finish(replyTo) }
                let files = m.attachments?.map { $0.name ?? $0.title ?? $0.url ?? $0.kind }
                add(ChatItem(id: e.id, agent: contact, mine: false, text: m.text.isEmpty ? m.summary : m.text, at: e.ts, replyTo: m.replyTo, files: files))
            case MessageType.ask:
                let a = try e.body(as: AskBody.self)
                add(ChatItem(id: e.id, agent: contact(for: e.agent), mine: false, text: a.text, at: e.ts, ask: a, askedBy: e.agent))
            default: break
            }
        } catch {
            // Written by something this version can't read. The rest goes on.
        }
    }

    /// An agent that wrote through the relay ("mcp:openclaw") is the one we already know, if there is one.
    private func contact(for agent: String?) -> String {
        guard let agent else { return "mcp" }
        guard Agents.isConnector(agent) else { return agent }
        let who = agent.dropFirst(4)
        let known = agents.filter { !who.isEmpty && ($0.id == who || $0.vendor.map { $0 == who } == true || $0.kind == who) }
        return (known.first { $0.id == who || $0.primary == true } ?? known.first)?.id ?? agent
    }

    /// Nothing more comes for this message.
    private func finish(_ id: String) {
        unheard.remove(id)
        let contact = pending.removeValue(forKey: id)
        if let contact, !pending.values.contains(contact) { doing[contact] = nil }
        if let w = parts.removeValue(forKey: id) { writing[w.contact] = nil }
    }

    // MARK: Keeping

    private func add(_ item: ChatItem) {
        // The relay sends again what it wasn't told we have.
        if items.contains(where: { $0.id == item.id }) { return }
        items.append(item)
        if items.count > Self.maxItems { items.removeFirst(items.count - Self.maxItems) }
        if !item.mine && item.agent != showing { unread.insert(item.agent) }
        keep()
    }

    private func change(_ id: String, _ edit: (inout ChatItem) -> Void) {
        guard let i = items.firstIndex(where: { $0.id == id }) else { return }
        edit(&items[i])
        keep()
    }

    private func markRead() {
        if let showing, unread.remove(showing) != nil { keep() }
    }

    private func keep() {
        // From now on a new one comes after everyone who is here. Before the computer's list, nobody has a place.
        if !agents.isEmpty {
            let new = contacts.map(\.id).filter { !order.contains($0) }
            if !new.isEmpty { order += new }
        }
        chats.write(try? OpenComsProtocol.encode(Kept(agents: agents, items: items, unread: unread, order: order)))
    }

    private func save(_ p: Pairing) { secrets.write(try? OpenComsProtocol.encode(p)) }
}
