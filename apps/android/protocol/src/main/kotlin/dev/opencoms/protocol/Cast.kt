package dev.opencoms.protocol

import kotlinx.serialization.Serializable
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
    /** procedural face style used when no sprite sheet is available: 0 round, 1 square, 2 tall, 3 wide */
    val face: Int = 0,
    val greeting: String,
    val voiceIds: List<String> = emptyList(),
    val locale: String? = null,
    val sprites: SpriteSheet? = null,
    /** asset folder holding character.json, sprites.png, headshot.png */
    val assetDir: String? = null,
)

data class SpriteState(val row: Int, val frames: Int, val fps: Int, val loop: Boolean)

data class SpriteSheet(val file: String, val frameW: Int, val frameH: Int, val fps: Int, val states: Map<String, SpriteState>)

/** character.json (SPEC §5, characters/schema/character.schema.json); only the fields the apps use. */
@Serializable
data class CharacterJson(
    val id: String,
    val name: String,
    val fronts: String = "any",
    val bio: String = "",
    val behavior: String = "",
    val voice: VoiceJson? = null,
    val sprites: SpritesJson? = null,
    val headshot: String? = null,
    val accent: String? = null,
    val greeting: String? = null,
)

@Serializable
data class VoiceJson(
    val voiceId: String? = null,
    val fallbacks: List<String> = emptyList(),
    val locale: String? = null,
    val rate: Float = 1f,
    val pitch: Float = 1f,
)

@Serializable
data class SpriteStateJson(val row: Int, val frames: Int, val fps: Int? = null, val loop: Boolean = true)

@Serializable
data class SpritesJson(val sheet: String, val frame: List<Int>, val fps: Int = 8, val states: Map<String, SpriteStateJson>)

@Serializable
data class CastIndexJson(val version: Int = 1, val default: String, val characters: List<String>, val fronts: Map<String, String> = emptyMap())

object Cast {
    private const val WATCH_RULES =
        "You are talking through a smartwatch. Reply in 1-3 short sentences, conclusion first. " +
            "Mark your mood with emotion tags like <<<happy>>>, <<<thinking>>>, <<<focused>>>, <<<sad>>>, <<<surprised>>> " +
            "placed before the sentence they apply to. Never use markdown, lists or emoji."

    // Built-in fallbacks matching the W5 starter cast (characters/). Real data is
    // loaded from character.json at app start via install().
    private val builtIn = listOf(
        Character("pip", "Pip", "any", "Your friendly first companion. Works offline.",
            "You are Pip. Warm, encouraging, plain-spoken. $WATCH_RULES", 0xFF7DD3FC, 1.15f, 1.05f, 0,
            "<<<happy>>> Hi, I'm Pip! <<<talking>>> Hold the button, talk, and let go. I'll answer right here."),
        Character("sage", "Sage", "claude", "A calm, thoughtful sprout.",
            "You are Sage. Thoughtful, candid and kind. $WATCH_RULES", 0xFFF2C9A0, 0.95f, 0.95f, 2,
            "<<<focused>>> Sage here. Bring me something tricky."),
        Character("spark", "Spark", "openai", "Quick, upbeat and full of ideas.",
            "You are Spark. Energetic, optimistic, practical. $WATCH_RULES", 0xFFFFE66D, 1.1f, 1.08f, 0,
            "<<<happy>>> Spark online! What are we building?"),
        Character("jinx", "Jinx", "grok", "A mischievous cosmic cat with opinions.",
            "You are Jinx. Playful, friendly-sarcastic, always lands on a real answer. $WATCH_RULES", 0xFFFF8FD8, 1.05f, 1.02f, 1,
            "<<<surprised>>> Oh, you're here. <<<happy>>> Let's make it interesting."),
        Character("atlas", "Atlas", "openrouter", "A well-travelled little planet with two moons.",
            "You are Atlas. Steady, worldly and resourceful. $WATCH_RULES", 0xFF7FB2FF, 0.9f, 1.0f, 3,
            "<<<happy>>> Atlas here. Ask me anything."),
        Character("pinch", "Pinch", "openclaw", "A scrappy, tireless crab who grabs tasks.",
            "You are Pinch. Hands-on, determined, upbeat. $WATCH_RULES", 0xFFFFD3A8, 1.25f, 1.1f, 1,
            "<<<focused>>> Pinch reporting. Give me a job."),
        // Face for Gemini connections until W5 draws a sprite sheet for it.
        Character("lumen", "Lumen", "gemini", "A bright, curious spark of light.",
            "You are a bright, curious and helpful assistant. $WATCH_RULES", 0xFF8AB4F8, 1.0f, 1.02f, 3,
            "<<<happy>>> Hi! Ask me anything."),
    )

    @Volatile var all: List<Character> = builtIn
        private set
    @Volatile var defaultId: String = "pip"
        private set
    @Volatile var fronts: Map<String, String> = builtIn.associate { it.fronts to it.id }
        private set

