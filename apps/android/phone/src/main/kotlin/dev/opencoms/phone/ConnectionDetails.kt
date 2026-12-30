package dev.opencoms.phone

import android.content.Context
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.AgentModels
import dev.opencoms.protocol.Problem
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.SetupStateBody
import dev.opencoms.protocol.SetupVendorInfo
import dev.opencoms.protocol.UsageLimit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One allowance or amount. [part] (0 to 1) draws a bar. */
data class UsageRow(val label: String, val value: String, val part: Float? = null, val hint: String? = null)

enum class Health { GOOD, CHECKING, BAD }

/** Everything we know about one way of reaching an AI. Usage is only what the vendor reports, never an estimate. */
data class ConnectionDetail(
    val id: String,
    val vendorId: String?,
    val name: String,
    val kind: String,
    val where: String,
    /** null: it runs on the computer by itself */
    val signIn: String?,
    val model: String? = null,
    val health: Health,
    val status: String,
    val usage: List<UsageRow> = emptyList(),
    /** why there is no usage to show */
    val usageNote: String? = null,
    /** the vendor's own usage page */
    val usageUrl: String? = null,
    /** several agents behind one connection, each with its model if it says */
    val agents: List<Pair<String, String?>> = emptyList(),
    /** for an agent that runs by itself: the machine it's on, which may not be the one it's reached through */
    val runsOn: String? = null,
)

/** What a provider said about the key saved on this phone. */
data class KeyCheck(val problem: String? = null, val usage: List<UsageRow> = emptyList())

/** Whether the paired computer can be reached right now. Every screen asks here, so they can't disagree. */
internal fun computerHealth(relay: RelayState, reach: ComputerReach, trouble: Problem? = null): Pair<Health, String> = when {
    relay == RelayState.OFFLINE && trouble != null -> Health.BAD to trouble.title.removeSuffix(".")
    relay == RelayState.OFFLINE -> Health.BAD to "Can't reach the computer"
    relay != RelayState.ONLINE -> Health.CHECKING to "Connecting…"
    trouble == Problems.COMPUTER_OLD -> Health.BAD to trouble.title.removeSuffix(".")
    reach == ComputerReach.SILENT -> Health.BAD to "The computer isn't answering"
    reach == ComputerReach.WAITING -> Health.CHECKING to "Checking…"
    else -> Health.GOOD to "Ready"
}

object ConnectionDetails {
    /** AIs this phone calls itself, then everything that runs on the paired computer. */
    fun all(
        keys: List<Connection>, checks: Map<String, KeyCheck>,
        agents: List<AgentInfo>, relay: RelayState, reach: ComputerReach, setup: SetupStateBody?, models: List<AgentModels> = emptyList(),
        now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(),
        /** the phone is set to 17:00 instead of 5:00 PM */
        clock24: Boolean = false,
        trouble: Problem? = null,
    ): List<ConnectionDetail> =
        keys.mapNotNull { onPhone(it, checks[it.vendor]) } +
            if (relay == RelayState.UNPAIRED) emptyList() else onComputer(agents, relay, reach, setup, models, now, zone, clock24, trouble)

    private fun onPhone(c: Connection, check: KeyCheck?): ConnectionDetail? {
        val v = Vendors.byId(c.vendor) ?: return null
        return ConnectionDetail(
            "phone:${v.id}", v.id, v.name, v.id, "This phone", "API key, saved on this phone", c.model.ifEmpty { null },
            when {
                check == null -> Health.CHECKING
                check.problem != null -> Health.BAD
                else -> Health.GOOD
            },
            if (check == null) "Checking…" else check.problem ?: "Key works",
            check?.usage.orEmpty(),
            when {
                check?.usage.orEmpty().isNotEmpty() || check == null -> null
                v.id == "openrouter" -> "OpenRouter didn't answer."
                else -> "${v.name} doesn't share this with a normal API key."
            },
            v.keyUsageUrl,
        )
    }

    private fun onComputer(agents: List<AgentInfo>, relay: RelayState, reach: ComputerReach, setup: SetupStateBody?, models: List<AgentModels>, now: Long, zone: ZoneId, clock24: Boolean, trouble: Problem?): List<ConnectionDetail> {
        val computer = setup?.computer ?: "Your computer"
        val (health, status) = computerHealth(relay, reach, trouble)
        val seen = mutableSetOf<String>()
        return agents.filter { it.kind != "mock" }.mapNotNull { a ->
            val v = Vendors.byId(a.vendor)
            val info = setup?.vendors?.firstOrNull { it.id == a.vendor }
            if (v?.style == ApiStyle.COMPUTER) return@mapNotNull if (seen.add(v.id)) local(v, agents.filter { it.vendor == v.id }, computer, health, status, info, models, setup?.computer) else null
            val plan = a.auth == "subscription"
            if (plan && info != null && info.state != "linked") return@mapNotNull null
            val name = if (v != null && seen.add(v.id)) v.name else a.name
            val usage = if (plan) info?.usage?.limits.orEmpty().map { row(it, now, zone, clock24) } else emptyList()
            ConnectionDetail(
                "pc:${a.id}", a.vendor, name, a.kind, computer,
                when {
                    plan -> setup?.let { accountLine(it, a.vendor.orEmpty()) } ?: info?.detail?.replaceFirstChar { it.uppercase() } ?: "Your ${v?.name ?: a.name} plan"
                    a.auth == "api-key" -> "API key, saved on the computer"
                    else -> "Runs on the computer"
                },
                health = health, status = status, usage = usage,
                usageNote = when {
                    usage.isNotEmpty() || a.auth == "local" -> null
                    !plan -> "The computer doesn't report this."
                    a.vendor == "chatgpt" -> "ChatGPT doesn't share this with other apps."
                    reach == ComputerReach.OLD -> "Update OpenComs on the computer to see this."
                    a.vendor == "claude" -> "Claude reports this when it answers. Send it a message first."
                    else -> "$name didn't report this."
                },
                usageUrl = Vendors.byId(a.vendor)?.let { if (plan) it.planUsageUrl else it.keyUsageUrl },
            )
        }
    }

