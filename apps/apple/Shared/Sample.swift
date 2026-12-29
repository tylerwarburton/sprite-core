import OpenComsKit
import Foundation

extension Glance {
    /// For the place where people choose a widget, before there is anything of their own to show.
    static let sample = Glance(
        agents: [("claude", "Claude"), ("chatgpt", "ChatGPT"), ("gemini", "Gemini"), ("grok", "Grok")]
            .map { Agent(id: $0.0, name: $0.1, kind: $0.0, online: true, isNew: $0.0 == "claude") },
        latest: Message(agent: "claude", text: "You have two things left today: the dentist at 3, and dinner with Sam at 7.", at: Int64(Date.now.timeIntervalSince1970 * 1000)))
}
