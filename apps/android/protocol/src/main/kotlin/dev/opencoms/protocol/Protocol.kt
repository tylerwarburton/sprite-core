package dev.opencoms.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.serializer
import java.security.SecureRandom

/**
 * Kotlin mirror of packages/protocol (SPEC.md §3). The TS types + JSON Schema
 * are the source of truth; ProtocolFixturesTest decodes the shared fixtures to
 * keep the two in step.
 */
object Protocol {
    const val VERSION = 0
    const val MAX_ENVELOPE_BYTES = 256 * 1024
    /** What both apps can show in a reply (msg.user `shows`). */
    val SHOWS = listOf("markdown", "image", "video", "audio", "file") + AnswerButton.KINDS
    /** Pages to fill in, only for agents the person switched them on for. */
    const val SCREEN = "screen"
    const val MAX_SUMMARY_CHARS = 120

    /** The phone rings for urgent messages at most this often in 24 hours, and in [URGENT_BURST_MS]: a few in a row are fine, on and on is not. */
    const val URGENT_PER_DAY = 30
    const val URGENT_BURST = 5
    const val URGENT_BURST_MS = 10 * 60_000L

    /** Wear OS Data Layer message path between phone and watch. */
    const val WEAR_PATH = "/opencoms/v0/env"

    /** Pair id used for the phone<->watch link before any bridge is paired. */
    const val LOCAL_PAIR = "p_local"

    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }
}

object Types {
    const val AGENTS_LIST = "agents.list"
    const val AGENTS_LIST_RESULT = "agents.list.result"
    const val MSG_USER = "msg.user"
    const val STATUS = "status"

    /** Stop working on a message. */
    const val STOP = "stop"
    const val MSG_AGENT = "msg.agent"
    const val MSG_AGENT_PART = "msg.agent.part"
    const val ASK = "ask"
    const val ANSWER = "answer"
    const val THREAD_NEW = "thread.new"
    const val THREAD_NEW_RESULT = "thread.new.result"
    const val PING = "ping"
    const val PONG = "pong"

    /** Phone and watch: the urgent call was answered or put off on the other one. */
    const val URGENT_STOP = "urgent.stop"

    /** Phone and watch: the person read these messages on the other one. */
    const val MSG_READ = "msg.read"
    const val MOOD = "mood"
    const val PAIR_ACCEPT = "pair.accept"
    const val SETUP_GET = "setup.get"
    const val SETUP_DO = "setup.do"
    const val SETUP_STATE = "setup.state"
    const val MODELS_GET = "models.get"
    const val MODELS_SET = "models.set"
    const val MODELS_STATE = "models.state"
    const val NOTE_GET = "note.get"
    const val NOTE_STATE = "note.state"
    const val VOICE_GET = "voice.get"
    const val VOICE_STATE = "voice.state"
    const val APPROVALS_GET = "approvals.get"
    const val APPROVALS_DO = "approvals.do"
    const val APPROVALS_STATE = "approvals.state"
    const val FILE_GET = "file.get"
    const val FILE_PART = "file.part"

    /** An agent does something on the phone or watch, and what became of it. */
    const val DEVICE_DO = "device.do"
    const val DEVICE_DID = "device.did"
    const val ABOUT = "about"
    const val UNSUPPORTED = "unsupported"
}

object Senders {
    const val PHONE = "phone"
    const val WATCH = "watch"
    const val BRIDGE = "bridge"
    const val MCP = "mcp"
}

object StatusStates {
    const val RECEIVED = "received"
    const val THINKING = "thinking"
    const val WORKING = "working"
    const val DONE = "done"
    const val ERROR = "error"
}

val CORE_EMOTIONS = listOf("idle", "listening", "thinking", "talking", "happy", "sad", "surprised", "focused")

