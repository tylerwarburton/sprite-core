import Foundation

// The message bodies of SPEC.md §3, field for field as in packages/protocol/src/types.ts, which explains them.
// Bodies the apps send have a public init; the others are only ever received.

public struct AudioRef: Codable, Equatable, Sendable {
    public var mime: String
    public var b64: String?
    public var ref: String?

    public init(mime: String, b64: String? = nil, ref: String? = nil) {
        self.mime = mime
        self.b64 = b64
        self.ref = ref
    }
}

/// Something sent along with a message. A file's contents come separately, by `id` (file.get).
public struct Attachment: Codable, Equatable, Sendable {
    /// image, video, audio, file, link or card; show any other as a file
    public var kind: String
    public var id: String?
    /// a label, never a path
    public var name: String?
    public var mime: String?
    /// bytes
    public var size: Int64?
    public var width: Int?
    public var height: Int?
    public var durationMs: Int64?
    /// tiny JPEG as base64, shown until the file is there
    public var thumb: String?
    public var url: String?
    public var title: String?
    public var text: String?
    public var ref: String?

    public init(
        kind: String, id: String? = nil, name: String? = nil, mime: String? = nil, size: Int64? = nil,
        width: Int? = nil, height: Int? = nil, durationMs: Int64? = nil, thumb: String? = nil
    ) {
        self.kind = kind
        self.id = id
        self.name = name
        self.mime = mime
        self.size = size
        self.width = width
        self.height = height
        self.durationMs = durationMs
        self.thumb = thumb
    }
}

public struct MsgUserBody: Codable, Equatable, Sendable {
    public var text: String?
    public var audio: AudioRef?
    public var attachments: [Attachment]?
    /// what this device can show in a reply; nil means plain text only
    public var shows: [String]?
    /// the msg.agent this answers; the phone sends it to whoever wrote that one
    public var replyTo: String?
    /// where the person is, "watch" or "phone"
    public var device: String?
    /// the person's own words on how this agent should answer; empty means none
    public var wishes: String?
    /// what the agent may do on this device while it answers; nil means nothing
    public var can: [String]?

    public init(
        text: String? = nil, audio: AudioRef? = nil, attachments: [Attachment]? = nil, shows: [String]? = nil,
        replyTo: String? = nil, device: String? = nil, wishes: String? = nil, can: [String]? = nil
    ) {
        self.can = can
        self.device = device
        self.wishes = wishes
        self.text = text
        self.audio = audio
        self.attachments = attachments
        self.shows = shows
        self.replyTo = replyTo
    }
}

public struct StatusBody: Codable, Equatable, Sendable {
    /// received, thinking, working, done or error
    public var state: String
    public var note: String?
    public var ref: String?
    public var replyTo: String?
    /// the steps of the agent's own plan; nil when it has none
    public var progress: Progress?
    /// `stop` works for this message
    public var canStop: Bool?

    /// id of the msg.user this is about (`ref`, or `replyTo` from older senders)
    public var about: String? { ref ?? replyTo }

    public struct Progress: Codable, Equatable, Sendable {
        public var done: Int
        public var total: Int
    }
}

/// `ref` is the id of the msg.user to stop working on.
public struct StopBody: Codable, Equatable, Sendable {
    public var ref: String

    public init(ref: String) { self.ref = ref }
}

/// One thing an agent does on the device (SPEC.md, "Doing things on the device"). Which fields count depends on `action`.
public struct DeviceDoBody: Codable, Equatable, Sendable {
    /// id of the msg.user the agent is answering
    public var ref: String
    /// timer, alarm, navigate, open, event, text, music, volume, quiet or look
    public var action: String
    public var seconds: Int?
    public var label: String?
    /// alarm: "07:30", 24 hours, the device's own time zone
    public var time: String?
    /// navigate: a place; text: a phone number, nil means the person picks who gets it
    public var to: String?
    public var page: String?
    /// open "connect": what to fill in. Never a key
    public var url: String?
    public var name: String?
    public var header: String?
    public var title: String?
    /// "2027-01-05T19:00" in the device's own time zone, or "2027-01-05" for a whole day
    public var start: String?
    public var end: String?
    public var place: String?
    public var notes: String?
    public var text: String?
    /// music: play, pause, next or previous
    public var press: String?
    /// music "play": a song, an artist or a kind of music, nil means whatever was playing goes on
    public var find: String?
    /// volume: 0 to 100, of music and spoken answers
    public var percent: Int?
    /// quiet: Do Not Disturb
    public var on: Bool?
}

