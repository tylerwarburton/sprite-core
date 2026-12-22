package dev.opencoms.protocol

/**
 * Puts msg.agent.part pieces back together for one device. Parts are spoken in
 * seq order (later ones wait for gaps); the final msg.agent replaces the text,
 * and only what parts didn't already say gets spoken. Late parts are ignored.
 */
class PartTracker {
    private class Stream {
        val parts = sortedMapOf<Int, MsgAgentPartBody>()
        var nextToSpeak = 0
        val spoken = StringBuilder()
    }

    data class Update(val shown: String, val speak: List<MsgAgentPartBody>)

    private val open = LinkedHashMap<String, Stream>()
    private val finished = LinkedHashSet<String>()

    /** null = ignore (duplicate, or the final already arrived). */
    @Synchronized
    fun onPart(p: MsgAgentPartBody): Update? {
        if (p.replyTo in finished) return null
        val s = open.getOrPut(p.replyTo) { Stream() }
        if (p.seq in s.parts || p.seq < s.nextToSpeak) return null
        s.parts[p.seq] = p
        val speak = mutableListOf<MsgAgentPartBody>()
        while (true) {
            val next = s.parts[s.nextToSpeak] ?: break
            speak += next
            if (s.spoken.isNotEmpty()) s.spoken.append(' ')
            s.spoken.append(next.text)
            s.nextToSpeak++
        }
        return Update(s.parts.values.joinToString(" ") { it.text }, speak)
    }

    /** Whether any part of this reply has been spoken. */
    @Synchronized
    fun hasSpoken(replyTo: String?): Boolean = replyTo != null && (open[replyTo]?.spoken?.isNotEmpty() == true)

    /**
     * Call with the final reply text (markers stripped). Returns the text still to speak:
     * all of it when no part was spoken, the unspoken tail otherwise ("" when nothing is left
     * or the parts don't line up with the final, so nothing is said twice).
     */
    @Synchronized
    fun onFinal(replyTo: String?, finalText: String): String {
        if (replyTo == null) return finalText
        finished += replyTo
        while (finished.size > 200) finished.remove(finished.first())
        val s = open.remove(replyTo) ?: return finalText
        if (s.spoken.isEmpty()) return finalText
        val said = norm(s.spoken.toString())
        val all = norm(finalText)
        return if (all.startsWith(said)) all.removePrefix(said).trim() else ""
    }

    private fun norm(t: String) = t.replace(Regex("\\s+"), " ").trim()
}