@Serializable
data class Envelope(
    val v: Int = Protocol.VERSION,
    val id: String,
    val ts: Long,
    val pair: String,
    val from: String,
    val type: String,
    val agent: String? = null,
    val thread: String? = null,
    val body: JsonObject = JsonObject(emptyMap()),
) {
    val isEncrypted: Boolean get() = body.containsKey("\$enc")

    fun <T> bodyAs(serializer: KSerializer<T>): T = Protocol.json.decodeFromJsonElement(serializer, body)

    inline fun <reified T> bodyAs(): T = bodyAs(serializer<T>())

    fun encode(): String {
        val s = Protocol.json.encodeToString(serializer(), this)
        val size = s.toByteArray(Charsets.UTF_8).size
        require(size <= Protocol.MAX_ENVELOPE_BYTES) {
            "envelope $id is $size bytes; limit ${Protocol.MAX_ENVELOPE_BYTES}. Send large payloads by ref."
        }
        return s
    }

    companion object {
        fun decode(s: String): Envelope = Protocol.json.decodeFromString(serializer(), s)

        fun decode(bytes: ByteArray): Envelope = decode(bytes.toString(Charsets.UTF_8))

        inline fun <reified T> make(
            type: String,
            body: T,
            from: String,
            pair: String = Protocol.LOCAL_PAIR,
            agent: String? = null,
            thread: String? = null,
            id: String = Ulid.next(),
            ts: Long = System.currentTimeMillis(),
        ): Envelope = Envelope(
            id = id, ts = ts, pair = pair, from = from, type = type, agent = agent, thread = thread,
            body = Protocol.json.encodeToJsonElement(serializer<T>(), body).jsonObject,
        )
    }
}

@Serializable
data class AudioRef(val mime: String, val b64: String? = null, val ref: String? = null)

@Serializable
data class MsgUserBody(
    val text: String? = null,
    val audio: AudioRef? = null,
    /** the msg.agent this answers. The phone sends it to whoever wrote that one */
    val replyTo: String? = null,
    val attachments: List<Attachment>? = null,
    /** what this device can show in a reply: "markdown" and attachment kinds; null = plain text only */
    val shows: List<String>? = null,
    /** where the person is, "watch" or "phone"; the phone fills it in */
    val device: String? = null,
    /** the person's own words on how this agent should answer, at most 4000 characters; "" = none */
    val wishes: String? = null,
    /** what the agent may do on this device while it answers ([DeviceDoBody.ACTIONS]); null = nothing */
    val can: List<String>? = null,
)

@Serializable
data class StatusBody(
    val state: String,
    val note: String? = null,
    val ref: String? = null,
    val replyTo: String? = null,
    /** the steps of the agent's own plan. Null: it has none */
    val progress: Progress? = null,
    /** [Types.STOP] works for this message */
    val canStop: Boolean? = null,
) {
    /** id of the msg.user this status is about (ref, or replyTo from older senders) */
    val about: String? get() = ref ?: replyTo
}

@Serializable
data class Progress(val done: Int, val total: Int)

/** [ref] = id of the msg.user to stop working on. */
@Serializable
data class StopBody(val ref: String)

/** One thing an agent does on the phone or watch (SPEC.md, "Doing things on the device"). Which fields count depends on [action]. */
@Serializable
data class DeviceDoBody(
    /** id of the msg.user the agent is answering */
    val ref: String,
    val action: String,
    /** timer: 1 to 86400 */
    val seconds: Int? = null,
    /** timer, alarm */
    val label: String? = null,
    /** alarm: "07:30", 24 hours, the device's own time zone */
    val time: String? = null,
    /** navigate: a place; text: a phone number, null = the person picks who gets it */
    val to: String? = null,
    /** open: one of [PAGES] */
    val page: String? = null,
    /** open "connect": what to fill in, as in [NewConnection]. Never a key */
    val url: String? = null,
    val name: String? = null,
    val header: String? = null,
    /** event */
    val title: String? = null,
    /** event: "2027-01-05T19:00" in the device's own time zone, or "2027-01-05" for a whole day */
    val start: String? = null,
    val end: String? = null,
    val place: String? = null,
    val notes: String? = null,
    /** text */
    val text: String? = null,
    /** music: "play", "pause", "next" or "previous" */
    val press: String? = null,
    /** music "play": a song, an artist or a kind of music. Null: whatever was playing goes on */
    val find: String? = null,
    /** volume: 0 to 100, of music and spoken answers */
    val percent: Int? = null,
    /** quiet: Do Not Disturb */
    val on: Boolean? = null,
) {
    companion object {
        val ACTIONS = listOf("timer", "alarm", "navigate", "open", "event", "text", "music", "volume", "quiet", "look")

        /** "connect" is the page in OpenComs to add a connection for this agent, the others are the device's own settings. */
        val PAGES = listOf("connect", "settings", "wifi", "bluetooth", "sound", "display", "battery", "notifications", "location", "apps", "storage", "date", "accessibility")
    }
}