/// What became of the device.do with the id `ref`.
public struct DeviceDidBody: Codable, Equatable, Sendable {
    public var ref: String
    /// done, waiting (the person presses the last button), off, cant or late
    public var state: String
    public var look: Look?

    public init(ref: String, state: String, look: Look? = nil) {
        self.ref = ref
        self.state = state
        self.look = look
    }

    public struct Look: Codable, Equatable, Sendable {
        public var device: String
        /// the page of OpenComs in front, in plain words: never what's on it, never another app
        public var screen: String?
        public var battery: Int?
        public var charging: Bool?
        public var volume: Int?
        /// when the next alarm rings, ms epoch
        public var alarm: Int64?
        public var zone: String?
    }
}

public struct Segment: Codable, Equatable, Sendable {
    public var text: String
    public var emotion: String?
    public var audio: AudioRef?

    public init(text: String, emotion: String? = nil, audio: AudioRef? = nil) {
        self.text = text
        self.emotion = emotion
        self.audio = audio
    }
}

public struct MsgAgentBody: Codable, Equatable, Sendable {
    public var text: String
    /// what is read aloud, always plain
    public var segments: [Segment]
    public var attachments: [Attachment]?
    public var summary: String
    public var replyTo: String?
    /// why this can't wait
    public var urgent: String?
    /// where the agent wrote from, when that isn't the paired computer: "Duet". A label, never proof of who it is
    public var via: String?
    /// from the phone to the watch only: this isn't an answer, something went wrong
    public var problem: ProblemBody?

    public init(
        text: String, segments: [Segment], attachments: [Attachment]? = nil, summary: String, replyTo: String? = nil,
        urgent: String? = nil, via: String? = nil, problem: ProblemBody? = nil
    ) {
        self.text = text
        self.segments = segments
        self.attachments = attachments
        self.summary = summary
        self.replyTo = replyTo
        self.urgent = urgent
        self.via = via
        self.problem = problem
    }

    /// What is said out loud. `text` can hold more: formatting, tables, code.
    public var spoken: String { segments.map(\.text).joined(separator: " ") }
}

/// What to do about an error. What happened is the message's summary, and nothing is read aloud.
public struct ProblemBody: Codable, Equatable, Sendable {
    /// whole sentences, in this order
    public var steps: [String]
    /// the web page where that is done, and what opens it
    public var url: String?
    public var label: String?
    /// what one tap can do: "agent" opens this agent's page in the phone app, "retry" sends the question again
    public var fix: String?
}

/// A piece of a reply that is still being written. The complete msg.agent always follows and wins.
public struct MsgAgentPartBody: Codable, Equatable, Sendable {
    public var replyTo: String
    public var seq: Int
    public var text: String
    public var emotion: String?
}

public struct AskBody: Codable, Equatable, Sendable {
    public var questionId: String
    public var text: String
    public var options: [String]?
    public var allowFreeText: Bool
    public var expiresAt: Int64
    public var `default`: String?
    /// as in msg.agent
    public var via: String?
}

public struct AnswerBody: Codable, Equatable, Sendable {
    public var questionId: String
    public var choice: String?
    public var text: String?

    public init(questionId: String, choice: String? = nil, text: String? = nil) {
        self.questionId = questionId
        self.choice = choice
        self.text = text
    }
}

public struct MoodBody: Codable, Equatable, Sendable {
    public var emotion: String
}

