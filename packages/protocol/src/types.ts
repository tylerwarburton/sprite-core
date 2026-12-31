// OpenComs protocol v0. Mirrors SPEC.md §3. JSON Schemas in ../schema are the
// machine-checkable copy; Kotlin mirror lives in apps/android/protocol.
// Keep these three in sync: tests/fixtures are the parity check.

export const PROTOCOL_VERSION = 0 as const;

export const SENDERS = ["phone", "watch", "bridge", "mcp", "relay"] as const;
export type Sender = (typeof SENDERS)[number];

export const MESSAGE_TYPES = [
  "agents.list",
  "agents.list.result",
  "msg.user",
  "status",
  "stop",
  "msg.agent",
  "msg.agent.part",
  "ask",
  "answer",
  "thread.new",
  "thread.new.result",
  "pair.offer",
  "pair.accept",
  "pair.done",
  "ping",
  "pong",
  "mood",
  "urgent.stop",
  "msg.read",
  "setup.get",
  "setup.do",
  "setup.state",
  "voice.get",
  "voice.state",
  "approvals.get",
  "approvals.do",
  "approvals.state",
  "models.get",
  "models.set",
  "models.state",
  "note.get",
  "note.state",
  "file.get",
  "file.part",
  "device.do",
  "device.did",
  "about",
  "unsupported",
] as const;
export type MessageType = (typeof MESSAGE_TYPES)[number];

export const CORE_EMOTIONS = [
  "idle",
  "listening",
  "thinking",
  "talking",
  "happy",
  "sad",
  "surprised",
  "focused",
] as const;
export type CoreEmotion = (typeof CORE_EMOTIONS)[number];

export const STATUS_STATES = ["received", "thinking", "working", "done", "error"] as const;
export type StatusState = (typeof STATUS_STATES)[number];

export interface AudioRef {
  mime: string;
  /** inline base64 (small clips only, envelope limit 256 KB) */
  b64?: string;
  /** relay blob ref for larger payloads */
  ref?: string;
}

export interface AgentInfo {
  id: string;
  name: string;
  /** adapter kind: claude | openai | grok | openrouter | openclaw | mcp | mock | ... */
  kind: string;
  characterId: string;
  online: boolean;
  /** AI account this agent talks to: claude | chatgpt | grok | copilot | gemini | openrouter | openclaw | ... */
  vendor?: string;
  /** how it's paid for: the person's own subscription plan, an API key, or local */
  auth?: "subscription" | "api-key" | "local";
  /** the main one of several agents behind the same vendor; small screens leave out that vendor's others */
  primary?: boolean;
  /** kinds of attachment it understands. Absent: text only, so the phone offers no attachments */
  takes?: string[];
  /** it can do things on the device, so the phone offers the switch for that. Absent: it can't */
  usesDevice?: true;
}

export interface MsgUserBody {
  text?: string;
  audio?: AudioRef;
  attachments?: Attachment[];
  /** what this device can show in a reply (SHOWS). Absent: plain text only */
  shows?: string[];
  /** the msg.agent this answers. The phone sends it to whoever wrote that one */
  replyTo?: string;
  /** where the person is. The phone fills it in. Absent: an older app, which doesn't say */
  device?: "watch" | "phone";
  /** the person's own words on how this agent should answer, at most 4000 characters. Empty: none. Absent: an older app, which doesn't say */
  wishes?: string;
  /** what the agent may do on this device while it answers (DEVICE_ACTIONS). Absent: nothing */
  can?: string[];
}

export interface StatusBody {
  state: StatusState;
  note?: string;
  /** id of the msg.user this status refers to */
  ref?: string;
  /** alias of ref accepted from older bridges; prefer ref */
  replyTo?: string;
  /** how many steps of the agent's own plan are done. Absent: it has no plan */
  progress?: { done: number; total: number };
  /** `stop` works for this message */
  canStop?: true;
}

