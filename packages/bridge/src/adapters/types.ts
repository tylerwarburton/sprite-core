import type { Changer } from "../connect.js";
import type { HandsAddress } from "../hands.js";
import type { StatusBody } from "@opencoms/relay";
import type { ChatFile } from "../files.js";
import type { VendorUsage } from "../usage.js";

export interface ChatMsg { role: "user" | "assistant"; content: string; files?: ChatFile[] }

export interface AgentTurn {
  /** may be empty when there are files */
  text: string;
  /** what the person sent along, already on this computer */
  files?: ChatFile[];
  /** conversation id; adapters may keep their own session per thread */
  thread: string;
  /** previous turns in this thread (oldest first), for stateless HTTP agents */
  history: ChatMsg[];
  /** what it is told about OpenComs, with the person's own words (note.ts) */
  system: string;
  signal?: AbortSignal;
  /** called with raw text as the agent writes it (may contain emotion markers); agents that can't stream never call it */
  onText?: (delta: string) => void;
}

export type OnStatus = (s: Pick<StatusBody, "note" | "progress"> & { state: "thinking" | "working" }) => void;

/** Steps of the agent's own plan, from whatever its tool calls their state. Nothing without a plan. */
export function planProgress(states: unknown[]): Pick<StatusBody, "progress"> {
  return states.length ? { progress: { done: states.filter((s) => s === "completed").length, total: states.length } } : {};
}

/** Something an agent wants to do on this computer. `text` is all of it. */
export interface ActionRequest { title: string; summary: string; text: string }
/** nobody: there is no phone that could answer */
export type ActionAnswer = "allowed" | "denied" | "expired" | "cancelled" | "nobody";

/** How much an agent may do by itself (SPEC.md §3). ask: the person decides. auto: its own safety check decides. full: nothing is checked. */
export const AGENT_MODES = ["ask", "auto", "full"] as const;
export type AgentMode = (typeof AGENT_MODES)[number];

/** One model an agent can use, as its own tool names it (SPEC.md §3, `models.*`). */
export interface ModelInfo { id: string; name: string; about?: string; efforts?: string[]; thinks?: string; isDefault?: true; recommended?: true }
/** Left out: as the person's own settings say. */
export interface Choice { model?: string; effort?: string }

/**
 * A server (a connected app) in the agent's own settings (SPEC.md §3, `connections`). set: it can't say whether that answers.
 * name: it can't use a server with such a name. unasked: the person's own settings let its tools run without asking.
 * can: what may be done with it from the phone.
 */
export interface AgentConnection { name: string; status: "ok" | "failed" | "signin" | "off" | "set" | "name"; tools?: number; unasked?: "some" | "all"; can?: ("switch" | "remove")[] }

export type AgentAuth = "subscription" | "api-key" | "local";

export interface Adapter {
  /** agent id used in envelopes (`agent` field) */
  id: string;
  kind: string;
  name: string;
  characterId: string;
  /** which AI account this talks to: claude | chatgpt | grok | copilot | gemini | openrouter | openclaw | ... */
  vendor?: string;
  /** how it's paid for: the person's own subscription plan, an API key, or something local (OpenClaw, echo) */
  auth?: AgentAuth;
  /** the main one of several agents behind the same vendor (see siblings) */
  primary?: boolean;
  /** kinds of attachment it understands: image, video, audio, file. Left out: text only */
  takes?: string[];
  /** it works with the files on this computer, so its replies can send them. cwd: where it works */
  localFiles?: { cwd: string };
  /** found by looking around on this computer: offered only once the person linked it */
  optIn?: boolean;
  /** cheap check that this agent can be used on this machine */
  available(): Promise<boolean>;
  send(turn: AgentTurn, onStatus: (s: StatusBody) => void): Promise<string>;
  /** set by the bridge: the agent said something nobody was waiting for, e.g. a background job finished */
  onMessage?: (m: { thread: string; text: string }) => void;
  /** it can use the phone and watch through the tools at `hands` */
  readonly usesDevice?: true;
  /** set by the bridge: where those tools are. Undefined while the person hasn't switched them on */
  hands?: () => HandsAddress | undefined;
  /** set by the bridge: ask the person before doing something, and wait for the answer */
  askFirst?: (r: ActionRequest, signal: AbortSignal) => Promise<ActionAnswer>;
  /** the modes it can work in on this computer. Left out: the person can't choose */
  offers?(): AgentMode[];
  /** a rule on this computer forbids it to ask: it refuses by itself what would need a yes */
  readonly cantAsk?: boolean;
  /** what the person's own settings for this agent already allow, used until they choose. Left out or undefined: ask */
  ownMode?(): AgentMode | undefined;
  /** set by the bridge: the mode to work in right now */
  mode?: () => AgentMode;
  /** the person chose another mode: use it for what is running, too */
  modeChanged?(): void;
  /** set by the bridge: this mode turned out not to work here */
  onModeRefused?: (mode: AgentMode, why?: string) => void;
  /** the models its own tool offers now, and how long each can think. Left out: it can't say */
  models?(): Promise<ModelInfo[]>;
  /** its model is set in its own app, so there is nothing to choose and it can change there at any time */
  showsModel?: true;
  /** the model that answers the next message, for an agent that can't know it by itself */
  runs?(): Promise<string | undefined>;
  /** its maker gave it instructions: it gets the person's words and nothing from OpenComs */
  ownNote?: true;
  /** set by the bridge: the model and thinking to use right now */
  choice?: () => Choice;
  /** the person chose another one: use it for what is kept ready, too */
  choiceChanged?(): void;
  /** what it is connected to, as its own program says. Undefined: there is no way to ask. Left out: it only chats. After `listTools` for an agent that has it */
  connections?(): Promise<AgentConnection[] | undefined>;
  /** add, switch or remove one in its own settings. An error text never holds an address or a key */
  changeConnection?: Changer;
  /** exact names of the connected (MCP) tools it has now. Only for an agent that can't ask: it uses just the ones the person switched on */
  listTools?(): Promise<string[]>;
  /** set by the bridge: the ones that are switched on */
  allowedTools?: () => string[];
  /** why none of them can be used right now */
  toolsBlocked?(): Promise<"version" | "many" | undefined>;
  /** runs commands and changes files without asking, so the person decides whether it may. Set by the bridge; not set means no */
  mayAct?: () => boolean;
  /** get ready for a first message with these instructions, so it doesn't wait for a slow start */
  warm?(system: string): void;
  /** how much of the plan is used, if the vendor's tool reports it */
  usage?(): Promise<VendorUsage | undefined>;
  /** the tool's own session for each conversation, so conversations go on after an update */
  sessions?: Map<string, string>;
  /** other agents behind the same connection (OpenClaw can run several), found by the last available() */
  siblings?(): Adapter[];
  /** the adapter for an agent, by the id its own host gives it */
  member?(id: string): Adapter | undefined;
  /** stop anything the adapter keeps running */
  close?(): void;
}