    /** An agent that runs there by itself. OpenClaw can be several, which share everything but their model. */
    private fun local(v: Vendor, agents: List<AgentInfo>, computer: String, health: Health, status: String, info: SetupVendorInfo?, models: List<AgentModels>, named: String?): ConnectionDetail {
        fun modelOf(a: AgentInfo) = models.firstOrNull { it.agent == a.id }?.used()?.name
        val problem = info?.detail?.let { Problems.of(v.id, v.name, it, Problems.Way.ON_COMPUTER).on(named) }?.takeIf { it.known && health == Health.GOOD }
        val one = agents.singleOrNull()
        return ConnectionDetail(
            "pc:${v.id}", v.id, v.name, v.id, computer, null, one?.let(::modelOf),
            if (problem != null) Health.BAD else health, problem?.title ?: status,
            agents = if (one == null) agents.sortedByDescending { it.primary == true }.map { it.name to modelOf(it) } else emptyList(),
            runsOn = Places.machine(info?.runs, computer),
        )
    }

    internal fun row(l: UsageLimit, now: Long, zone: ZoneId, clock24: Boolean = false): UsageRow {
        val used = l.used
        val total = l.total
        val percent = l.usedPercent ?: if (used != null && total != null && total > 0) used / total * 100 else null
        return UsageRow(
            l.name,
            when {
                used != null && total != null -> "${number(used)} of ${number(total)}"
                percent != null -> "${Math.round(percent)}% used"
                l.state == "reached" -> "Used up"
                l.state == "near" -> "Almost used up"
                l.state == "ok" -> "Within the limit"
                else -> "In use"
            },
            percent?.let { (it / 100).toFloat().coerceIn(0f, 1f) },
            l.resetsAt?.let { "Resets ${whenText(it, now, zone, clock24)}" },
        )
    }

    private fun number(x: Double) = if (x == Math.rint(x)) x.toLong().toString() else String.format(Locale.US, "%.1f", x)

    internal fun whenText(at: Long, now: Long, zone: ZoneId, clock24: Boolean = false): String {
        val t = Instant.ofEpochMilli(at).atZone(zone)
        val days = t.toLocalDate().toEpochDay() - Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
        val time = if (clock24) "HH:mm" else "h:mm a"
        val format = when {
            days == 0L -> "'at' $time"
            days in 1L..6L -> "EEEE 'at' $time"
            else -> "MMM d"
        }
        return DateTimeFormatter.ofPattern(format, Locale.US).format(t)
    }

    /** Asks the provider about a key saved on this phone. Costs nothing: no message is sent to a model. */
    suspend fun check(context: Context, c: Connection): KeyCheck {
        val v = Vendors.byId(c.vendor) ?: return KeyCheck("Unknown agent")
        if (v.id == "openrouter") return openRouter(context, v, c)
        return KeyCheck(DirectBackend.verify(v, c.apiKey).exceptionOrNull()?.let { plain(context, v, it) })
    }

    private suspend fun openRouter(context: Context, v: Vendor, c: Connection): KeyCheck = withContext(Dispatchers.IO) {
        try {
            val (code, body) = Http.call("GET", "${v.baseUrl}/key", DirectBackend.bearer(c.apiKey), null)
            when (code) {
                in 200..299 -> KeyCheck(usage = openRouterUsage(body))
                401, 403 -> KeyCheck("OpenRouter refused this key")
                else -> KeyCheck("OpenRouter returned error $code")
            }
        } catch (e: Exception) {
            KeyCheck(plain(context, v, e))
        }
    }

    private fun plain(context: Context, v: Vendor, e: Throwable) = if (e is java.io.IOException) PhoneNet.line(context, v.name, e) else e.message ?: "Something went wrong"

    /** https://openrouter.ai/docs/api/api-reference/api-keys/get-current-key : amounts in US dollars. */
    internal fun openRouterUsage(body: String): List<UsageRow> {
        val d = (Protocol.json.parseToJsonElement(body) as? JsonObject)?.get("data") as? JsonObject ?: return emptyList()
        fun JsonObject.amount(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
        return buildList {
            val limit = d.amount("limit")
            val left = d.amount("limit_remaining")
            if (limit != null && left != null && limit > 0) {
                val every = (d["limit_reset"] as? JsonPrimitive)?.contentOrNull
                add(UsageRow("Key limit", "${dollars(limit - left)} of ${dollars(limit)}", ((limit - left) / limit).toFloat().coerceIn(0f, 1f), every?.let { "Resets $it" }))
            }
            d.amount("usage_daily")?.let { add(UsageRow("Today", dollars(it))) }
            d.amount("usage_monthly")?.let { add(UsageRow("This month", dollars(it))) }
            val free = d["free_model_daily_requests"] as? JsonObject
            val used = free?.amount("used")
            val total = free?.amount("limit")
            if (used != null && total != null && total > 0) add(UsageRow("Free-model messages today", "${number(used)} of ${number(total)}", (used / total).toFloat().coerceIn(0f, 1f)))
        }
    }

    private fun dollars(x: Double) = if (x > 0 && x < 0.01) "under $0.01" else "$" + String.format(Locale.US, "%.2f", x)
}