/** What an agent can ask a device to do, in msg.user `can`. SPEC.md, "Doing things on the device". */
export const DEVICE_ACTIONS = ["timer", "alarm", "navigate", "open", "event", "text", "music", "volume", "quiet", "look"] as const;
export type DeviceAction = (typeof DEVICE_ACTIONS)[number];

/** Pages `open` can name. `connect` is the page in OpenComs to add a connection for this agent; the others are the device's own settings. */
export const DEVICE_PAGES = [
  "connect", "settings", "wifi", "bluetooth", "sound", "display", "battery", "notifications", "location", "apps", "storage", "date", "accessibility",
] as const;
export type DevicePage = (typeof DEVICE_PAGES)[number];

/** One thing to do. There is deliberately no field for an app, an address to load, a command or a key. */
export type DeviceDoBody = {
  /** id of the msg.user the agent is answering */
  ref: string;
} & (
  | { action: "timer"; /** 1 to 86400 */ seconds: number; label?: string }
  | { action: "alarm"; /** 24 hours, "07:30", the device's own time zone */ time: string; label?: string }
  | { action: "navigate"; /** a place or street address */ to: string }
  | { action: "open"; page: Exclude<DevicePage, "connect"> }
  /** With `url` the page comes filled in, for the person to check, add the key and press Add. Limits as in NewConnection */
  | { action: "open"; page: "connect"; url?: string; /** only with url */ name?: string; /** only with url */ header?: string }
  | { action: "event"; title: string; /** "2027-01-05T19:00" in the device's own time zone, or "2027-01-05" for a whole day */ start: string; end?: string; place?: string; notes?: string }
  | { action: "text"; text: string; /** a phone number. Without it the person picks who gets it */ to?: string }
  /** `find`: a song, an artist or a kind of music. Without it whatever was playing goes on */
  | { action: "music"; press: "play"; find?: string }
  | { action: "music"; press: "pause" | "next" | "previous" }
  | { action: "volume"; /** 0 to 100, of music and spoken answers */ percent: number }
  /** Do Not Disturb */
  | { action: "quiet"; on: boolean }
  | { action: "look" }
);

/** What became of a device.do. */
export interface DeviceDidBody {
  /** envelope id of the device.do */
  ref: string;
  /** done; waiting: it's ready and the person presses the last button; off: the person hasn't allowed it; cant: this device can't; late: it came too late, nothing happened */
  state: "done" | "waiting" | "off" | "cant" | "late";
  /** only after `look`. The device leaves out what it doesn't know */
  look?: DeviceLook;
}

export interface DeviceLook {
  device: "watch" | "phone";
  /** the page of OpenComs in front, in plain words. Never what's on it, and never another app */
  screen?: string;
  /** percent */
  battery?: number;
  charging?: boolean;
  /** media volume in percent */
  volume?: number;
  /** when the next alarm rings, ms epoch */
  alarm?: number;
  /** "America/New_York" */
  zone?: string;
}

/** The person wants the agent to stop working on this message. */
export interface StopBody {
  /** id of the msg.user */
  ref: string;
}

export interface Segment {
  text: string;
  /** emotion name; core set or character-defined */
  emotion?: string;
  audio?: AudioRef;
}

/** Attachment kinds that are files. */
export const FILE_KINDS = ["image", "video", "audio", "file"] as const;
export type FileKind = (typeof FILE_KINDS)[number];

/** Addresses of the buttons an answer can hold, such as [4:30](reply:). SPEC.md, "Buttons". */
export const BUTTONS = ["reply", "timer", "tel", "geo"] as const;
export type ButtonKind = (typeof BUTTONS)[number];

/** Addresses of the fields in a ```screen block, such as [Guests](number:4). SPEC.md, "Screens". */
export const SCREEN_FIELDS = ["number", "time", "pick", "progress"] as const;
export type ScreenField = (typeof SCREEN_FIELDS)[number];

/** What a device can say it shows, in msg.user `shows`. */
export const SHOWS = ["markdown", ...FILE_KINDS, ...BUTTONS, "screen"] as const;