/** What became of the device.do with the id [ref]. */
@Serializable
data class DeviceDidBody(val ref: String, val state: String, val look: DeviceLook? = null) {
    companion object {
        const val DONE = "done"

        /** ready, and the person presses the last button */
        const val WAITING = "waiting"

        /** the person hasn't allowed it */
        const val OFF = "off"
        const val CANT = "cant"

        /** it came too late, so nothing happened */
        const val LATE = "late"
    }
}

/** What an agent sees after "look"; null = this device doesn't know. */
@Serializable
data class DeviceLook(
    val device: String,
    /** the page of OpenComs in front, in plain words: never what's on it, never another app */
    val screen: String? = null,
    /** percent */
    val battery: Int? = null,
    val charging: Boolean? = null,
    /** media volume, percent */
    val volume: Int? = null,
    /** when the next alarm rings, ms epoch */
    val alarm: Long? = null,
    val zone: String? = null,
)

@Serializable
data class Segment(val text: String, val emotion: String? = null, val audio: AudioRef? = null)

/** Something sent along with a message. A file's contents come separately, by [id] (file.get). */
@Serializable
data class Attachment(
    /** image, video, audio, file, link or card; show any other as a file */
    val kind: String,
    val url: String? = null,
    val title: String? = null,
    val text: String? = null,
    val mime: String? = null,
    val ref: String? = null,
    val id: String? = null,
    val name: String? = null,
    /** bytes */
    val size: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null,
    /** tiny JPEG as base64, shown until the file is there */
    val thumb: String? = null,
)

/** Asks whoever offered a file for one piece of it. */
@Serializable
data class FileGetBody(val id: String, val part: Int)

/** One piece of a file ([b64] and [parts]), or [error] when it can't be had any more. */
@Serializable
data class FilePartBody(val id: String, val part: Int, val parts: Int? = null, val b64: String? = null, val error: String? = null)

@Serializable
data class MsgAgentBody(
    val text: String,
    val segments: List<Segment>,
    val attachments: List<Attachment>? = null,
    val summary: String,
    val replyTo: String? = null,
    /** Why this can't wait: the phone may ring like a call and shows this line. */
    val urgent: String? = null,
    /** Where the agent wrote from, when that isn't the paired computer: "Duet". A label, never proof of who it is. */
    val via: String? = null,
    /** From the phone to the watch only: this isn't an answer, something went wrong. [summary] says what, and nothing is read aloud. */
    val problem: ProblemBody? = null,
) {
    /** What is said out loud. [text] can hold more: formatting, tables, code. */
    val spoken: String get() = segments.joinToString(" ") { it.text }
}

/** What to do about an error, for its card. */
@Serializable
data class ProblemBody(
    /** whole sentences, in this order */
    val steps: List<String>,
    /** the web page where that is done, and what opens it: "Open Copilot settings" */
    val url: String? = null,
    val label: String? = null,
    /** what one tap can do, see [Fixes] */
    val fix: String? = null,
)

object Fixes {
    /** opens this agent's page in the phone app */
    const val AGENT = "agent"
    /** sends the question again */
    const val RETRY = "retry"
}

/** Streaming piece of an agent reply: whole sentences, no markers. The final msg.agent always wins. */
@Serializable
data class MsgAgentPartBody(
    val replyTo: String,
    val seq: Int,
    val text: String,
    val emotion: String? = null,
)

@Serializable
data class AskBody(
    val questionId: String,
    val text: String,
    val options: List<String>? = null,
    val allowFreeText: Boolean,
    val expiresAt: Long,
    val default: String? = null,
    /** as in msg.agent */
    val via: String? = null,
)

@Serializable
data class AnswerBody(val questionId: String, val choice: String? = null, val text: String? = null)