public struct ThreadNewBody: Codable, Equatable, Sendable {
    public var agent: String

    public init(agent: String) { self.agent = agent }
}

public struct ThreadNewResultBody: Codable, Equatable, Sendable {
    public var thread: String
    public var agent: String?
}

public struct AgentInfo: Codable, Equatable, Sendable {
    public var id: String
    public var name: String
    public var kind: String
    public var characterId: String
    public var online: Bool
    public var vendor: String?
    /// subscription (the person's own plan), api-key or local
    public var auth: String?
    /// the main one of several agents behind the same vendor
    public var primary: Bool?
    /// kinds of attachment it understands; nil means text only
    public var takes: [String]?
    /// it can do things on the device, so the app offers the switch for that
    public var usesDevice: Bool?
}

public struct AgentsListResultBody: Codable, Equatable, Sendable {
    public var agents: [AgentInfo]
}

/// For the types that carry nothing: agents.list, setup.get, approvals.get, models.get, ping, urgent.stop.
public struct EmptyBody: Codable, Equatable, Sendable {
    public init() {}
}

// MARK: Files

public struct FileGetBody: Codable, Equatable, Sendable {
    public var id: String
    public var part: Int

    public init(id: String, part: Int) {
        self.id = id
        self.part = part
    }
}

/// One piece of a file (`b64` and `parts`), or `error` when it can't be had any more.
public struct FilePartBody: Codable, Equatable, Sendable {
    public var id: String
    public var part: Int
    public var parts: Int?
    public var b64: String?
    public var error: String?

    public init(id: String, part: Int, parts: Int? = nil, b64: String? = nil, error: String? = nil) {
        self.id = id
        self.part = part
        self.parts = parts
        self.b64 = b64
        self.error = error
    }
}

// MARK: Pairing and setup

/// Proof that this key belongs to the phone that read the QR (SPEC.md §6).
public struct PairAcceptBody: Codable, Equatable, Sendable {
    public var devicePub: String
    public var proof: String

    public init(devicePub: String, proof: String) {
        self.devicePub = devicePub
        self.proof = proof
    }
}

/// Everything the phone may ask of the computer: no command, path or argument, on purpose.
public struct SetupDoBody: Codable, Equatable, Sendable {
    public enum Action: String, Codable, Sendable { case link, unlink, cancel, update, startup, awake, look, reach, page }

    public var session: String
    public var action: Action
    public var vendor: String?
    public var install: Bool?
    /// link: sign in again with another account
    public var `switch`: Bool?
    /// startup: start OpenComs when the person signs in to the computer, or stop doing that.
    /// awake: keep a plugged-in computer from going to sleep by itself, or stop that.
    /// reach: let their other chats on that computer message the phone, or stop that
    public var on: Bool?
    /// link: sign in again before the sign-in ends; what works now stays until the new one is done
    public var again: Bool?
    /// link: through the vendor's own tool that takes every plan. Only where the vendor says `anyPlan`
    public var anyPlan: Bool?

    public init(
        session: String, action: Action, vendor: String? = nil, install: Bool? = nil, switch: Bool? = nil, on: Bool? = nil, again: Bool? = nil,
        anyPlan: Bool? = nil
    ) {
        self.session = session
        self.action = action
        self.vendor = vendor
        self.install = install
        self.switch = `switch`
        self.on = on
        self.again = again
        self.anyPlan = anyPlan
    }
}

/// One allowance of a plan. Every number is the vendor's own; what it doesn't report stays nil.
public struct UsageLimit: Codable, Equatable, Sendable {
    public var name: String
    /// ok, near or reached
    public var state: String?
    public var usedPercent: Double?
    public var used: Double?
    public var total: Double?
    public var resetsAt: Int64?
}

public struct VendorUsage: Codable, Equatable, Sendable {
    /// when the vendor reported this
    public var at: Int64
    @EmptyIfMissing public var limits: [UsageLimit]
}