/**
 * Something sent along with a message. A file's contents are never in here: the
 * receiver asks for them by `id` (file.get). A device shows a kind it doesn't
 * know as a file.
 */
export interface Attachment {
  kind: FileKind | "link" | "card";
  /** the file, for file.get. A ULID */
  id?: string;
  /** file name, without a folder */
  name?: string;
  mime?: string;
  /** bytes */
  size?: number;
  width?: number;
  height?: number;
  durationMs?: number;
  /** tiny JPEG as base64, shown until the file is there. At most 12 KB before encoding */
  thumb?: string;
  url?: string;
  title?: string;
  text?: string;
  ref?: string;
}

/** Asks whoever offered a file for one piece of it. There is deliberately no field for a path. */
export interface FileGetBody {
  id: string;
  /** 0, 1, 2... */
  part: number;
}

/** One piece of a file, or `error` when it can't be had any more. */
export interface FilePartBody {
  id: string;
  part: number;
  /** how many pieces the file has */
  parts?: number;
  /** FILE_PART_BYTES of the file as base64; the last piece may be shorter */
  b64?: string;
  error?: string;
}

export interface MsgAgentBody {
  /** markdown when the msg.user said its device shows it, otherwise plain. May be empty when there are attachments */
  text: string;
  /** what is read aloud, always plain */
  segments: Segment[];
  attachments?: Attachment[];
  /** plain, never empty, ≤ 120 chars, shown in notifications and on the watch */
  summary: string;
  replyTo?: string;
  /** why this can't wait: the phone may ring like a call and shows this line. Only when the person would want to be interrupted */
  urgent?: string;
  /** where the agent wrote from, when that isn't the paired computer: "Duet". A label, never proof of who it is */
  via?: string;
  /** from the phone to the watch only: this isn't an answer, something went wrong */
  problem?: ProblemBody;
}

/** What to do about an error. What happened is the message's summary; its segments are empty, so nobody reads it aloud. */
export interface ProblemBody {
  /** whole sentences, in this order, 1 to 5 */
  steps: string[];
  /** the web page where that is done, https only */
  url?: string;
  /** what opens it: "Open Copilot settings" */
  label?: string;
  /** what one tap can do: open this agent's page in the phone app, or send the question again */
  fix?: "agent" | "retry";
}

/** Phone and watch: the person read these messages on the other one. */
export interface MsgReadBody {
  /** envelope ids of msg.agent, 1 to 200 */
  ids: string[];
}

/**
 * A piece of a reply, sent while the agent is still writing it. Always followed
 * by a complete msg.agent with the same replyTo, which replaces every part.
 */
export interface MsgAgentPartBody {
  /** id of the msg.user being answered */
  replyTo: string;
  /** 0, 1, 2... within one reply */
  seq: number;
  /** whole sentences, no emotion markers */
  text: string;
  emotion?: string;
}

export interface AskBody {
  questionId: string;
  text: string;
  options?: string[];
  allowFreeText: boolean;
  expiresAt: number;
  default?: string;
  /** as in msg.agent */
  via?: string;
}

export interface AnswerBody {
  questionId: string;
  choice?: string;
  text?: string;
}

/** Character reacts without a message (from the MCP tool set_mood). */
export interface MoodBody {
  emotion: string;
}

/**
 * Phone -> bridge right after claiming a pairing. Proves that the phone behind
 * `devicePub` read the QR code, which the relay never sees (SPEC.md §6).
 */
export interface PairAcceptBody {
  devicePub: string;
  /** HMAC-SHA256(key = the QR's `s`, "opencoms/pair1|<pair>|<bridgePub>|<devicePub>"), base64url */
  proof: string;
}

/** Agents that run on the computer by themselves: found there, never installed or signed in by OpenComs. */
export const LOCAL_VENDORS = ["openclaw", "hermes", "ollama", "lmstudio"] as const;

