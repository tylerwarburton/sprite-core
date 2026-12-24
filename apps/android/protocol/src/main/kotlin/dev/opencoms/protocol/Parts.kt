package dev.opencoms.protocol

/**
 * Puts msg.agent.part pieces back together for one device. Parts are spoken in
 * seq order (later ones wait for gaps); the final msg.agent replaces the text,
 * and only what parts didn't already say gets spoken. Late parts are ignored.
 * [short] = say no more than a [ShortReply]; call [onFinal] with the short text too.
 */
class PartTracker(private val short: Boolean = false) {
    private class Stream {
        val parts = sortedMapOf<Int, MsgAgentPartBody>()
        var nextToSpeak = 0
        /** what was handed out to be spoken, in order */
        val spoken = mutableListOf<String>()
        var reply = ShortReply()
        /** the agent went off to do something, so what it said before may not be in the final */
        var paused = false
    }

    /** [before] = how many sentences were spoken before [speak]. */
    data class Update(val shown: String, val speak: List<MsgAgentPartBody>, val before: Int = 0)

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
        val before = s.spoken.sumOf { ShortReply.sentences(it).count() }
        while (true) {
            val next = s.parts[s.nextToSpeak++] ?: break
            val text = if (short) s.reply.take(next.text).joinToString(" ") else next.text
            if (text.isEmpty()) continue
            speak += next.copy(text = text)
            s.spoken += text
        }
        s.nextToSpeak--
        return Update(if (short) s.spoken.joinToString(" ") else s.parts.values.joinToString(" ") { it.text }, speak, before)
    }

    /** The agent stopped writing to do something first. What comes next is a new start. */
    @Synchronized
    fun onPause(replyTo: String) {
        if (replyTo in finished) return
        val s = open.getOrPut(replyTo) { Stream() }
        s.paused = true
        s.reply = ShortReply()
    }

    /** Whether any part of this reply has been spoken. */
    @Synchronized
    fun hasSpoken(replyTo: String?): Boolean = replyTo != null && (open[replyTo]?.spoken?.isNotEmpty() == true)

    /**
     * Call with the final reply text (markers stripped). Returns the text still to speak:
     * all of it when no part was spoken, the unspoken tail otherwise ("" when nothing is left
     * or the parts don't line up with the final, so nothing is said twice). After a pause the
     * final can start later than the parts did, or hold nothing of them at all.
     */
    @Synchronized
    fun onFinal(replyTo: String?, finalText: String): String {
        if (replyTo == null) return finalText
        finished += replyTo
        while (finished.size > 200) finished.remove(finished.first())
        val s = open.remove(replyTo) ?: return finalText
        if (s.spoken.isEmpty()) return finalText
        val all = norm(finalText)
        for (from in 0..(if (s.paused) s.spoken.lastIndex else 0)) {
            val said = norm(s.spoken.drop(from).joinToString(" "))
            if (all.startsWith(said)) return all.removePrefix(said).trim()
        }
        return if (s.paused) all else ""
    }

    private fun norm(t: String) = t.replace(Regex("\\s+"), " ").trim()
}
