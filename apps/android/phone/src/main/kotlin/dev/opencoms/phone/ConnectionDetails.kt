package dev.opencoms.phone

import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.SetupStateBody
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
    val signIn: String,
    val model: String? = null,
    val health: Health,
    val status: String,
    val usage: List<UsageRow> = emptyList(),
    /** why there is no usage to show */
    val usageNote: String? = null,
    /** the vendor's own usage page */
    val usageUrl: String? = null,
)

/** What a provider said about the key saved on this phone. */
data class KeyCheck(val problem: String? = null, val usage: List<UsageRow> = emptyList())

/** Whether the paired computer can be reached right now. Every screen asks here, so they can't disagree. */
internal fun computerHealth(relay: RelayState, reach: ComputerReach): Pair<Health, String> = when {
    relay == RelayState.OFFLINE -> Health.BAD to "Can't reach the computer"
    relay != RelayState.ONLINE -> Health.CHECKING to "Connecting…"
    reach == ComputerReach.SILENT -> Health.BAD to "The computer isn't answering"
    reach == ComputerReach.WAITING -> Health.CHECKING to "Checking…"
    else -> Health.GOOD to "Ready"
}

object ConnectionDetails {
    /** Pages where each vendor shows usage itself. */
    private val planPages = mapOf(
        "claude" to "https://claude.ai/settings/usage",
        "chatgpt" to "https://chatgpt.com/settings/usage",
        "copilot" to "https://github.com/settings/copilot",
    )
    private val keyPages = mapOf(
        "claude" to "https://console.anthropic.com/settings/usage",
        "chatgpt" to "https://platform.openai.com/usage",
        "gemini" to "https://aistudio.google.com/usage",
        "grok" to "https://console.x.ai",
        "openrouter" to "https://openrouter.ai/activity",
    )

    /** AIs this phone calls itself, then everything that runs on the paired computer. */
    fun all(
        keys: List<Connection>, checks: Map<String, KeyCheck>,
        agents: List<AgentInfo>, relay: RelayState, reach: ComputerReach, setup: SetupStateBody?,
        now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(),
    ): List<ConnectionDetail> =
        keys.mapNotNull { onPhone(it, checks[it.vendor]) } +
            if (relay == RelayState.UNPAIRED) emptyList() else onComputer(agents, relay, reach, setup, now, zone)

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
            keyPages[v.id],
        )
    }

    private fun onComputer(agents: List<AgentInfo>, relay: RelayState, reach: ComputerReach, setup: SetupStateBody?, now: Long, zone: ZoneId): List<ConnectionDetail> {
        val computer = setup?.computer ?: "Your computer"
        val (health, status) = computerHealth(relay, reach)
        val seen = mutableSetOf<String>()
        return agents.filter { it.kind != "mock" }.mapNotNull { a ->
            val v = Vendors.byId(a.vendor)
            val info = setup?.vendors?.firstOrNull { it.id == a.vendor }
            val plan = a.auth == "subscription"
            if (plan && info != null && info.state != "linked") return@mapNotNull null
            val name = if (v != null && seen.add(v.id)) v.name else a.name
            val usage = if (plan) info?.usage?.limits.orEmpty().map { row(it, now, zone) } else emptyList()
            ConnectionDetail(
                "pc:${a.id}", a.vendor, name, a.kind, computer,
                when {
                    plan -> info?.detail?.replaceFirstChar { it.uppercase() } ?: "Your ${v?.name ?: a.name} plan"
                    a.auth == "api-key" -> "API key, saved on the computer"
                    else -> "Runs on the computer"
                },
                null, health, status, usage,
                when {
                    usage.isNotEmpty() || a.auth == "local" -> null
                    !plan -> "The computer doesn't report this."
                    a.vendor == "chatgpt" -> "ChatGPT doesn't share this with other apps."
                    a.vendor == "grok" -> "Grok doesn't share this with other apps. On the computer, type /usage in Grok."
                    reach == ComputerReach.OLD -> "Update OpenComs on the computer to see this."
                    a.vendor == "claude" -> "Claude reports this when it answers. Send it a message first."
                    else -> "$name didn't report this."
                },
                if (plan) planPages[a.vendor] else keyPages[a.vendor],
            )
        }
    }

    internal fun row(l: UsageLimit, now: Long, zone: ZoneId): UsageRow {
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
            l.resetsAt?.let { "Resets ${whenText(it, now, zone)}" },
        )
    }

    private fun number(x: Double) = if (x == Math.rint(x)) x.toLong().toString() else String.format(Locale.US, "%.1f", x)

    internal fun whenText(at: Long, now: Long, zone: ZoneId): String {
        val t = Instant.ofEpochMilli(at).atZone(zone)
        val days = t.toLocalDate().toEpochDay() - Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
        val format = when {
            days == 0L -> "'at' h:mm a"
            days in 1L..6L -> "EEEE 'at' h:mm a"
            else -> "MMM d"
        }
        return DateTimeFormatter.ofPattern(format, Locale.US).format(t)
    }

    /** Asks the provider about a key saved on this phone. Costs nothing: no message is sent to a model. */
    suspend fun check(c: Connection): KeyCheck {
        val v = Vendors.byId(c.vendor) ?: return KeyCheck("Unknown agent")
        if (v.id == "openrouter") return openRouter(v, c)
        return KeyCheck(DirectBackend.verify(v, c.apiKey).exceptionOrNull()?.let(::plain))
    }

    private suspend fun openRouter(v: Vendor, c: Connection): KeyCheck = withContext(Dispatchers.IO) {
        try {
            val (code, body) = Http.call("GET", "${v.baseUrl}/key", DirectBackend.bearer(c.apiKey), null)
            when (code) {
                in 200..299 -> KeyCheck(usage = openRouterUsage(body))
                401, 403 -> KeyCheck("OpenRouter refused this key")
                else -> KeyCheck("OpenRouter returned error $code")
            }
        } catch (e: Exception) {
            KeyCheck(plain(e))
        }
    }

    private fun plain(e: Throwable) = if (e is java.io.IOException) "Couldn't reach it. Check the phone's internet." else e.message ?: "Something went wrong"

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