/** What the phone can link on the computer: the person's AI accounts, then agents that run there. */
export const SETUP_VENDORS = ["claude", "chatgpt", "grok", "copilot", "opencode", "kimi", "microsoft365", "copilot-studio", "gemini", ...LOCAL_VENDORS] as const;
export type SetupVendor = (typeof SETUP_VENDORS)[number];

export const SETUP_ACTIONS = ["link", "unlink", "cancel", "update", "startup", "awake", "look", "reach", "page"] as const;
/** Whose own page for adding a connector the computer can open. Each takes the address only from the person. */
export const PAGE_VENDORS = ["claude", "chatgpt", "grok", "gemini"] as const satisfies readonly SetupVendor[];
export type SetupAction = (typeof SETUP_ACTIONS)[number];

/** Everything the phone may ask of the computer. There is deliberately no field for a command, path or argument. */
export interface SetupDoBody {
  /** `session` from the latest setup.state; the bridge refuses any other, so old requests can't be replayed */
  session: string;
  action: SetupAction;
  /**
   * required for link and unlink, and for page: one of PAGE_VENDORS. cancel: which link to stop; left out, the one in `job`.
   * reach: only this agent, one of `reach.tools`; left out, all of them
   */
  vendor?: SetupVendor;
  /** link: the person agreed to install the vendor's official CLI */
  install?: boolean;
  /** link: sign in again, with another account. Only where the vendor says `canSwitch`. */
  switch?: true;
  /** link: sign in again before the sign-in ends, or after it did. What works now stays until the new one is done. Only where the vendor has `signIn`. */
  again?: true;
  /** link: through the vendor's own tool that also takes the plans the usual way doesn't. Only where the vendor says `anyPlan`, and not with switch or again. */
  anyPlan?: true;
  /**
   * required for startup, awake and reach, and only there. startup: start OpenComs when the person signs in to the computer, or stop doing that.
   * awake: keep a plugged-in computer from going to sleep by itself while OpenComs runs, or stop doing that.
   * reach: let the person's other chats with agents on that computer message the phone, or stop that
   */
  on?: boolean;
}

/** linked: in use. off: installed or possible, not linked. not_installed: for LOCAL_VENDORS, not running there. unknown: installed, but only a test message can tell. */
export const SETUP_VENDOR_STATES = ["linked", "off", "not_installed", "unknown"] as const;
export type SetupVendorState = (typeof SETUP_VENDOR_STATES)[number];

export const SETUP_STEPS = [
  "checking",
  "confirm_install",
  "installing",
  "sign_in",
  "testing",
  "done",
  "failed",
  "cancelled",
] as const;
export type SetupStep = (typeof SETUP_STEPS)[number];

export interface SetupJob {
  vendor: SetupVendor;
  step: SetupStep;
  /** confirm_install: the exact command that will run if the person agrees */
  installs?: string;
  /** failed: why, in plain words */
  note?: string;
  /** sign_in: when set, the person signs in on the phone at `url` with `code`; otherwise on the computer */
  url?: string;
  code?: string;
}

export const USAGE_STATES = ["ok", "near", "reached"] as const;
export type UsageState = (typeof USAGE_STATES)[number];

/** One allowance of a plan. Every number is the vendor's own: leave out what it doesn't report, never estimate. */
export interface UsageLimit {
  /** plain words, e.g. "5-hour limit" */
  name: string;
  state?: UsageState;
  /** 0 to 100 */
  usedPercent?: number;
  used?: number;
  /** left out when unlimited or not reported */
  total?: number;
  /** ms since 1970 */
  resetsAt?: number;
}

/** ok: works. ending: the vendor ends it soon, whatever anyone does; only signing in again helps. ended: it worked before and doesn't now. */
export const SIGN_IN_STATES = ["ok", "ending", "ended"] as const;
export type SignInState = (typeof SIGN_IN_STATES)[number];

