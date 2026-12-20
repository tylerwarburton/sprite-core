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
  "ask",
  "answer",
  "thread.new",
  "thread.new.result",
  "pair.offer",
  "pair.accept",
  "pair.done",
  "ping",
  "pong",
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
  ask: AskBody;
  answer: AnswerBody;
  "thread.new": ThreadNewBody;
  "thread.new.result": { thread: string };
  "pair.offer": Record<string, unknown>;
  "pair.accept": Record<string, unknown>;
  "pair.done": Record<string, unknown>;
  ping: Record<string, never>;
  pong: Record<string, never>;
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
