package dev.opencoms.phone

import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.SetupActions
import dev.opencoms.protocol.SetupDoBody
import dev.opencoms.protocol.SetupJob
import dev.opencoms.protocol.SetupStateBody
import dev.opencoms.protocol.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** What we know about the program on the computer. */
enum class ComputerReach {
    /** asked, no answer yet */
    WAITING,
    /** it answers setup requests */
    READY,
    /** it answers, but its version is too old for setup from the phone */
    OLD,
    /** nothing answers: the command isn't running */
    SILENT,
}

/**
 * Runs setup on the paired computer (SPEC §3, `setup.*`): link an AI, unlink it, cancel.
 * The computer decides what each request does and reports back; this only asks and listens.
 */
class ComputerLink(
    private val scope: CoroutineScope,
    private val waitMs: Long = 12_000,
    private val news: AgentNews? = null,
    /** Is the computer connected to the relay? Null when nobody could say. */
    private val there: suspend () -> Boolean? = { null },
    private val send: suspend (type: String, body: JsonObject) -> Boolean,
) {
    private val _state = MutableStateFlow<SetupStateBody?>(null)
    val state: StateFlow<SetupStateBody?> = _state.asStateFlow()

    private val _reach = MutableStateFlow(ComputerReach.WAITING)
    val reach: StateFlow<ComputerReach> = _reach.asStateFlow()

    /**
     * The relay itself says the computer is gone. Unlike [ComputerReach.SILENT], which can also mean that this phone slept or
     * was offline while it waited. For whoever shows it when nobody is looking: the widgets.
     */
    private val _away = MutableStateFlow(false)
    val away: StateFlow<Boolean> = _away.asStateFlow()

    /** Look again. When nobody can say, it stays as it was. */
    suspend fun checkAway() {
        there()?.let { _away.value = !it }
    }

    private var timer: Job? = null
    @Volatile private var heard = false

    /** Sent with a session the computer may have dropped by restarting: repeat it once if so. */
    @Volatile private var unanswered: SetupDoBody? = null

    /** linked, off, not_installed or unknown; null when the computer hasn't said. */
    fun vendorState(id: String): String? = _state.value?.vendors?.firstOrNull { it.id == id }?.state

    fun refresh() {
        ask { send(Types.SETUP_GET, JsonObject(emptyMap())) }
    }

    /** Have the computer look for agents again. [SetupStateBody.looking] is true until it's done; an older computer can't say. */
    fun look() {
        act(SetupActions.LOOK, null)
        _state.update { it?.copy(looking = true) }
    }

    /** Being linked through the vendor's own tool, so its install goes on that way, too. */
    private val byTool = mutableSetOf<String>()

    /**
     * Link and unlink show at once; the computer's answer then replaces the guess.
     * [anyPlan]: through the vendor's own tool, which takes every plan. Only where [takesAnyPlan].
     */
    fun link(vendor: String, install: Boolean = false, anyPlan: Boolean = false) {
        if (anyPlan) byTool += vendor else if (!install) byTool -= vendor
        act(SetupActions.LINK, vendor, if (install) true else null, anyPlan = if (vendor in byTool) true else null)
        _state.update { it?.with(SetupJob(vendor, if (install) "installing" else "checking")) }
    }

    /** A new sign-in with the same account. What it has now keeps working until the new one is done. */
    fun signInAgain(vendor: String) {
        act(SetupActions.LINK, vendor, again = true)
        _state.update { it?.with(SetupJob(vendor, "checking")) }
    }

    /** Signs the vendor's tool on the computer out, then in with whichever account the person picks. */
    fun switchAccount(vendor: String) {
        act(SetupActions.LINK, vendor, switch = true)
        _state.update { it?.with(SetupJob(vendor, "checking")) }
    }

    /** Who the computer is signed in as: "me@example.com, Free plan". Null when it doesn't say. */
    fun accountLine(vendor: String): String? = _state.value?.let { accountLine(it, vendor) }

    fun takesAnyPlan(vendor: String): Boolean = _state.value?.vendors?.firstOrNull { it.id == vendor }?.anyPlan == true

    fun canSwitch(vendor: String): Boolean = _state.value?.vendors?.firstOrNull { it.id == vendor }?.canSwitch == true

    fun unlink(vendor: String) {
        act(SetupActions.UNLINK, vendor)
        news?.unlinked(vendor)
        _state.update { s -> s?.copy(job = s.job?.takeIf { it.vendor != vendor }, jobs = s.jobs?.filter { it.vendor != vendor }, vendors = s.vendors.map { if (it.id == vendor) it.copy(state = "off", detail = null) else it }) }
    }

    /** Ask it to update itself. It decides to what, and restarts when it isn't answering anyone. */
    fun update() {
        act(SetupActions.UPDATE, null)
        _state.update { s -> s?.copy(update = s.update?.copy(state = "updating", note = null)) }
    }

    /** Stop linking this one. An older computer stops whatever it's doing, so it's asked only when that is this one. */
    fun cancel(vendor: String) {
        if (_state.value?.jobOf(vendor) != null) act(SetupActions.CANCEL, vendor)
    }

    /** Should OpenComs start when the person signs in to the computer? */
    fun startWithComputer(on: Boolean) {
        act(SetupActions.STARTUP, null, on = on)
        _state.update { s -> s?.copy(startup = s.startup?.copy(on = on, note = null)) }
    }

    /** Should the computer stay awake while it's plugged in and OpenComs runs? */
    fun keepAwake(on: Boolean) {
        act(SetupActions.AWAKE, null, on = on)
        _state.update { s -> s?.copy(awake = s.awake?.copy(on = on, note = null)) }
    }

    /** May the person's other chats on that computer message this phone? [vendor]: only that agent's, one of [dev.opencoms.protocol.SetupReach.tools]. */
    fun reachFromChats(on: Boolean, vendor: String? = null) {
        act(SetupActions.REACH, vendor, on = on)
        _state.update { s ->
            s?.copy(reach = s.reach?.let { r ->
                val tools = r.tools?.map { if (vendor == null || it.vendor == vendor) it.copy(on = on) else it }
                r.copy(on = if (vendor == null) on else tools.orEmpty().any { it.on }, note = null, tools = tools)
            })
        }
    }

    /** The other chats there still have the old address. */
    fun addressReplaced() {
        val r = _state.value?.reach?.takeIf { it.on } ?: return
        // Only the ones that had it.
        r.tools?.filter { it.on }?.forEach { reachFromChats(true, it.vendor) } ?: reachFromChats(true)
    }

    /** Copies the address there and opens [vendor]'s own page to paste it. */
    fun openPage(vendor: String) {
        act(SetupActions.PAGE, vendor)
        _state.update { s -> s?.copy(reach = s.reach?.copy(note = null)) }
    }

    /** Before the phone forgets this computer: nobody could turn these off from here any more. */
    fun stopAll(): List<JsonObject> = _state.value?.let { s ->
        listOfNotNull(SetupActions.STARTUP.takeIf { s.startup?.on == true }, SetupActions.AWAKE.takeIf { s.awake?.on == true }, SetupActions.REACH.takeIf { s.reach?.on == true })
            .map { body(SetupDoBody(s.session, it, on = false)) }
    }.orEmpty()

    private fun act(action: String, vendor: String?, install: Boolean? = null, switch: Boolean? = null, on: Boolean? = null, again: Boolean? = null, anyPlan: Boolean? = null) {
        val session = _state.value?.session ?: return refresh()
        submit(SetupDoBody(session, action, vendor, install, switch, on, again, anyPlan), retry = true)
    }

    private fun body(b: SetupDoBody) = Protocol.json.encodeToJsonElement(SetupDoBody.serializer(), b).jsonObject

    private fun submit(body: SetupDoBody, retry: Boolean) {
        unanswered = if (retry) body else null
        ask { send(Types.SETUP_DO, body(body)) }
    }

    /**
     * Send, then work out from the silence what's wrong on the other side. Ask a second
     * time halfway: the first can get lost while the phone wakes up or changes network.
     */
    private fun ask(block: suspend () -> Boolean) {
        heard = false
        timer?.cancel()
        scope.launch { block() }
        timer = scope.launch {
            delay(waitMs / 2)
            send(Types.SETUP_GET, JsonObject(emptyMap()))
            delay(waitMs / 2)
            _state.update { it?.copy(looking = null) }
            _reach.value = when {
                !heard -> ComputerReach.SILENT
                // It has answered this before, so it's only slow.
                _state.value != null -> ComputerReach.READY
                else -> ComputerReach.OLD
            }
            if (heard || there() != false) return@launch
            // It may only be starting again, after an update for example.
            delay(waitMs)
            if (there() == false && !heard) _away.value = true
        }
    }

    /** The computer said something else, so it's running. */
    fun onHeard() {
        heard = true
        _away.value = false
        if (_reach.value == ComputerReach.SILENT) _reach.value = if (_state.value != null) ComputerReach.READY else ComputerReach.WAITING
    }

    fun onState(s: SetupStateBody) {
        timer?.cancel()
        _away.value = false
        _reach.value = ComputerReach.READY
        _state.value = s
        news?.onState(s)
        val again = unanswered
        unanswered = null
        if (again != null && again.session != s.session && s.control == "ok") submit(again.copy(session = s.session), retry = false)
    }

    fun clear() {
        timer?.cancel()
        unanswered = null
        news?.clear()
        _state.value = null
        _away.value = false
        _reach.value = ComputerReach.WAITING
    }
}