export interface SetupVendorInfo {
  id: SetupVendor;
  state: SetupVendorState;
  detail?: string;
  /** who the computer is signed in as, in any state, as the vendor's own tool says it */
  account?: string;
  /** that account's plan, in the vendor's words */
  plan?: string;
  /** the bridge can sign this vendor in again with another account */
  canSwitch?: true;
  /** can also be linked through the vendor's own tool, which takes plans the usual way doesn't (ChatGPT: Codex) */
  anyPlan?: true;
  /** only for one that was in use. `endsAt`: the earliest it may end, ms since 1970, where the vendor's tool says so */
  signIn?: { state: SignInState; endsAt?: number };
  /** absent when the vendor's own tool doesn't report it. `at`: when the vendor said so, ms since 1970 */
  usage?: { at: number; limits: UsageLimit[] };
  /**
   * LOCAL_VENDORS: where the agent itself runs. here: on this computer. elsewhere: this computer only passes messages on,
   * over the network or a tunnel; `name` is that machine's name or address, if known. Absent when the bridge can't tell.
   */
  runs?: { on: "here" | "elsewhere"; name?: string };
}

/**
 * current: newest version. waiting: a newer one is ready and goes in when nothing is
 * being answered. updating: restarting on it now. failed: it didn't work, so the
 * version that did is running again.
 */
export const UPDATE_STATES = ["current", "waiting", "updating", "failed"] as const;
export type UpdateState = (typeof UPDATE_STATES)[number];

export interface SetupUpdate {
  state: UpdateState;
  /** the newer version, when there is one */
  version?: string;
  /** failed: why, in plain words */
  note?: string;
}

/** Answer to setup.get and setup.do, and sent again whenever something changes. */
export interface SetupStateBody {
  /** random, new each time the bridge starts */
  session: string;
  /** "rescan": this pairing can't control setup until the phone scans a new code */
  control: "ok" | "rescan";
  bridgeVersion?: string;
  /** the computer's own name, so the person knows which one this is */
  computer?: string;
  /** a page that shows this computer's screen, for signing in there from the phone. The person set it on the computer */
  screen?: string;
  vendors: SetupVendorInfo[];
  /** the link that changed last: in progress, or how it ended */
  job?: SetupJob;
  /** every link in progress, and how the last one of each vendor ended. Absent from a bridge that does one at a time and refuses a second */
  jobs?: SetupJob[];
  /** absent when this bridge can't update itself, so the phone offers no update */
  update?: SetupUpdate;
  /**
   * does OpenComs start when the person signs in to the computer? Absent when this one can't, so the phone offers no switch.
   * `note`: why the last change didn't work, in plain words
   */
  startup?: { on: boolean; note?: string };
  /** is this computer kept from going to sleep by itself while it's plugged in? Absent when this one can't, so the phone offers no switch. `note` as in `startup` */
  awake?: { on: boolean; note?: string };
  /**
   * may the person's other chats on that computer message the phone? `agents`: the tools that are connected, by name.
   * `tools`: every one found there and whether it's connected. Absent from a bridge that only does all of them at once and refuses a `vendor`.
   * `note`: what didn't work last time, in plain words. Absent when this bridge can't, so the phone offers neither `reach` nor `page`
   */
  reach?: { on: boolean; agents?: string[]; tools?: { vendor: SetupVendor; on: boolean }[]; note?: string };
  /** still looking for what changed since, after a `look`. Absent when it's done, and from a bridge too old for `look` */
  looking?: true;
}

/**
 * How much an agent may do on the computer by itself. ask: the person decides each time.
 * auto: the agent's own safety check decides. full: nothing is checked.
 */
export const AGENT_MODES = ["ask", "auto", "full"] as const;
export type AgentMode = (typeof AGENT_MODES)[number];