@Serializable
data class AgentInfo(
    val id: String,
    val name: String,
    val kind: String,
    val characterId: String,
    val online: Boolean,
    /** AI account: claude, chatgpt, grok, copilot, microsoft365, copilot-studio, gemini, openrouter, openclaw... */
    val vendor: String? = null,
    /** "subscription" (the person's own plan), "api-key" or "local" */
    val auth: String? = null,
    /** the main one of several agents behind the same vendor; small screens leave out that vendor's others */
    val primary: Boolean? = null,
    /** kinds of attachment it understands; null = text only */
    val takes: List<String>? = null,
    /** it can do things on the device ([DeviceDoBody]), so the phone offers the switch for that */
    val usesDevice: Boolean? = null,
)

@Serializable
data class AgentsListResultBody(val agents: List<AgentInfo>)

@Serializable
class EmptyBody

object ApprovalActions {
    const val ON = "on"
    const val OFF = "off"
    const val ALLOW = "allow"
    const val DENY = "deny"
    const val MODE = "mode"
    const val TOOLS = "tools"
    const val TOOL = "tool"
    const val ACTS = "acts"
}

/** How much an agent may do on the computer by itself. */
object AgentModes {
    const val ASK = "ask"
    const val AUTO = "auto"
    const val FULL = "full"
}

/** Turn deciding from the phone on or off, answer one request, choose an agent's mode, look up and switch its connected tools, say whether it may act, or change its connections. [seen] stands for exactly what was shown. */
@Serializable
data class ApprovalsDoBody(
    val session: String,
    val action: String,
    val id: String? = null,
    val seen: String? = null,
    val agent: String? = null,
    val mode: String? = null,
    /** a name from the agent's [AgentTools], and on or off */
    val tool: String? = null,
    val to: String? = null,
    /** add, switch and remove: which connection. The last two send only its name */
    val server: NewConnection? = null,
)

/** A server the person adds to an agent. [toString] leaves out what mustn't end up in a log. */
@Serializable
data class NewConnection(
    /** letters and digits only when adding, so that every agent can use it */
    val name: String,
    val url: String? = null,
    /** goes to the server as "Authorization: Bearer [key]", or as it is in [header] */
    val key: String? = null,
    val header: String? = null,
) {
    override fun toString() = "NewConnection($name)"
}

/** Something an agent wants to do that needs the person's OK. */
@Serializable
data class Approval(
    val id: String,
    val seen: String,
    /** agent id as in agents.list, when it's one of those */
    val agent: String? = null,
    val agentName: String,
    val title: String,
    val summary: String,
    val to: List<String> = emptyList(),
    /** how many it goes to in all; [to] may list only some */
    val toCount: Int? = null,
    /** everything that will be sent or done */
    val text: String? = null,
    val expiresAt: Long,
    /** false: it can only be denied here, because part of it is missing */
    val canAllow: Boolean,
    /** open, allowed, denied, expired or cancelled */
    val state: String,
) {
    val isOpen: Boolean get() = state == "open"
}

/** An agent whose mode the person can choose, and which ones it offers. */
@Serializable
data class AgentModeInfo(
    val agent: String,
    val mode: String,
    val offers: List<String> = emptyList(),
    /** a rule on the computer forbids it to ask, so it refuses what would need a yes */
    val cantAsk: Boolean = false,
)

/** One connected (MCP) tool, by the agent's own exact name (server and tool). */
@Serializable
data class AgentTool(val name: String, val on: Boolean)

/** One server (a connected app) as a whole. On: all its tools may be used, also ones it adds later, except those switched off one by one. */
@Serializable
data class ToolServer(val name: String, val on: Boolean)

/** The connected tools of an agent that can't stop to ask. It may use only the ones that are on. */
@Serializable
data class AgentTools(
    val agent: String,
    /** idle (not looked up yet), looking, ready or failed */
    val state: String,
    val tools: List<AgentTool> = emptyList(),
    /** none can be used now: version (this version wasn't checked yet) or many (too many are on) */
    val blocked: String? = null,
    /** whether it may run commands and change files on the computer, without asking; null when the computer has no switch for that */
    val acts: Boolean? = null,
    /** null when the computer switches single tools only */
    val servers: List<ToolServer>? = null,
)

