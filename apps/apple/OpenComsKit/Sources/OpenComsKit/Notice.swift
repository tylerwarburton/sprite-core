import Foundation
#if canImport(CryptoKit)
import CryptoKit
#else
import Crypto
#endif

/// What a notification says. Apple's push is the same for everyone ("You have a new message."), so a small part of the
/// app looks at the relay when one arrives, and writes here who it is and what they said. It only looks: the messages
/// stay at the relay until the app itself has them.
public struct Notice: Equatable, Sendable {
    public var title: String
    public var text: String
    /// whose chat a tap opens
    public var agent: String?
    var id: String

    /// Nil when there is nothing to add: then the push stays as it came.
    public static func look(computer: any Vault, glance: (any Vault)?, shown: (any Vault)?) async -> Notice? {
        await look(computer: computer, glance: glance, shown: shown, calls: .standard)
    }

    static func look(computer: any Vault, glance: (any Vault)?, shown: (any Vault)?, calls: RelayCalls) async -> Notice? {
        guard let p = computer.read().flatMap({ try? JSONDecoder().decode(Pairing.self, from: $0) }),
            let answer = try? await calls.call("GET", "\(p.relayUrl)/v0/pairs/\(p.pair)/envelopes?wait=0", token: p.token, timeout: 15), answer.ok
        else { return nil }
        let before = shown?.read().flatMap { try? JSONDecoder().decode([String].self, from: $0) } ?? []
        guard let notice = pick(from: answer.body, for: p, agents: Glance.read(from: glance)?.agents ?? [], shown: Set(before)) else { return nil }
        // Two pushes in a row say two things.
        shown?.write(try? JSONEncoder().encode(Array((before + [notice.id]).suffix(100))))
        return notice
    }

    /// The newest thing in the mailbox that the person should know and that no notification said yet.
    static func pick(from mailbox: Data, for p: Pairing, agents: [Glance.Agent], shown: Set<String>, now: Int64 = .nowMs) -> Notice? {
        struct Mail: Decodable { var envelopes: [JSONValue] }
        guard let mail = try? JSONDecoder().decode(Mail.self, from: mailbox),
            let key = try? X1.deriveKey(myPriv: p.priv, peerPub: p.bridgePub, pair: p.pair)
        else { return nil }
        let envelopes = mail.envelopes.compactMap { json -> Envelope? in
            // The same checks as in RelayLink: nobody on the way may put words in an agent's mouth.
            guard let data = try? OpenComsProtocol.encode(json), let raw = try? Envelope.decode(data), X1.accepts(raw),
                !X1.lacksProof(raw, proven: p.proven)
            else { return nil }
            return try? X1.open(raw, key: key, myPriv: p.priv)
        }
        // An older list of requests may name one that was answered since.
        let requests = envelopes.filter { $0.type == MessageType.approvalsState }.max { $0.ts < $1.ts }?.id
        return envelopes.filter { $0.type != MessageType.approvalsState || $0.id == requests }.sorted { $0.ts > $1.ts }.lazy.compactMap { notice(of: $0, agents: agents, shown: shown, now: now) }.first
    }

    private static func notice(of e: Envelope, agents: [Glance.Agent], shown: Set<String>, now: Int64) -> Notice? {
        func say(_ text: String, id: String? = nil, agent: String? = e.agent, name: String? = nil) -> Notice? {
            let id = id ?? e.id
            if shown.contains(id) { return nil }
            let known = contact(agent, in: agents)
            let text = Emotions.summarize(Spoken.plain(text), max: 180)
            return Notice(title: known?.name ?? name ?? "Your agent", text: text, agent: known?.id ?? agent, id: id)
        }
        switch e.type {
        case MessageType.msgAgent:
            guard let m = try? e.body(as: MsgAgentBody.self) else { return nil }
            return say(m.text.isEmpty ? m.summary : m.text)
        case MessageType.ask:
            return (try? e.body(as: AskBody.self)).flatMap { say($0.text) }
        case MessageType.approvalsState:
            // What it is about stays in the app, as on Android: the lock screen may be on a table.
            let open = (try? e.body(as: ApprovalsStateBody.self))?.open.filter { $0.expiresAt > now } ?? []
            return open.lazy.compactMap { say("Needs your OK", id: "ok:\($0.id)", agent: $0.agent, name: $0.agentName) }.first
        default:
            return nil
        }
    }

    /// An agent that wrote through the relay ("mcp:claude") is the one on the computer, if there is one.
    private static func contact(_ agent: String?, in agents: [Glance.Agent]) -> Glance.Agent? {
        guard let agent else { return nil }
        if let same = agents.first(where: { $0.id == agent }) { return same }
        guard Agents.isConnector(agent) else { return nil }
        let who = String(agent.dropFirst(4))
        return agents.first { !who.isEmpty && ($0.id == who || $0.kind == who) }
    }
}