/** Turn deciding from the phone on or off, answer one request, choose an agent's mode, look up and switch its connected tools, say whether it may act, or change its connections. */
export interface ApprovalsDoBody {
  /** `session` from the latest approvals.state; the bridge refuses any other */
  session: string;
  action: "on" | "off" | "allow" | "deny" | "mode" | "tools" | "tool" | "acts" | "add" | "switch" | "remove";
  /** allow and deny: which request, and its `seen` exactly as shown */
  id?: string;
  seen?: string;
  /** every action except on, off, allow and deny: which agent. tools also looks up its `connections` */
  agent?: string;
  /** mode: what it may do from now on */
  mode?: AgentMode;
  /** tool: a `name` from that agent's `tools`, or "<server>__*" for one of its `servers` as a whole, and whether the agent may use it. acts and switch: only `to` */
  tool?: string;
  to?: "on" | "off";
  /** add, switch and remove: which connection. switch and remove send only its name */
  server?: NewConnection;
}

/** A server the person adds to an agent. The key goes one way only: into that agent's own settings on the computer. */
export interface NewConnection {
  /** add: letters and digits only, so that every agent can use it */
  name: string;
  /** add: its web address. A command to start is never accepted from here */
  url?: string;
  /** add: sent to the server as `Authorization: Bearer <key>`, or as it is in `header` */
  key?: string;
  header?: string;
}

/** The connected (MCP) tools of an agent that can't stop to ask. It may use only the ones that are on. */
export interface AgentTools {
  agent: string;
  /** idle: not looked up since the bridge started. failed: the agent's own app couldn't list them */
  state: "idle" | "looking" | "ready" | "failed";
  /** `name` is the agent's own exact name, server and tool. The ones that are on are always there, also while idle */
  tools: { name: string; on: boolean }[];
  /**
   * the servers these tools belong to, each with a switch of its own. on: all of it may be used, also tools it adds later,
   * except the ones that are off in `tools`. Absent from a bridge that switches single tools only
   */
  servers?: { name: string; on: boolean }[];
  /** none can be used now, whatever is on. version: this version of the agent wasn't checked yet. many: too many are on */
  blocked?: "version" | "many";
  /** whether it may run commands and change files on the computer, without asking. Absent: the computer has no switch for that */
  acts?: boolean;
}

/**
 * A server (a connected app) that an agent on the computer can reach through its own settings.
 * Only its name and state: never its address, command or keys.
 */
export interface AgentConnection {
  name: string;
  /**
   * ok: it answered. failed: it didn't. signin: it wants the person to sign in. off: switched off in the agent's own settings.
   * set: the agent has it, but can't say whether it answers. name: this agent can't use a server with such a name
   */
  status: "ok" | "failed" | "signin" | "off" | "set" | "name";
  /** how many tools it has, if the agent says */
  tools?: number;
  /** the person's own settings for this agent let some or all of its tools run without asking */
  unasked?: "some" | "all";
  /** what the phone may do with it. Absent: nothing, for example because it comes from the person's account with the vendor */
  can?: ("switch" | "remove")[];
}

/** What an agent on the computer is connected to, as its own program says. */
export interface AgentConnections {
  agent: string;
  /** idle: not looked up since the bridge started. failed: its own program couldn't list them. unknown: there is no way to ask this agent */
  state: "idle" | "looking" | "ready" | "failed" | "unknown";
  servers: AgentConnection[];
  /** the phone may add one here */
  add?: true;
  /** the last change asked for from the phone since the bridge started */
  change?: {
    action: "add" | "switch" | "remove";
    name: string;
    state: "working" | "done" | "failed";
    /** failed: exists (there is one with this name), address (it can't be used), agent (the agent's own program refused it) */
    why?: "exists" | "address" | "agent";
  };
}

/** Something an agent wants to do that needs the person's OK. */
export interface Approval {
  id: string;
  /** stands for exactly what is shown; an answer repeats it */
  seen: string;
  /** agent id as in agents.list, when it's one of those */
  agent?: string;
  agentName: string;
  title: string;
  /** what will happen, in a line or two */
  summary: string;
  /** who or what it goes to */
  to?: string[];
  /** how many it goes to in all; `to` may list only some */
  toCount?: number;
  /** everything that will be sent or done */
  text?: string;
  /** ms; no answer by then means no */
  expiresAt: number;
  /** false: it can only be denied here, because part of it is missing */
  canAllow: boolean;
  state: "open" | "allowed" | "denied" | "expired" | "cancelled";
}

