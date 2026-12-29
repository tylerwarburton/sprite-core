package dev.opencoms.phone

import dev.opencoms.protocol.AgentPlace
import dev.opencoms.protocol.SetupStateBody

/** Where an agent runs, for the person: always the computer's name, and never a guess. */
internal object Places {
    fun of(setup: SetupStateBody?, vendor: String?): AgentPlace? = setup?.vendors?.firstOrNull { it.id == vendor }?.runs

    /** The machine it runs on. Null: the computer couldn't tell, or is too old to say. */
    fun machine(p: AgentPlace?, computer: String): String? = when (p?.on) {
        "here" -> computer
        "elsewhere" -> p.name ?: "Another computer"
        else -> null
    }

    /** One line for an agent that is linked. */
    fun line(p: AgentPlace?, computer: String): String = when (val m = machine(p, computer)) {
        null -> "Through $computer.\nWhere it runs isn't known."
        computer -> "Runs on $computer"
        else -> "Runs on ${m.replaceFirstChar { if (p?.name == null) it.lowercaseChar() else it }}, through $computer"
    }

    /** The few words under a name in a list. */
    fun short(p: AgentPlace?, computer: String): String = when (p?.on) {
        "here" -> "on $computer"
        "elsewhere" -> "on ${p.name ?: "another computer"}"
        else -> "through $computer"
    }

    /** On "Add an agent". [state]: what the computer said about it. */
    fun found(state: String?, p: AgentPlace?, computer: String): String? = when (state) {
        "off" -> "Found ${short(p, computer)}"
        "not_installed" -> if (p?.on == "elsewhere") "Not answering ${short(p, computer)}" else "Not found on $computer"
        else -> null
    }

    /** OpenComs signs in to these itself. */
    private val NO_TOOL = listOf(Vendors.chatgpt, Vendors.microsoft365, Vendors.copilotStudio)

    /** Whether the vendor's own tool, which its plan needs, is on the computer yet. Null: it needs none, or the computer didn't say. */
    fun tool(v: Vendor, s: SetupStateBody): String? {
        if (v.style == ApiStyle.COMPUTER || v in NO_TOOL) return null
        val computer = s.computer ?: "your computer"
        return when (s.vendors.firstOrNull { it.id == v.id }?.state) {
            null -> null
            "not_installed" -> "Not on $computer yet"
            else -> "Already on $computer"
        }
    }
}
