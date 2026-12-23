package dev.opencoms.phone

import dev.opencoms.protocol.AgentInfo

/**
 * Who the watch can talk to. The phone shows everyone; the watch keeps the
 * list short: where one vendor has several agents, it gets only the main one,
 * which hands work to the others. The computer says which one that is.
 */
internal object WatchAgents {
    /** True if the same vendor has another agent marked as its main one. */
    fun isHelper(agent: AgentInfo, all: List<AgentInfo>): Boolean {
        val group = all.filter { agent.vendor != null && it.vendor == agent.vendor }
        if (group.any { it.primary == true }) return agent.primary != true
        // Bridges from before `primary` don't mark one, but they name the others "<main id>:<agent>".
        return group.any { agent.id.startsWith("${it.id}:") }
    }

    /** [only]: limit the watch to this one contact. If it isn't there now, the watch keeps the normal list. */
    fun pick(all: List<Hub.Contact>, only: String? = null): List<Hub.Contact> {
        val list = all.filterNot { it.helper }
        return list.filter { it.id == only }.ifEmpty { list }
    }
}
