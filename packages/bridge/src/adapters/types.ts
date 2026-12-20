import type { StatusBody } from "@opencoms/relay";

export interface ChatMsg { role: "user" | "assistant"; content: string }

export interface AgentTurn {
  text: string;
  /** conversation id; adapters may keep their own session per thread */
  thread: string;
  /** previous turns in this thread (oldest first), for stateless HTTP agents */
  history: ChatMsg[];
  /** character + watch style instructions */
  system: string;
  signal?: AbortSignal;
}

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
  /** cheap check that this agent can be used on this machine */
  available(): Promise<boolean>;
  send(turn: AgentTurn, onStatus: (s: StatusBody) => void): Promise<string>;
}
