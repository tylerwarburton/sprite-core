package dev.opencoms.protocol

import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Starter cast, hard-coded so the apps run today. W5 (characters/) replaces
 * this with character.json + sprite sheets loaded at runtime; field names
 * follow SPEC §5 so the swap is mechanical.
 *
 * All names and looks are original. No provider names or logos.
 */
data class Character(
    val id: String,
    val name: String,
    /** default agent kind this character fronts (SPEC §5 `fronts`) */
    val fronts: String,
    val bio: String,
    val behavior: String,
    /** ARGB */
    val accent: Long,
    val voicePitch: Float = 1.0f,
    val voiceRate: Float = 1.0f,
    /** procedural face style until sprites land: 0 round, 1 square, 2 tall, 3 wide */
    val face: Int = 0,
    val greeting: String,
)

object Cast {
    private const val WATCH_RULES =
        "You are talking through a smartwatch. Reply in 1-3 short sentences, conclusion first. " +
            "Mark your mood with emotion tags like <<<happy>>>, <<<thinking>>>, <<<focused>>>, <<<sad>>>, <<<surprised>>> " +
            "placed before the sentence they apply to. Never use markdown, lists or emoji."

    val echo = Character(
        id = "echo", name = "Echo", fronts = "mock",
        bio = "Your practice buddy. Works offline.",
        behavior = "Friendly guide who helps people learn OpenComs. $WATCH_RULES",
        accent = 0xFF4FD1C5, voicePitch = 1.1f, voiceRate = 1.05f, face = 0,
        greeting = "<<<happy>>> Hi, I'm Echo! <<<talking>>> Hold the button, talk, and let go. I'll answer right here.",
    )
    val sage = Character(
        id = "sage", name = "Sage", fronts = "claude",
        bio = "Calm, careful, thinks before speaking.",
        behavior = "Thoughtful, warm and precise. $WATCH_RULES",
        accent = 0xFFE8A87C, voicePitch = 0.95f, voiceRate = 0.98f, face = 2,
        greeting = "<<<focused>>> Sage here. Bring me something tricky.",
    )
    val spark = Character(
        id = "spark", name = "Spark", fronts = "openai",
        bio = "Quick, upbeat, loves a plan.",
        behavior = "Energetic planner who turns ideas into next steps. $WATCH_RULES",
        accent = 0xFF7FD957, voicePitch = 1.15f, voiceRate = 1.1f, face = 0,
        greeting = "<<<happy>>> Spark online! What are we building?",
    )
    val volt = Character(
        id = "volt", name = "Volt", fronts = "grok",
        bio = "Witty, blunt, a little cheeky.",
        behavior = "Sharp and funny, gets to the point with a wink. $WATCH_RULES",
        accent = 0xFFB794F4, voicePitch = 0.9f, voiceRate = 1.08f, face = 1,
        greeting = "<<<surprised>>> Oh, you're here. <<<happy>>> Let's make it interesting.",
    )
    val nova = Character(
        id = "nova", name = "Nova", fronts = "openrouter",
        bio = "Curious explorer. Speaks to any model.",
        behavior = "Curious and encouraging, loves facts. $WATCH_RULES",
        accent = 0xFF63B3ED, voicePitch = 1.05f, voiceRate = 1.0f, face = 3,
        greeting = "<<<happy>>> Nova here. Ask me anything.",
    )
    val pinch = Character(
        id = "pinch", name = "Pinch", fronts = "openclaw",
        bio = "Tireless helper that gets jobs done.",
        behavior = "Practical doer who reports progress plainly. $WATCH_RULES",
        accent = 0xFFF56565, voicePitch = 0.85f, voiceRate = 1.0f, face = 1,
        greeting = "<<<focused>>> Pinch reporting. Give me a job.",
    )

    val all: List<Character> = listOf(echo, sage, spark, volt, nova, pinch)

    fun byId(id: String?): Character = all.firstOrNull { it.id == id } ?: echo
}

/**
 * Offline mock agent. Lets the full watch -> phone -> reply-with-voice loop be
 * demoed before the relay/bridge exist, and is the fallback when the watch
 * can't reach the phone.
 */
object MockAgent {
    private val jokes = listOf(
        "<<<happy>>> Why did the watch go to school? <<<surprised>>> To improve its time management!",
        "<<<thinking>>> I tried to catch fog yesterday. <<<sad>>> Mist.",
        "<<<happy>>> I'd tell you a UDP joke, <<<thinking>>> but you might not get it.",
    )
    private var jokeIx = 0

    fun reply(character: Character, userText: String, now: LocalTime = LocalTime.now()): String {
        val t = userText.trim()
        val lower = t.lowercase()
        val who = character.name
        return when {
            t.isEmpty() -> "<<<thinking>>> I didn't catch that. <<<happy>>> Try holding the button a bit longer."
            listOf("hello", "hi ", "hey").any { lower.startsWith(it.trim()) } && lower.length < 20 ->
                character.greeting
            "time" in lower ->
                "<<<focused>>> It's ${now.format(DateTimeFormatter.ofPattern("h:mm a"))}. <<<happy>>> Right on time."
            "joke" in lower -> jokes[jokeIx++ % jokes.size]
            "who are you" in lower || "your name" in lower ->
                "<<<happy>>> I'm $who. <<<talking>>> ${character.bio}"
            "how are you" in lower -> "<<<happy>>> Running smooth, thanks for asking! <<<thinking>>> What can I do for you?"
            else ->
                "<<<happy>>> Got it: \"${t.take(80)}\". <<<thinking>>> I'm $who in demo mode, so I can only echo for now. " +
                    "<<<talking>>> Add a real agent on your phone and I'll pass it along."
        }
    }
}
