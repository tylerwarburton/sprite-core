package dev.opencoms.protocol

/**
 * How an AI is shown in the apps: its own product name and a colour.
 * No logos or mascots; a plain badge with the name's initial.
 */
data class AiBrand(val kind: String, val name: String, val accent: Long) {
    val initials: String get() = name.split(' ', '-').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }
}

object Brands {
    private val table = listOf(
        AiBrand("claude", "Claude", 0xFFE07A5F),
        AiBrand("claude-code", "Claude Code", 0xFFE07A5F),
        AiBrand("chatgpt", "ChatGPT", 0xFF10A37F),
        AiBrand("openai", "ChatGPT", 0xFF10A37F),
        AiBrand("codex", "Codex", 0xFF10A37F),
        AiBrand("gemini", "Gemini", 0xFF4F8EF7),
        AiBrand("google", "Gemini", 0xFF4F8EF7),
        AiBrand("grok", "Grok", 0xFFD0D3D8),
        AiBrand("xai", "Grok", 0xFFD0D3D8),
        AiBrand("openrouter", "OpenRouter", 0xFF7C7FF2),
        AiBrand("openclaw", "OpenClaw", 0xFFF2545B),
        AiBrand("hermes", "Hermes", 0xFFC9A227),
        AiBrand("copilot", "Copilot", 0xFF3FA9F5),
        AiBrand("computer", "My computer", 0xFFA0AEC0),
        AiBrand("mock", "Demo", 0xFF7DD3FC),
    )

    fun of(kind: String?, name: String? = null): AiBrand {
        val b = table.firstOrNull { it.kind.equals(kind, ignoreCase = true) } ?: AiBrand(kind ?: "agent", name ?: kind ?: "Agent", 0xFF7DD3FC)
        return if (name != null && name.isNotBlank()) b.copy(name = name) else b
    }

    val demo: AiBrand get() = of("mock")
}
