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

export interface Adapter {
  /** agent id used in envelopes (`agent` field) */
  id: string;
  kind: string;
  name: string;
  characterId: string;
  /** cheap check that this agent can be used on this machine */
  available(): Promise<boolean>;
  send(turn: AgentTurn, onStatus: (s: StatusBody) => void): Promise<string>;
}
