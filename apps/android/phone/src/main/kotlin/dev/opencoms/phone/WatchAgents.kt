package dev.opencoms.phone

/**
 * Who the watch can talk to. The phone shows everyone; the watch keeps the
 * list short, so of OpenClaw's agents it gets only the main one, which hands
 * work to the others.
 */
internal object WatchAgents {
    /** The bridge names OpenClaw's other agents "openclaw:<agent>"; the main one is plain "openclaw". */
    private const val OPENCLAW_OTHERS = "pc:openclaw:"

    /** [only]: limit the watch to this one contact. If it isn't there now, the watch keeps the normal list. */
    fun pick(all: List<Hub.Contact>, only: String? = null): List<Hub.Contact> {
        val list = all.filterNot { it.id.startsWith(OPENCLAW_OTHERS) }
        return list.filter { it.id == only }.ifEmpty { list }
    }
}