/** A server (a connected app) that an agent on the computer can reach through its own settings. */
@Serializable
data class AgentConnection(
    val name: String,
    /** ok, failed (didn't answer), signin, off (in the agent's own settings), set (the agent can't say whether it answers) or name (it can't use such a name) */
    val status: String,
    /** how many it has, if the agent says */
    val tools: Int? = null,
    /** some or all: the person's own settings let them run without asking */
    val unasked: String? = null,
    /** what the phone may do with it, switch and remove; empty for one from the person's account, for example */
    val can: List<String> = emptyList(),
)

/** What an agent on the computer is connected to, as its own program says. */
@Serializable
data class AgentConnections(
    val agent: String,
    /** idle (not looked up yet), looking, ready, failed or unknown (there is no way to ask this agent) */
    val state: String,
    val servers: List<AgentConnection> = emptyList(),
    /** the phone may add one here */
    val add: Boolean = false,
    val change: ConnectionChange? = null,
)

/** The last change of an agent's connections that the phone asked for. */
@Serializable
data class ConnectionChange(
    /** add, switch or remove */
    val action: String,
    val name: String,
    /** working, done or failed */
    val state: String,
    /** failed: exists, address or agent (its own program refused it) */
    val why: String? = null,
)

@Serializable
data class ApprovalsStateBody(
    val session: String,
    /** unavailable, off, connecting, waiting (OpenClaw hasn't accepted the computer yet) or on */
    val access: String,
    val request: String? = null,
    val items: List<Approval> = emptyList(),
    val modes: List<AgentModeInfo> = emptyList(),
    val tools: List<AgentTools> = emptyList(),
    /** null when the computer can't look them up */
    val connections: List<AgentConnections>? = null,
) {
    val open: List<Approval> get() = items.filter { it.isOpen }
}

/** One model an agent can use, as its own tool names it. */
@Serializable
data class AgentModel(
    val id: String,
    val name: String,
    /** what it's good for, in the vendor's words */
    val about: String? = null,
    /** how long it can be told to think, least first; empty = it can't be told */
    val efforts: List<String> = emptyList(),
    /** how long it thinks while nothing is chosen, if its tool says so; "none" = it doesn't */
    val thinks: String? = null,
    /** used while no model is chosen */
    val isDefault: Boolean? = null,
    /** a good balance of speed and quality for short questions */
    val recommended: Boolean? = null,
)

/** An agent's models. Null [model] or [effort]: the computer's own settings count. With one model and no efforts there is nothing to choose, only to show. */
@Serializable
data class AgentModels(val agent: String, val model: String? = null, val effort: String? = null, val models: List<AgentModel> = emptyList())

/** Both are replaced: null goes back to the computer's own settings. */
@Serializable
data class ModelsSetBody(val session: String, val agent: String, val model: String? = null, val effort: String? = null)

@Serializable
data class ModelsStateBody(val session: String, val agents: List<AgentModels> = emptyList())

@Serializable
data class NoteGetBody(val agent: String)

/** [note]: what OpenComs tells this agent by itself, word for word; null = it can't be told anything, or isn't there */
@Serializable
data class NoteStateBody(val agent: String, val note: String? = null)

/** The agent has a new chat. Comes after the last message of the old one, and maybe twice. */
@Serializable
data class ThreadNewResultBody(val thread: String, val agent: String? = null)

/** ULID: 48-bit ms time + 80 random bits, Crockford base32. */
object Ulid {
    private const val B32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private val rnd = SecureRandom()
    val REGEX = Regex("^[0-9A-HJKMNP-TV-Z]{26}$")

    fun next(now: Long = System.currentTimeMillis()): String {
        val sb = StringBuilder(26)
        var t = now
        val time = CharArray(10)
        for (i in 9 downTo 0) {
            time[i] = B32[(t % 32).toInt()]
            t /= 32
        }
        sb.append(time)
        repeat(16) { sb.append(B32[rnd.nextInt(32)]) }
        return sb.toString()
    }

    /** When [id] was made, in ms, or null if it isn't one of these. */
    fun time(id: String): Long? = if (REGEX.matches(id)) id.take(10).fold(0L) { t, c -> t * 32 + B32.indexOf(c) } else null
}

/** Emotion markers `<<<happy>>>` / `<<<happy-2>>>` → segments (SPEC §3). */
object Emotions {
    private val MARKER = Regex("<<<([a-zA-Z][a-zA-Z0-9_]*)(?:-(\\d+))?>>>")
    private val WS = Regex("\\s+")