public struct SetupVendorInfo: Codable, Equatable, Sendable {
    public var id: String
    /// linked, off, not_installed or unknown
    public var state: String
    public var detail: String?
    public var account: String?
    public var plan: String?
    public var canSwitch: Bool?
    /// can also be linked through the vendor's own tool, which takes plans the usual way doesn't
    public var anyPlan: Bool?
    public var usage: VendorUsage?
    /// for an agent that runs by itself: where; nil when the computer can't tell
    public var runs: AgentPlace?
    /// only for one that was in use
    public var signIn: SignInInfo?
}

public struct SignInInfo: Codable, Equatable, Sendable {
    /// ok, ending (soon, only signing in again helps) or ended (it worked before)
    public var state: String
    /// the earliest it may end, ms since 1970, if known
    public var endsAt: Int64?
}

public struct AgentPlace: Codable, Equatable, Sendable {
    /// here (on the paired computer) or elsewhere, which it only passes messages on to
    public var on: String
    /// that machine, if known
    public var name: String?
}

public struct SetupJob: Codable, Equatable, Sendable {
    public var vendor: String
    /// checking, confirm_install, installing, sign_in, testing, done, failed or cancelled
    public var step: String
    public var installs: String?
    public var note: String?
    /// open only if its host belongs to that vendor
    public var url: String?
    public var code: String?
}

public struct SetupUpdate: Codable, Equatable, Sendable {
    /// current, waiting, updating or failed
    public var state: String
    public var version: String?
    public var note: String?
}

public struct SetupStateBody: Codable, Equatable, Sendable {
    public var session: String
    /// ok, or rescan when this pairing can't control setup until a new code is scanned
    public var control: String
    public var bridgeVersion: String?
    public var computer: String?
    @EmptyIfMissing public var vendors: [SetupVendorInfo]
    public var job: SetupJob?
    /// one for each vendor; nil when the computer does one at a time and refuses a second
    public var jobs: [SetupJob]?
    /// nil when the computer can't update itself
    public var update: SetupUpdate?
    /// nil when the computer can't start OpenComs by itself
    public var startup: SetupStartup?
    /// nil when the computer can't be kept from going to sleep
    public var awake: SetupAwake?
    /// nil when the computer can't connect other chats or open a vendor's page
    public var reach: SetupReach?
    /// true while it does what `look` asked for: find agents that were added or removed since
    public var looking: Bool?
    /// a page that shows the computer's screen, if the person set one there
    public var screen: String?
}

/// Does OpenComs start when the person signs in to the computer?
public struct SetupStartup: Codable, Equatable, Sendable {
    public var on: Bool
    /// why the last change didn't work
    public var note: String?
}

/// Is the computer kept from going to sleep by itself while it's plugged in?
public struct SetupAwake: Codable, Equatable, Sendable {
    public var on: Bool
    /// why the last change didn't work
    public var note: String?
}

/// May the person's other chats on that computer message the phone?
public struct SetupReach: Codable, Equatable, Sendable {
    public var on: Bool
    /// the connected tools, by name
    public var agents: [String]?
    /// every one found there; nil from a computer that only does all of them at once
    public var tools: [ReachTool]?
    /// what didn't work last time
    public var note: String?
}

public struct ReachTool: Codable, Equatable, Sendable {
    public var vendor: String
    public var on: Bool
}

// MARK: Approvals

/// Turn deciding from the phone on or off, answer one request, choose an agent's mode, look up and switch
/// its connected tools, say whether it may act, or change its connections. `seen` stands for exactly what was shown.
public struct ApprovalsDoBody: Codable, Equatable, Sendable {
    public enum Action: String, Codable, Sendable { case on, off, allow, deny, mode, tools, tool, acts, add, `switch`, remove }
    /// How much an agent may do on the computer by itself.
    public enum Mode: String, Codable, Sendable { case ask, auto, full }