/** How linking [vendor] is going, or how it ended. */
internal fun SetupStateBody.jobOf(vendor: String): SetupJob? = (jobs ?: listOfNotNull(job)).firstOrNull { it.vendor == vendor }

/** Being linked right now. */
internal fun SetupStateBody.linking(): List<SetupJob> = (jobs ?: listOfNotNull(job)).filter { it.step in RUNNING }

/** Another one that has to end first: only on a computer that links one at a time. */
internal fun SetupStateBody.ahead(vendor: String): SetupJob? = if (jobs != null) null else linking().firstOrNull { it.vendor != vendor }

private fun SetupStateBody.with(j: SetupJob) = copy(job = j, jobs = jobs?.filter { it.vendor != j.vendor }?.plus(j))

internal fun accountLine(s: SetupStateBody, vendor: String): String? {
    val v = s.vendors.firstOrNull { it.id == vendor } ?: return null
    val plan = v.plan?.let { if (it.endsWith("plan", ignoreCase = true)) it else "$it plan" }
    return listOfNotNull(v.account, plan).joinToString(", ").ifEmpty { null }
}

/**
 * The settings page to offer when GitHub refuses the account (no plan, or Copilot CLI is off).
 * Computers up to 0.1.6 send the start of GitHub's own words, newer ones a sentence naming the page.
 */
internal fun blockedPage(vendor: String, note: String?): String? =
    COPILOT_SETTINGS.takeIf { vendor == "copilot" && note != null && ("policy settings" in note || "Copilot settings" in note) }

internal const val COPILOT_SETTINGS = "https://github.com/settings/copilot"

/** The page that shows the computer's screen (`npx opencoms screen`), for a sign-in that has to finish there. */
internal fun screenUrl(s: SetupStateBody?): String? = s?.screen?.takeIf { u ->
    runCatching { java.net.URI(u) }.getOrNull()?.let { it.scheme == "https" && !it.host.isNullOrEmpty() } == true
}

/** The sign-in page the computer named, if the phone may open it ([Vendor.signInHosts]). */
internal fun signInUrl(vendor: String, url: String?): String? {
    val u = runCatching { java.net.URI(url ?: return null) }.getOrNull() ?: return null
    val host = u.host?.lowercase() ?: return null
    val ok = u.scheme == "https" && u.userInfo == null && Vendors.byId(vendor)?.signInHosts.orEmpty().any { host == it || host.endsWith(".$it") }
    return if (ok) url else null
}