    fun parse(text: String, defaultEmotion: String? = null): List<Segment> {
        val out = mutableListOf<Segment>()
        var current = defaultEmotion
        var last = 0
        fun push(chunk: String) {
            val t = chunk.replace(WS, " ").trim()
            if (t.isNotEmpty()) out += Segment(text = t, emotion = current)
        }
        for (m in MARKER.findAll(text)) {
            push(text.substring(last, m.range.first))
            current = m.groupValues[1].lowercase()
            last = m.range.last + 1
        }
        push(text.substring(last))
        return out
    }

    fun strip(text: String): String = text.replace(MARKER, " ").replace(WS, " ").trim()

    fun summarize(text: String, max: Int = Protocol.MAX_SUMMARY_CHARS): String {
        val clean = strip(text)
        if (clean.length <= max) return clean
        val cut = clean.substring(0, max - 1)
        val sp = cut.lastIndexOf(' ')
        return (if (sp > max * 0.6) cut.substring(0, sp) else cut) + "…"
    }

    fun reply(raw: String, defaultEmotion: String = "talking", replyTo: String? = null): MsgAgentBody {
        val text = strip(raw)
        return MsgAgentBody(text = text, segments = parse(raw, defaultEmotion), summary = summarize(text), replyTo = replyTo)
    }
}

/** `mood` envelope body: make the character react without a message (SPEC §4 set_mood). */
@Serializable
data class MoodBody(val emotion: String)

/** Phone to bridge after claiming: proof that this key belongs to the phone that read the QR (SPEC §6). */
@Serializable
data class PairAcceptBody(val devicePub: String, val proof: String)

object SetupActions {
    const val LINK = "link"
    const val UNLINK = "unlink"
    const val CANCEL = "cancel"
    const val UPDATE = "update"
    const val STARTUP = "startup"
    /** keep a plugged-in computer from going to sleep by itself, or stop that */
    const val AWAKE = "awake"
    /** look for agents that were added or removed since */
    const val LOOK = "look"
    /** let the person's other chats on that computer message the phone, or stop that */
    const val REACH = "reach"
    /** copy the address there and open the vendor's own page to paste it */
    const val PAGE = "page"
}

/** Everything the phone may ask of the computer: no command, path or argument, on purpose. */
@Serializable
data class SetupDoBody(
    val session: String, val action: String, val vendor: String? = null, val install: Boolean? = null,
    /** link: sign in again with another account; only where [SetupVendorInfo.canSwitch] */
    val switch: Boolean? = null,
    /** startup: start OpenComs when the person signs in to the computer, or stop doing that. awake and reach: see [SetupActions] */
    val on: Boolean? = null,
    /** link: sign in again before the sign-in ends; what works now stays until the new one is done. Only where [SetupVendorInfo.signIn] is there */
    val again: Boolean? = null,
    /** link: through the vendor's own tool that takes every plan; only where [SetupVendorInfo.anyPlan] */
    val anyPlan: Boolean? = null,
)

/** One allowance of a plan. Every number is the vendor's own; what it doesn't report stays null. */
@Serializable
data class UsageLimit(
    val name: String,
    /** ok, near or reached */
    val state: String? = null,
    val usedPercent: Double? = null,
    val used: Double? = null,
    /** null when unlimited or not reported */
    val total: Double? = null,
    /** ms since 1970 */
    val resetsAt: Long? = null,
)

/** [at]: when the vendor reported this, ms since 1970 */
@Serializable
data class VendorUsage(val at: Long, val limits: List<UsageLimit> = emptyList())

@Serializable
data class SetupVendorInfo(
    val id: String,
    /** linked, off, not_installed or unknown */
    val state: String,
    val detail: String? = null,
    /** null when the vendor's own tool doesn't report it */
    val usage: VendorUsage? = null,
    /** who the computer is signed in as, and that account's plan; null when the vendor's tool doesn't say */
    val account: String? = null,
    val plan: String? = null,
    val canSwitch: Boolean = false,
    /** can also be linked through the vendor's own tool, which takes plans the usual way doesn't */
    val anyPlan: Boolean = false,
    /** for an agent that runs by itself: where; null when the computer can't tell */
    val runs: AgentPlace? = null,
    /** only for one that was in use; null when the computer is too old to say */
    val signIn: SignInInfo? = null,
)

