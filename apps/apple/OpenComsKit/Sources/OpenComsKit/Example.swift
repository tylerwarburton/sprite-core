import Foundation

/// Two made-up agents, for looking around without a computer. They say what they are, and nothing leaves the device.
/// They answer through the same messages as a computer, so the app shows what it shows for real ones.
@MainActor
final class Example {
    static let helper = "example", coder = "example-2"
    private static let offers = ["An answer", "A request for my OK"]
    private static let session = "example"

    private let tell: (Envelope) -> Void
    private let pause: Duration
    private var requests: [Approval] = []
    private var count = 0

    init(pause: Duration = .milliseconds(700), tell: @escaping (Envelope) -> Void) {
        (self.pause, self.tell) = (pause, tell)
    }

    func start() {
        say(MessageType.agentsListResult, AgentsListResultBody(agents: [
            AgentInfo(id: Self.helper, name: "Example", kind: "example", characterId: Self.helper, online: true),
            AgentInfo(id: Self.coder, name: "Example 2", kind: "example", characterId: Self.coder, online: true),
        ]))
        showRequests()
        for agent in [Self.coder, Self.helper] {
            offer(agent, "Hi! I'm an example, not a real AI. What you write here stays on this device. What do you want to see?")
        }
    }

    func hear(_ e: Envelope) async {
        switch e.type {
        case MessageType.msgUser:
            guard let agent = e.agent, let text = try? e.body(as: MsgUserBody.self).text else { return }
            await answer(agent, text, to: e.id)
        case MessageType.answer:
            guard let agent = e.agent, let a = try? e.body(as: AnswerBody.self) else { return }
            if a.choice == Self.offers[1] { await ask(agent) } else { await answer(agent, a.choice == nil ? a.text : nil) }
        case MessageType.approvalsDo:
            guard let d = try? e.body(as: ApprovalsDoBody.self), let i = requests.firstIndex(where: { $0.id == d.id }) else { return }
            try? await Task.sleep(for: pause)
            let agent = requests.remove(at: i).agent ?? Self.helper
            showRequests()
            let sent = d.action == .allow
            reply(agent, sent ? "You allowed it. A real agent would send the email now. I can't, I'm an example." : "You denied it, so nothing is sent.")
            offer(agent, "What next?")
        default: break
        }
    }

    private func answer(_ agent: String, _ said: String?, to id: String? = nil) async {
        if let id { say(MessageType.status, StatusBody(state: "thinking", ref: id), agent: agent) }
        try? await Task.sleep(for: pause)
        let heard = said.map { "You wrote: \($0)\n\n" } ?? ""
        reply(agent, heard + "With your computer connected, your own AI answers here. Answers can have:\n\n- **bold words** and lists\n- [links](https://opencoms.app)\n- code:\n\n```\nprint(\"Hello\")\n```", to: id)
        offer(agent, "What next?")
    }

    private func ask(_ agent: String) async {
        try? await Task.sleep(for: pause)
        count += 1
        requests.append(Approval(
            id: "\(count)", seen: "\(count)", agent: agent, agentName: agent == Self.helper ? "Example" : "Example 2",
            title: "Send an email", summary: "Lunch on Friday", to: ["sam@example.com"],
            text: "Lunch on Friday\n\nHi Sam, shall we have lunch on Friday at noon?", expiresAt: .nowMs + 10 * 60_000, canAllow: true, state: "open"))
        showRequests()
    }

    private func showRequests() {
        say(MessageType.approvalsState, ApprovalsStateBody(session: Self.session, access: "on", items: requests, modes: [], tools: []))
    }

    private func reply(_ agent: String, _ text: String, to id: String? = nil) {
        say(MessageType.msgAgent, MsgAgentBody(text: text, segments: [Segment(text: text)], summary: text, replyTo: id), agent: agent)
    }

    private func offer(_ agent: String, _ text: String) {
        let ask = AskBody(questionId: Ulid.next(), text: text, options: Self.offers, allowFreeText: true, expiresAt: .nowMs + 24 * 60 * 60_000)
        say(MessageType.ask, ask, agent: agent)
    }

    private func say(_ type: String, _ body: some Encodable, agent: String? = nil) {
        if let e = try? Envelope(type, body, from: Sender.bridge, pair: "example", agent: agent) { tell(e) }
    }
}

/// Keeps nothing.
struct NoVault: Vault {
    func read() -> Data? { nil }
    func write(_ data: Data?) {}
}
