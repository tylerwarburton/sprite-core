package dev.opencoms.phone

import dev.opencoms.protocol.AgentInfo

/**
 * Who the watch can talk to. The phone shows everyone; the watch keeps the
 * list short: where one vendor has several agents, it gets only the main one,
 * which hands work to the others. The computer says which one that is.
 */
internal object WatchAgents {
    /** True if the same vendor has another agent marked as its main one. */
    fun isHelper(agent: AgentInfo, all: List<AgentInfo>): Boolean =
        agent.vendor != null && agent.primary != true && all.any { it.vendor == agent.vendor && it.primary == true }

    /** [only]: limit the watch to this one contact. If it isn't there now, the watch keeps the normal list. */
    fun pick(all: List<Hub.Contact>, only: String? = null): List<Hub.Contact> {
        val list = all.filterNot { it.helper }
        return list.filter { it.id == only }.ifEmpty { list }
    }
}