/** [state]: ok, ending (soon, only signing in again helps) or ended (it worked before). [endsAt]: the earliest it may end, ms since 1970, if known. */
@Serializable
data class SignInInfo(val state: String, val endsAt: Long? = null) {
    companion object {
        const val ENDING = "ending"
        const val ENDED = "ended"
    }
}

/** [on]: "here" on the paired computer, or "elsewhere", which it only passes messages on to. [name]: that machine, if known. */
@Serializable
data class AgentPlace(val on: String, val name: String? = null)

@Serializable
data class SetupJob(
    val vendor: String,
    /** checking, confirm_install, installing, sign_in, testing, done, failed or cancelled */
    val step: String,
    val installs: String? = null,
    val note: String? = null,
    val url: String? = null,
    val code: String? = null,
)

@Serializable
data class SetupUpdate(
    /** current, waiting, updating or failed */
    val state: String,
    /** the newer version, when there is one */
    val version: String? = null,
    val note: String? = null,
)

/** No longer used, stays for older versions. Phone to bridge: passes for the speech service whose key lives on a computer or server. */
@Serializable
data class VoiceGetBody(val listen: Int? = null, val speak: Int? = null, val voices: Boolean? = null)

@Serializable
data class VoiceInfo(val id: String, val name: String)

/** No longer used. Answer to `voice.get`. Each pass opens one connection. The key itself never travels. */
@Serializable
data class VoiceStateBody(
    val ref: String,
    /** false: no speech service is set up behind this bridge */
    val available: Boolean,
    val listen: List<String> = emptyList(),
    val speak: List<String> = emptyList(),
    /** seconds these passes stay good, counted from arrival, since clocks differ */
    val expiresIn: Int? = null,
    val voices: List<VoiceInfo>? = null,
    /** available, but it didn't work this time: why, in plain words */
    val note: String? = null,
)

/** Which build a device runs. The phone sends its own to the watch, and the watch answers with its own. */
@Serializable
data class AboutBody(val version: String, val build: Int? = null)

/** The messages the person read, by the id of their envelopes. */
@Serializable
data class MsgReadBody(val ids: List<String>) {
    companion object {
        const val MOST = 200
    }
}

/** "I'm too old for that message." Never sent in answer to another one of these. */
@Serializable
data class UnsupportedBody(val type: String, val ref: String? = null)

/** Does OpenComs start when the person signs in to the computer? [note]: why the last change didn't work. */
@Serializable
data class SetupStartup(val on: Boolean, val note: String? = null)

/** Is the computer kept from going to sleep by itself while it's plugged in? [note]: why the last change didn't work. */
@Serializable
data class SetupAwake(val on: Boolean, val note: String? = null)

/**
 * May the person's other chats on that computer message the phone? [agents]: the connected tools, by name. [note]: what didn't work last time.
 * [tools]: every one found there; null from a computer that only does all of them at once.
 */
@Serializable
data class SetupReach(val on: Boolean, val agents: List<String> = emptyList(), val note: String? = null, val tools: List<ReachTool>? = null)

@Serializable
data class ReachTool(val vendor: String, val on: Boolean)

@Serializable
data class SetupStateBody(
    val session: String,
    /** "ok", or "rescan" when this pairing can't control setup until a new code is scanned */
    val control: String,
    val bridgeVersion: String? = null,
    val computer: String? = null,
    val vendors: List<SetupVendorInfo> = emptyList(),
    val job: SetupJob? = null,
    /** one for each vendor; null when the computer does one at a time and refuses a second */
    val jobs: List<SetupJob>? = null,
    /** null when the computer can't update itself */
    val update: SetupUpdate? = null,
    /** null when the computer can't start OpenComs by itself */
    val startup: SetupStartup? = null,
    /** is it kept from going to sleep by itself while it's plugged in? null when the computer can't do that */
    val awake: SetupAwake? = null,
    /** null when the computer can't do [SetupActions.REACH] or [SetupActions.PAGE] */
    val reach: SetupReach? = null,
    /** true while it does what [SetupActions.LOOK] asked for */
    val looking: Boolean? = null,
    /** a page that shows the computer's screen, if the person set one there */
    val screen: String? = null,
)
