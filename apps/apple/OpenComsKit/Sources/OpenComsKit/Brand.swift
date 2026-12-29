/// How an AI looks without its logo, which most companies haven't allowed in an Apple app: its letters in its own
/// colours. The same table as the Android apps (Brands.kt and BrandMarks.kt); a test compares them.
public struct Brand: Equatable, Sendable {
    public let letters: String
    /// its colour, behind the letters
    public let color: UInt32
    /// a whole card in its colours, and what stands out on that card
    public let card: UInt32
    public let accent: UInt32

    /// words on `color`
    public static let onColor: UInt32 = 0x15161A

    public var isLight: Bool { card >> 8 & 0xFF > 0x80 }
    public var ink: UInt32 { isLight ? 0x1B1A17 : 0xFFFFFF }
    public var muted: UInt32 { isLight ? 0x625F58 : 0xA9ADB6 }

    static let all: [String: Brand] = [
        "claude": Brand(letters: "C", color: 0xE07A5F, card: 0xF5F4ED, accent: 0xA8482A),
        "claude-code": Brand(letters: "C", color: 0xE07A5F, card: 0xF5F4ED, accent: 0xA8482A),
        "chatgpt": Brand(letters: "GPT", color: 0x10A37F, card: 0x0D0D0D, accent: 0xFFFFFF),
        "openai": Brand(letters: "GPT", color: 0x10A37F, card: 0x0D0D0D, accent: 0xFFFFFF),
        "codex": Brand(letters: "</>", color: 0x10A37F, card: 0xFFFFFF, accent: 0x0D0D0D),
        "gemini": Brand(letters: "Ge", color: 0x4F8EF7, card: 0x1E1F20, accent: 0x8AB4F8),
        "google": Brand(letters: "Ge", color: 0x4F8EF7, card: 0x1E1F20, accent: 0x8AB4F8),
        "grok": Brand(letters: "Gr", color: 0xD0D3D8, card: 0x050505, accent: 0xFFFFFF),
        "xai": Brand(letters: "Gr", color: 0xD0D3D8, card: 0x050505, accent: 0xFFFFFF),
        "openrouter": Brand(letters: "OR", color: 0x7C7FF2, card: 0xFFFFFF, accent: 0x6420E0),
        "openclaw": Brand(letters: "OC", color: 0xF2545B, card: 0x1A1A1F, accent: 0xFF7A7A),
        "hermes": Brand(letters: "H", color: 0xC9A227, card: 0x0D1117, accent: 0xFFFFFF),
        "copilot": Brand(letters: "C", color: 0x3FA9F5, card: 0x24292F, accent: 0xFFFFFF),
        "opencode": Brand(letters: "Op", color: 0xD6CFC4, card: 0x000000, accent: 0xEEEEEE),
        "kimi": Brand(letters: "Ki", color: 0x5B9DFF, card: 0x000000, accent: 0xFFFFFF),
        "microsoft365": Brand(letters: "365", color: 0x5B8DEF, card: 0xFFFFFF, accent: 0x5B3FD0),
        "copilot-studio": Brand(letters: "St", color: 0x9B7BFF, card: 0xFFFFFF, accent: 0x5B3FD0),
        "ollama": Brand(letters: "Ol", color: 0xB9C2CF, card: 0xFFFFFF, accent: 0x0D0D0D),
        "lmstudio": Brand(letters: "LM", color: 0x8B7CF6, card: 0xFFFFFF, accent: 0x4F13BE),
    ]

    public static func of(_ kind: String?, name: String) -> Brand {
        if let known = kind.flatMap({ all[$0.lowercased()] }) { return known }
        let initials = name.split { $0 == " " || $0 == "-" }.prefix(2).compactMap(\.first).map { $0.uppercased() }.joined()
        return Brand(letters: initials.isEmpty ? "?" : initials, color: 0x7DD3FC, card: 0x181D25, accent: 0x7DD3FC)
    }
}
