package dev.opencoms.protocol

/**
 * The person asks for a new chat and says nothing else. The computer has the same words (chats.ts in packages/bridge), and
 * both are tested with new-chat.json in packages/protocol/fixtures.
 */
object NewChat {
    /** What the button on the phone says for the person. */
    const val WORDS = "Start a new chat"
    const val STARTED = "New chat started."

    private const val WHO = "(?:claude(?: code)?|chat ?gpt|codex|grok|gemini|copilot|open ?claw|hermes|open ?code|kimi|ollama)"
    private const val HELLO = "(?:(?:hey|hi|hello|ok|okay|alright|so|well|now|please|um|uh) )*(?:$WHO )?"
    private const val ASK = "(?:(?:can|could|would|will) (?:you|we) |lets |i (?:want|need|would like) (?:you )?to |id like (?:you )?to )?(?:(?:please|just) )*"
    private const val START = "(?:(?:start|begin|open)(?: up)? (?:a |the )?(?:brand new|new|fresh) (?:chat|conversation)|(?:clear|reset) (?:(?:the|this|our|your|my) )?(?:chat|conversation)|(?:a )?new (?:chat|conversation))"
    private const val END = "(?: (?:with (?:me|you|$WHO)|here|now|please|for me|thanks|thank you))*"
    private val asked = Regex(HELLO + ASK + START + END)
    private val apostrophes = Regex("['’]")
    private val between = Regex("[^\\p{L}\\p{N}]+")

    fun isAsked(said: String): Boolean =
        said.length <= 100 && asked.matches(said.lowercase(java.util.Locale.ROOT).replace(apostrophes, "").replace(between, " ").trim())
}