    val default: Character get() = byId(defaultId)

    fun byId(id: String?): Character = all.firstOrNull { it.id == id } ?: all.firstOrNull { it.id == defaultId } ?: all.first()

    /** Character for an agent kind (claude, openai, ...), using the index fronts map. */
    fun forKind(kind: String?): Character = byId(fronts[kind] ?: fronts["any"])

    /**
     * Load the cast from characters/index.json + characters/<id>/character.json.
     * [read] returns a file's text by path relative to the characters dir, or null.
     */
    fun install(read: (String) -> String?) {
        val index = read("index.json")?.let { runCatching { Protocol.json.decodeFromString(CastIndexJson.serializer(), it) }.getOrNull() } ?: return
        val loaded = index.characters.mapNotNull { id ->
            val text = read("$id/character.json") ?: return@mapNotNull null
            runCatching { fromJson(Protocol.json.decodeFromString(CharacterJson.serializer(), text), "$id") }.getOrNull()
        }
        if (loaded.isEmpty()) return
        all = loaded + builtIn.filter { b -> loaded.none { it.id == b.id } }
        defaultId = index.default
        fronts = index.fronts
    }

    fun fromJson(j: CharacterJson, assetDir: String?): Character {
        val base = builtIn.firstOrNull { it.id == j.id }
        val accent = j.accent?.removePrefix("#")?.toLongOrNull(16)?.let { if (it <= 0xFFFFFF) it or 0xFF000000 else it }
        val v = j.voice
        return Character(
            id = j.id,
            name = j.name,
            fronts = j.fronts,
            bio = j.bio.ifBlank { base?.bio.orEmpty() },
            behavior = j.behavior.ifBlank { base?.behavior.orEmpty() },
            accent = accent ?: base?.accent ?: 0xFF4FD1C5,
            voicePitch = v?.pitch ?: base?.voicePitch ?: 1f,
            voiceRate = v?.rate ?: base?.voiceRate ?: 1f,
            face = base?.face ?: 0,
            greeting = j.greeting ?: base?.greeting ?: "<<<happy>>> Hi, I'm ${j.name}!",
            voiceIds = listOfNotNull(v?.voiceId) + (v?.fallbacks ?: emptyList()),
            locale = v?.locale,
            sprites = j.sprites?.let { s ->
                SpriteSheet(
                    file = s.sheet,
                    frameW = s.frame.getOrElse(0) { 128 },
                    frameH = s.frame.getOrElse(1) { 128 },
                    fps = s.fps,
                    states = s.states.mapValues { (_, st) -> SpriteState(st.row, st.frames, st.fps ?: s.fps, st.loop) },
                )
            },
            assetDir = assetDir,
        )
    }
}

/**
 * Offline mock agent. Lets the full watch -> phone -> reply-with-voice loop be
 * demoed before the relay/bridge exist, and is the fallback when the watch
 * can't reach the phone.
 */
object MockAgent {
    const val DEMO_GREETING = "<<<happy>>> Hi! This is the OpenComs demo. <<<talking>>> Hold the button, talk, and let go. Connect your AI in the phone app to get real answers."

    private val jokes = listOf(
        "<<<happy>>> Why did the watch go to school? <<<surprised>>> To improve its time management!",
        "<<<thinking>>> I tried to catch fog yesterday. <<<sad>>> Mist.",
        "<<<happy>>> I'd tell you a UDP joke, <<<thinking>>> but you might not get it.",
    )
    private var jokeIx = 0

    fun reply(character: Character, userText: String, now: LocalTime = LocalTime.now()): String {
        val t = userText.trim()
        val lower = t.lowercase()
        return when {
            t.isEmpty() -> "<<<thinking>>> I didn't catch that. <<<happy>>> Try holding the button a bit longer."
            listOf("hello", "hi ", "hey").any { lower.startsWith(it.trim()) } && lower.length < 20 ->
                DEMO_GREETING
            "time" in lower ->
                "<<<focused>>> It's ${now.format(DateTimeFormatter.ofPattern("h:mm a"))}. <<<happy>>> Right on time."
            "joke" in lower -> jokes[jokeIx++ % jokes.size]
            "who are you" in lower || "your name" in lower ->
                "<<<happy>>> I'm the OpenComs demo. <<<talking>>> Connect Claude, ChatGPT or another AI in the phone app and you'll talk to it right here."
            "how are you" in lower -> "<<<happy>>> Running smooth, thanks for asking! <<<thinking>>> What can I do for you?"
            else ->
                "<<<happy>>> Got it: \"${t.take(80)}\". <<<thinking>>> This is demo mode, so I can only echo for now. " +
                    "<<<talking>>> Connect an AI in the phone app and your message goes straight to it."
        }
    }
}
