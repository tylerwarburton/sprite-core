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
}

export interface MsgUserBody {
  text?: string;
  audio?: AudioRef;
  replyTo?: string;
}

export interface StatusBody {
  state: StatusState;
  note?: string;
  /** id of the msg.user this status refers to */
  ref?: string;
  /** alias of ref accepted from older bridges; prefer ref */
  replyTo?: string;
}

export interface Segment {
  text: string;
  /** emotion name; core set or character-defined */
  emotion?: string;
  audio?: AudioRef;
}

export interface Attachment {
  kind: "image" | "link" | "card";
  url?: string;
  title?: string;
  text?: string;
  mime?: string;
  ref?: string;
}

export interface MsgAgentBody {
  text: string;
  segments: Segment[];
  attachments?: Attachment[];
  /** ≤ 120 chars, shown in notifications and on the watch */
  summary: string;
  replyTo?: string;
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
  "msg.agent": MsgAgentBody;
  "msg.agent.part": MsgAgentPartBody;
  ask: AskBody;
  answer: AnswerBody;
  "thread.new": ThreadNewBody;
  "thread.new.result": ThreadNewResultBody;
  "pair.offer": Record<string, unknown>;
  "pair.accept": Record<string, unknown>;
  "pair.done": Record<string, unknown>;
  ping: Record<string, never>;
  pong: Record<string, never>;
  mood: MoodBody;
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
  body: BodyByType[T];
}

/** Max serialized envelope size in bytes (SPEC §3). */
export const MAX_ENVELOPE_BYTES = 256 * 1024;
/** Max notification/watch summary length. */
export const MAX_SUMMARY_CHARS = 120;
/** Wear OS Data Layer message path used between phone and watch. */
export const WEAR_PATH = "/opencoms/v0/env";