/** Answer to approvals.get and approvals.do, and sent again whenever something changes. */
export interface ApprovalsStateBody {
  /** random, new each time the bridge starts */
  session: string;
  /** waiting: the agents' host hasn't accepted this computer yet. unavailable: nothing here asks for approvals */
  access: "unavailable" | "off" | "connecting" | "waiting" | "on";
  /** the pending request to join, while waiting */
  request?: string;
  items: Approval[];
  /** agents whose mode the person can choose, and which ones each offers. Absent: none. cantAsk: a rule on this computer forbids it to ask, so it refuses what would need a yes */
  modes?: { agent: string; mode: AgentMode; offers: AgentMode[]; cantAsk?: boolean }[];
  /** agents whose connected tools the person switches on one by one. Absent: none */
  tools?: AgentTools[];
  /** what each agent on the computer is connected to. Absent from a bridge that can't look it up */
  connections?: AgentConnections[];
}

/** One model an agent can use, as its own tool names it. */
export interface AgentModel {
  id: string;
  name: string;
  /** what it's good for, in the vendor's words */
  about?: string;
  /** how long it can be told to think, least first. Absent: it can't be told */
  efforts?: string[];
  /** how long it thinks while nothing is chosen, if its tool says so. `none`: it doesn't */
  thinks?: string;
  /** used while no model is chosen: what the person's own settings on the computer say */
  isDefault?: true;
  /** a good balance of speed and quality for short questions */
  recommended?: true;
}

/** An agent's models. With one model and no `efforts` there is nothing to choose, only to show. Agents that don't say are left out. */
export interface AgentModels {
  agent: string;
  /** what is chosen. Absent: the computer's own settings count */
  model?: string;
  effort?: string;
  models: AgentModel[];
}

/** Choose an agent's model and thinking. Both are replaced: a field left out goes back to the computer's own settings. */
export interface ModelsSetBody {
  /** `session` from the latest models.state; the bridge refuses any other */
  session: string;
  agent: string;
  /** an `id` from that agent's `models` */
  model?: string;
  /** one of that model's `efforts` */
  effort?: string;
}

export interface NoteGetBody {
  agent: string;
}

/** Answer to note.get. */
export interface NoteStateBody {
  agent: string;
  /** what OpenComs tells this agent by itself, word for word. Absent: it can't be told anything, or isn't there */
  note?: string;
}

/** Answer to models.get and models.set, and sent again whenever something changes. */
export interface ModelsStateBody {
  /** random, new each time the bridge starts */
  session: string;
  agents: AgentModels[];
}

/**
 * No longer used; stays for older versions.
 * Phone -> bridge: the ElevenLabs key lives on a computer or server, so ask it for
 * passes. A pass opens one connection to ElevenLabs and dies within minutes.
 */
export interface VoiceGetBody {
  /** passes for listening, 0 to 3 */
  listen?: number;
  /** passes for speaking, 0 to 6 */
  speak?: number;
  /** also send the list of voices */
  voices?: boolean;
}

export interface VoiceInfo {
  id: string;
  name: string;
}

/** No longer used. Answer to voice.get. The key itself never travels. */
export interface VoiceStateBody {
  /** id of the voice.get this answers */
  ref: string;
  /** false: no speech service is set up behind this bridge */
  available: boolean;
  listen?: string[];
  speak?: string[];
  /** seconds these passes stay good, counted from arrival, since clocks differ */
  expiresIn?: number;
  voices?: VoiceInfo[];
  /** available, but it didn't work this time: why, in plain words */
  note?: string;
}

/**
 * Which build this is. The phone sends its own to the watch, and the watch answers
 * with its own, so the phone can say when the two don't match.
 */
