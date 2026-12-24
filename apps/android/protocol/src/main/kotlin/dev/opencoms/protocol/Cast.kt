package dev.opencoms.protocol

import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Who a reply is spoken as. Names, colors and logos come from [Brands]. */
data class Character(val id: String, val name: String)

/** One neutral character stands in for every AI: the apps don't read characters/ themselves. */
object Cast {
    val default = Character("agent", "Agent")
    val all: List<Character> = listOf(default)

    fun byId(id: String?): Character = all.firstOrNull { it.id == id } ?: default
}

/**
 * Offline mock agent. Lets the full watch -> phone -> reply-with-voice loop be
 * tried before any AI is connected.
 */
object MockAgent {
    const val DEMO_GREETING = "<<<happy>>> Hi! This is the OpenComs demo. <<<talking>>> Hold the button, talk, and let go. Connect an agent in the phone app to get real answers."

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
                "<<<happy>>> I'm the OpenComs demo. <<<talking>>> Connect Claude, ChatGPT or another agent in the phone app and you'll talk to it right here."
            "how are you" in lower -> "<<<happy>>> Running smooth, thanks for asking! <<<thinking>>> What can I do for you?"
            else ->
                "<<<happy>>> Got it: \"${t.take(80)}\". <<<thinking>>> This is demo mode, so I can only echo for now. " +
                    "<<<talking>>> Connect an agent in the phone app and your message goes straight to it."
        }
    }
}
