import Foundation

/// Emotion markers `<<<happy>>>` and `<<<happy-2>>>` in raw agent text (SPEC.md §3). The bridge takes them out;
/// the app needs this only for an AI it asks by itself, with the person's own key.
public enum Emotions {
    public static let core = ["idle", "listening", "thinking", "talking", "happy", "sad", "surprised", "focused"]

    public static func parse(_ text: String, default defaultEmotion: String? = nil) -> [Segment] {
        var out: [Segment] = []
        var current = defaultEmotion
        var last = text.startIndex
        func push(_ chunk: Substring) {
            let t = squeeze(chunk)
            if !t.isEmpty { out.append(Segment(text: t, emotion: current)) }
        }
        for m in text.matches(of: #/<<<([a-zA-Z][a-zA-Z0-9_]*)(?:-[0-9]+)?>>>/#) {
            push(text[last..<m.range.lowerBound])
            current = m.output.1.lowercased()
            last = m.range.upperBound
        }
        push(text[last...])
        return out
    }

    public static func strip(_ text: String) -> String {
        squeeze(text.replacing(#/<<<[a-zA-Z][a-zA-Z0-9_]*(?:-[0-9]+)?>>>/#, with: " ")[...])
    }

    /// Plain and at most `max` long, counted as the other apps do (UTF-16), without cutting an emoji in half.
    public static func summarize(_ text: String, max: Int = OpenComsProtocol.maxSummaryChars) -> String {
        let clean = strip(text)
        if clean.utf16.count <= max { return clean }
        var cut = ""
        var size = 0
        for c in clean {
            size += c.utf16.count
            if size > max - 1 { break }
            cut.append(c)
        }
        if let space = cut.lastIndex(of: " "), Double(cut[..<space].utf16.count) > Double(max) * 0.6 {
            cut = String(cut[..<space])
        }
        return cut + "…"
    }

    public static func reply(_ raw: String, default defaultEmotion: String = "talking", replyTo: String? = nil) -> MsgAgentBody {
        let text = strip(raw)
        return MsgAgentBody(
            text: text, segments: parse(raw, default: defaultEmotion), summary: summarize(text), replyTo: replyTo)
    }

    private static func squeeze(_ s: Substring) -> String {
        s.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }
}