export interface AboutBody {
  version: string;
  /** build number, higher is newer */
  build?: number;
}

/** "I'm too old for that message." Never sent in answer to another `unsupported`. */
export interface UnsupportedBody {
  /** the message type it doesn't know */
  type: string;
  /** id of that message */
  ref?: string;
}

export interface ThreadNewResultBody {
  thread: string;
  /** agent the new thread belongs to */
  agent?: string;
}

/**
 * Encrypted bodies. x1: shared key between device and bridge.
 * x1s: sealed by the relay's remote MCP endpoint to the device public key
 * (`e` = ephemeral X25519 public key). See packages/relay/README.md.
 */
export interface EncryptedBody {
  $enc: "x1";
  n: string;
  c: string;
  /** proof that agent, thread and ts are the sender's. Older senders leave it out */
  h?: string;
}
export interface SealedBody {
  $enc: "x1s";
  e: string;
  n: string;
  c: string;
}

export interface ThreadNewBody {
  agent: string;
}

export interface AgentsListResultBody {
  agents: AgentInfo[];
}

export interface BodyByType {
  "agents.list": Record<string, never>;
  "agents.list.result": AgentsListResultBody;
  "msg.user": MsgUserBody;
  status: StatusBody;
  stop: StopBody;
  "msg.agent": MsgAgentBody;
  "msg.agent.part": MsgAgentPartBody;
  ask: AskBody;
  answer: AnswerBody;
  "thread.new": ThreadNewBody;
  "thread.new.result": ThreadNewResultBody;
  "pair.offer": Record<string, unknown>;
  "pair.accept": PairAcceptBody;
  "pair.done": Record<string, unknown>;
  ping: Record<string, never>;
  pong: Record<string, never>;
  mood: MoodBody;
  "urgent.stop": Record<string, never>;
  "msg.read": MsgReadBody;
  "setup.get": Record<string, never>;
  "setup.do": SetupDoBody;
  "setup.state": SetupStateBody;
  "voice.get": VoiceGetBody;
  "voice.state": VoiceStateBody;
  "approvals.get": Record<string, never>;
  "approvals.do": ApprovalsDoBody;
  "approvals.state": ApprovalsStateBody;
  "models.get": Record<string, never>;
  "models.set": ModelsSetBody;
  "models.state": ModelsStateBody;
  "note.get": NoteGetBody;
  "note.state": NoteStateBody;
  "file.get": FileGetBody;
  "file.part": FilePartBody;
  "device.do": DeviceDoBody;
  "device.did": DeviceDidBody;
  about: AboutBody;
  unsupported: UnsupportedBody;
}

export interface Envelope<T extends MessageType = MessageType> {
  v: typeof PROTOCOL_VERSION;
  id: string;
  ts: number;
  pair: string;
  from: Sender;
  type: T;
  agent?: string;
  thread?: string;
  /** the person should be told now: the relay wakes a phone that isn't listening. Not encrypted. */
  wake?: true;
  body: BodyByType[T];
}

/** Max serialized envelope size in bytes (SPEC §3). */
export const MAX_ENVELOPE_BYTES = 256 * 1024;
/** Size of one piece of a file, so that it fits in an envelope once encrypted. */
export const FILE_PART_BYTES = 128 * 1024;
export const MAX_FILE_BYTES = 25 * 1024 * 1024;
export const MAX_ATTACHMENTS = 10;
/** Max notification/watch summary length. */
export const MAX_SUMMARY_CHARS = 120;
/** Longest reason on an urgent message. */
export const MAX_URGENT_CHARS = 80;
/** The phone rings at most this often in 24 hours, whoever asks... */
export const URGENT_PER_DAY = 30;
/** And at most this often within URGENT_BURST_MS, so that a confused agent can't ring on and on. */
export const URGENT_BURST = 5;
export const URGENT_BURST_MS = 10 * 60_000;
/** Wear OS Data Layer message path used between phone and watch. */
export const WEAR_PATH = "/opencoms/v0/env";
