package dev.opencoms.protocol

/**
 * One path of an official vendor mark, copied unchanged from the owner's SVG.
 * [fill] is ARGB.
 */
data class MarkPath(val d: String, val fill: Long)

/**
 * An official vendor mark (see characters/logos/logos.json for its source and
 * the owner's rule that lets us show it). [viewBox] is the square SVG size the
 * path data is drawn in; [surface] is the ARGB disc colour the mark sits on.
 */
data class BrandMark(val id: String, val viewBox: Float, val surface: Long, val paths: List<MarkPath>)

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
    fun markFor(kind: String?): BrandMark? = kind?.lowercase()?.let { BrandMarks.byBrand[it] }
}