    public var session: String
    public var action: Action
    public var id: String?
    public var seen: String?
    public var agent: String?
    public var mode: Mode?
    /// a name from the agent's `AgentTools`
    public var tool: String?
    /// on or off
    public var to: String?
    /// add, switch and remove: which connection. The last two send only its name
    public var server: NewConnection?

    public init(
        session: String, action: Action, id: String? = nil, seen: String? = nil, agent: String? = nil, mode: Mode? = nil,
        tool: String? = nil, to: String? = nil, server: NewConnection? = nil
    ) {
        self.server = server
        self.session = session
        self.action = action
        self.id = id
        self.seen = seen
        self.agent = agent
        self.mode = mode
        self.tool = tool
        self.to = to
    }
}

/// Something an agent wants to do that needs the person's OK.
public struct Approval: Codable, Equatable, Identifiable, Sendable {
    public var id: String
    public var seen: String
    public var agent: String?
    public var agentName: String
    public var title: String
    public var summary: String
    @EmptyIfMissing public var to: [String]
    /// how many it goes to in all; `to` may list only some
    public var toCount: Int?
    /// everything that will be sent or done
    public var text: String?
    public var expiresAt: Int64
    /// false: it can only be denied here, because part of it is missing
    public var canAllow: Bool
    /// open, allowed, denied, expired or cancelled
    public var state: String

    public var isOpen: Bool { state == "open" }

    /// Short enough to read whole on a card, so it can be allowed right there.
    public var fitsOnCard: Bool {
        let all = text ?? summary
        return all.count <= 180 && summary.count <= 180 && all.split(separator: "\n", omittingEmptySubsequences: false).count <= 4
            && to.reduce(0) { $0 + $1.count } <= 80 && (toCount ?? to.count) <= to.count
    }

    public var recipients: String? {
        if to.isEmpty { return nil }
        let more = (toCount ?? 0) - to.count
        return to.joined(separator: ", ") + (more > 0 ? " and \(more) more" : "")
    }

    /// "4 min", then seconds in the last minute.
    public func timeLeft(at now: Int64 = .nowMs) -> String {
        let s = max(0, (expiresAt - now) / 1000)
        return s >= 60 ? "\((s + 59) / 60) min" : "\(s) s"
    }
}

public struct AgentModeInfo: Codable, Equatable, Sendable {
    public var agent: String
    public var mode: String
    @EmptyIfMissing public var offers: [String]
    /// a rule on the computer forbids it to ask, so it refuses what would need a yes
    public var cantAsk: Bool?
}

/// One connected (MCP) tool, by the agent's own exact name.
public struct AgentTool: Codable, Equatable, Sendable {
    public var name: String
    public var on: Bool
}

/// One server (a connected app) as a whole. On: all its tools may be used, except those switched off one by one.
public struct ToolServer: Codable, Equatable, Sendable {
    public var name: String
    public var on: Bool
}

/// The connected tools of an agent that can't stop to ask. It may use only the ones that are on.
public struct AgentTools: Codable, Equatable, Sendable {
    public var agent: String
    /// idle (not looked up yet), looking, ready or failed
    public var state: String
    @EmptyIfMissing public var tools: [AgentTool]
    /// none can be used now: version (this version wasn't checked yet) or many (too many are on)
    public var blocked: String?
    /// whether it may run commands and change files on the computer without asking; nil when there is no switch for that
    public var acts: Bool?
    /// nil when the computer switches single tools only
    public var servers: [ToolServer]?
}

/// A server (a connected app) that an agent on the computer can reach through its own settings.
public struct AgentConnection: Codable, Equatable, Sendable {
    public var name: String
    /// ok, failed (didn't answer), signin, off, set (the agent can't say whether it answers) or name (it can't use such a name)
    public var status: String
    public var tools: Int?
    /// some or all: the person's own settings let its tools run without asking
    public var unasked: String?
    /// what the phone may do with it: switch, remove
    public var can: [String]?
}

