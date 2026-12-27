package dev.opencoms.protocol

/**
 * An official vendor mark (characters/logos/logos.json records its source file
 * and the vendor's rules). The apps draw it from the drawable `logo_<id>`, a
 * round badge face rendered from the vendor's file. [surface] is that face's
 * disc colour (ARGB). [cleared] is true only where the vendor's published rules
 * allow this use; the rest are shown on the project owner's decision.
 */
data class BrandMark(val id: String, val surface: Long, val cleared: Boolean, val face: BrandFace? = null)

/** The mark filling a whole watch screen (drawable `face_<id>`): its background and a text colour that stands out on it. */
data class BrandFace(val surface: Long, val ink: Long)

/**
 * How an AI is shown in the apps: its own product name, a colour and, only
 * where the vendor allows it, its official mark. Without a mark the badge is
 * our own monogram (the name's initial on the brand colour).
 */
data class AiBrand(
    val kind: String,
    val name: String,
    val accent: Long,
    val mark: BrandMark? = null,
    /** short text on the monogram badge, chosen so no two brands look alike; defaults to the initial */
    val monogram: String? = null,
) {
    val badgeText: String get() = monogram ?: initials.take(1)

    val initials: String get() = name.split(' ', '-').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }
}

object Brands {
    /** For store and contest pictures, which may not show a vendor's logo without its permission: letters instead. The apps never set it. */
    @Volatile var lettersOnly = false

    private val table = listOf(
        AiBrand("claude", "Claude", 0xFFE07A5F),
        AiBrand("claude-code", "Claude Code", 0xFFE07A5F, monogram = "C"),
        AiBrand("chatgpt", "ChatGPT", 0xFF10A37F, monogram = "GPT"),
        AiBrand("openai", "ChatGPT", 0xFF10A37F, monogram = "GPT"),
        AiBrand("codex", "Codex", 0xFF10A37F, monogram = "</>"),
        AiBrand("gemini", "Gemini", 0xFF4F8EF7, monogram = "Ge"),
        AiBrand("google", "Gemini", 0xFF4F8EF7, monogram = "Ge"),
        AiBrand("grok", "Grok", 0xFFD0D3D8, monogram = "Gr"),
        AiBrand("xai", "Grok", 0xFFD0D3D8, monogram = "Gr"),
        AiBrand("openrouter", "OpenRouter", 0xFF7C7FF2, monogram = "OR"),
        AiBrand("openclaw", "OpenClaw", 0xFFF2545B, monogram = "OC"),
        AiBrand("hermes", "Hermes", 0xFFC9A227),
        AiBrand("copilot", "Copilot", 0xFF3FA9F5),
        AiBrand("opencode", "OpenCode", 0xFFD6CFC4, monogram = "Op"),
        AiBrand("kimi", "Kimi Code", 0xFF5B9DFF, monogram = "Ki"),
        AiBrand("copilots", "Copilot", 0xFF3FA9F5, monogram = "Co"),
        AiBrand("microsoft365", "Microsoft 365 Copilot", 0xFF5B8DEF, monogram = "365"),
        AiBrand("copilot-studio", "Copilot Studio", 0xFF9B7BFF, monogram = "St"),
        AiBrand("ms-copilot", "Personal Copilot", 0xFF8A97A8, monogram = "Me"),
        AiBrand("ollama", "Ollama", 0xFFB9C2CF, monogram = "Ol"),
        AiBrand("lmstudio", "LM Studio", 0xFF8B7CF6, monogram = "LM"),
        // Not an AI: it lends its voices to them.
        AiBrand("elevenlabs", "ElevenLabs", 0xFFE8E8EA, monogram = "EL"),
        AiBrand("computer", "My computer", 0xFFA0AEC0, monogram = "PC"),
        AiBrand("mock", "Demo", 0xFF7DD3FC),
    )

    fun of(kind: String?, name: String? = null): AiBrand {
        val found = table.firstOrNull { it.kind.equals(kind, ignoreCase = true) } ?: AiBrand(kind ?: "agent", name ?: kind ?: "Agent", 0xFF7DD3FC)
        val b = found.copy(mark = markFor(found.kind))
        return if (name != null && name.isNotBlank()) b.copy(name = name) else b
    }

    val demo: AiBrand get() = of("mock")

    /** Official mark for a brand kind, or null when the vendor hasn't allowed one. */
    fun markFor(kind: String?): BrandMark? = if (lettersOnly) null else kind?.lowercase()?.let { BrandMarks.byBrand[it] }
}
