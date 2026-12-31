import Foundation

/// What Apple's recognizer heard so far. It gives the whole text again and again, but after a pause it may start over
/// with only the new words. Then the earlier ones are kept here.
public struct Heard: Equatable, Sendable {
    private var kept = ""
    private var now = ""
    private var paused = false

    public init() {}

    public var words: String { Self.join(kept, now) }

    /// `pause`: the recognizer says that this stretch of speech is over.
    public mutating func add(_ text: String, pause: Bool = false) {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        // Some versions send an empty text at the end.
        if text.isEmpty { return }
        if startsOver(text) { keep() }
        now = text
        paused = pause
    }

    /// The next words come from a new recognizer.
    public mutating func keep() {
        (kept, now, paused) = (words, "", false)
    }

    private func startsOver(_ text: String) -> Bool {
        guard let first = now.split(separator: " ").first else { return false }
        if paused { return !text.lowercased().hasPrefix(first.lowercased()) }
        return text.count * 2 < now.count
    }

    public static func join(_ a: String, _ b: String) -> String {
        [a, b].map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }.joined(separator: " ")
    }
}