/// What an agent on the computer is connected to, as its own program says.
public struct AgentConnections: Codable, Equatable, Sendable {
    public var agent: String
    /// idle, looking, ready, failed or unknown (there is no way to ask this agent)
    public var state: String
    public var servers: [AgentConnection]
    /// true: the phone may add one here
    public var add: Bool?
    public var change: ConnectionChange?
}

/// The last change of an agent's connections that the phone asked for.
public struct ConnectionChange: Codable, Equatable, Sendable {
    public var action: String
    public var name: String
    /// working, done or failed
    public var state: String
    /// failed: exists, address or agent
    public var why: String?
}

/// A server the person adds to an agent. Never write it to a log: it can hold a key.
public struct NewConnection: Codable, Equatable, Sendable {
    public var name: String
    public var url: String?
    public var key: String?
    public var header: String?

    public init(name: String, url: String? = nil, key: String? = nil, header: String? = nil) {
        self.name = name
        self.url = url
        self.key = key
        self.header = header
    }
}

public struct ApprovalsStateBody: Codable, Equatable, Sendable {
    public var session: String
    /// unavailable, off, connecting, waiting or on
    public var access: String
    public var request: String?
    @EmptyIfMissing public var items: [Approval]
    @EmptyIfMissing public var modes: [AgentModeInfo]
    @EmptyIfMissing public var tools: [AgentTools]
    /// nil when the computer can't look them up
    public var connections: [AgentConnections]?

    public var open: [Approval] { items.filter(\.isOpen) }
}

// MARK: Models

/// One model an agent can use, as its own tool names it.
public struct AgentModel: Codable, Equatable, Sendable {
    public var id: String
    public var name: String
    public var about: String?
    /// how long it can be told to think, least first; empty means it can't be told
    @EmptyIfMissing public var efforts: [String]
    /// how long it thinks while nothing is chosen, if its tool says so; "none" means it doesn't
    public var thinks: String?
    /// used while no model is chosen
    public var isDefault: Bool?
    public var recommended: Bool?
}

/// An agent's models. Without `model` or `effort` the computer's own settings count. With one model and no efforts
/// there is nothing to choose, only to show.
public struct AgentModels: Codable, Equatable, Sendable {
    public var agent: String
    public var model: String?
    public var effort: String?
    @EmptyIfMissing public var models: [AgentModel]
}

/// Both are replaced: nil goes back to the computer's own settings.
public struct ModelsSetBody: Codable, Equatable, Sendable {
    public var session: String
    public var agent: String
    public var model: String?
    public var effort: String?

    public init(session: String, agent: String, model: String? = nil, effort: String? = nil) {
        self.session = session
        self.agent = agent
        self.model = model
        self.effort = effort
    }
}

public struct ModelsStateBody: Codable, Equatable, Sendable {
    public var session: String
    @EmptyIfMissing public var agents: [AgentModels]
}

public struct NoteGetBody: Codable, Equatable, Sendable {
    public var agent: String

    public init(agent: String) {
        self.agent = agent
    }
}

/// `note` is what OpenComs tells this agent by itself, word for word. Without it the agent takes no instructions.
public struct NoteStateBody: Codable, Equatable, Sendable {
    public var agent: String
    public var note: String?

    public init(agent: String, note: String? = nil) {
        self.agent = agent
        self.note = note
    }
}

/// The messages the person read, by the id of their envelopes, `most` at a time.
public struct MsgReadBody: Codable, Equatable, Sendable {
    public static let most = 200
    public var ids: [String]

    public init(ids: [String]) { self.ids = ids }
}

// MARK: Versions

public struct AboutBody: Codable, Equatable, Sendable {
    public var version: String
    public var build: Int?

    public init(version: String, build: Int? = nil) {
        self.version = version
        self.build = build
    }
}

/// "I'm too old for that message." Never sent in answer to another one of these.
public struct UnsupportedBody: Codable, Equatable, Sendable {
    public var type: String
    public var ref: String?

    public init(type: String, ref: String? = nil) {
        self.type = type
        self.ref = ref
    }
}
