import { isEncBody, makeEnvelope, summarize, type AgentMsgBody, type AnswerBody, type Envelope, type From } from "./envelope.js";
import { sealBody } from "./crypto.js";
import type { Pusher } from "./push.js";
import type { PairRecord, Side, Store } from "./store.js";

/** Agent ids starting with this prefix are served by the relay's remote MCP endpoint, not the bridge. */
export const MCP_AGENT_PREFIX = "mcp";
/** Same as in packages/protocol. */
const URGENT_PER_DAY = 3;
const URGENT_GAP_MS = 10 * 60_000;
export const isMcpAgent = (agent?: string) => !!agent && (agent === MCP_AGENT_PREFIX || agent.startsWith(MCP_AGENT_PREFIX + ":"));

/** What the hub needs from a mailbox store (the Node Store, or a Durable Object's SQLite). */
export type MailStore = Pick<Store, "enqueue" | "pending" | "ack" | "clear" | "touch">;

/** A live connection the hub can push frames to. */
export interface Conn {
  send(data: string): void;
}

/** How long a message to a connector waits for its agent to fetch it. */
export const INBOX_TTL_MS = 7 * 24 * 60 * 60 * 1000;

/** Where live connections are tracked: in memory (Node) or by the Workers runtime (hibernatable sockets). */
export interface Sockets {
  list(pairId: string, side: Side): Conn[];
  closeAll(): void;
}

export interface AskRecord {
  pair: string;
  questionId: string;
  answer?: AnswerBody;
  expiresAt: number;
}

/** Durable MCP state: open ask_me questions and the MCP inbox. In memory by default. */
export interface HubState {
  getAsk(key: string): AskRecord | undefined;
  putAsk(key: string, a: AskRecord): void;
  /** Drop asks that expired before `before`. */
  pruneAsks(before: number): void;
  getInbox(pairId: string): Envelope[];
  setInbox(pairId: string, list: Envelope[]): void;
}

export class MemoryHubState implements HubState {
  private asks = new Map<string, AskRecord>();
  private inbox = new Map<string, Envelope[]>();
  getAsk(k: string) {
    return this.asks.get(k);
  }
  putAsk(k: string, a: AskRecord) {
    this.asks.set(k, a);
  }
  pruneAsks(before: number) {
    for (const [k, a] of this.asks) if (a.expiresAt < before) this.asks.delete(k);
  }
  getInbox(p: string) {
    return this.inbox.get(p) ?? [];
  }
  setInbox(p: string, l: Envelope[]) {
    if (l.length) this.inbox.set(p, l);
    else this.inbox.delete(p);
  }
}

export interface NodeLikeSocket extends Conn {
  on(ev: "close", fn: () => void): unknown;
  terminate(): void;
}

/** In-memory socket registry for the Node relay (`ws` sockets). */
export class NodeSockets implements Sockets {
  private map = new Map<string, { bridge: Set<NodeLikeSocket>; device: Set<NodeLikeSocket> }>();
  add(pairId: string, side: Side, ws: NodeLikeSocket) {
    const s = this.socks(pairId);
    s[side].add(ws);
    ws.on("close", () => s[side].delete(ws));
  }
  list(pairId: string, side: Side) {
    return [...this.socks(pairId)[side]];
  }
  closeAll() {
    for (const s of this.map.values()) for (const ws of [...s.bridge, ...s.device]) ws.terminate();
  }
  private socks(pairId: string) {
    let s = this.map.get(pairId);
    if (!s) this.map.set(pairId, (s = { bridge: new Set(), device: new Set() }));
    return s;
  }
}

/**
 * Routing core. Device-side envelopes go to the bridge mailbox; bridge and MCP
 * envelopes go to the device mailbox. Live sockets get them immediately; a
 * device that has no live socket, or doesn't confirm in time, gets an FCM data push.
 */
export class Hub {
  /** In-flight ask_me calls waiting for an answer (only lives as long as the request). */
  private waiters = new Map<string, ((a: AnswerBody) => void)[]>();

  constructor(
    public store: MailStore,
    private pusher: Pusher,
    private log: (m: string) => void = () => {},
    public sockets: Sockets = new NodeSockets(),
    /** msg.user envelopes addressed to MCP agents are kept cleartext by design (see README). */
    private state: HubState = new MemoryHubState(),
    /** how long a connected phone has to confirm a message before it gets a push too */
    private ackWaitMs = 4000,
  ) {}

  /** Node relay: register a `ws` socket and flush its mailbox. */
  attach(pairId: string, side: Side, ws: NodeLikeSocket) {
    (this.sockets as NodeSockets).add(pairId, side, ws);
    this.flushTo(pairId, side, ws);
  }

  /** Send everything still queued for this side down a freshly connected socket. */
  flushTo(pairId: string, side: Side, conn: Conn) {
    for (const env of this.store.pending(pairId, side)) conn.send(JSON.stringify(env));
  }

  isOnline(pairId: string, side: Side) {
    return this.sockets.list(pairId, side).length > 0;
  }

  /** Accept an envelope from an authenticated sender. Returns an error string or null. */
  accept(pair: PairRecord, senderSide: Side, env: Envelope): string | null {
    if (env.pair !== pair.id) return "pair mismatch";
    const fromDevice = env.from === "phone" || env.from === "watch";
    if (senderSide === "device" && !fromDevice) return "devices may only send from phone|watch";
    if (senderSide === "bridge" && env.from !== "bridge") return "bridge must send from bridge";

    if (fromDevice) {
      // Answers to relay-MCP questions are consumed here.
      if (env.type === "answer" && !isEncBody(env.body)) {
        const a = env.body as AnswerBody;
        const key = a ? `${pair.id}|${a.questionId}` : "";
        const pending = key ? this.state.getAsk(key) : undefined;
        if (pending) {
          this.state.putAsk(key, { ...pending, answer: a });
          for (const w of this.waiters.get(key)?.splice(0) ?? []) w(a);
          return null;
        }
      }
      if (env.type === "msg.user" && isMcpAgent(env.agent)) {
        this.state.setInbox(pair.id, [...this.state.getInbox(pair.id), env].slice(-100));
        return null;
      }
      this.deliver(pair, "bridge", env);
    } else {
      this.deliver(pair, "device", env);
    }
    return null;
  }

  deliver(pair: PairRecord, side: Side, env: Envelope) {
    this.store.enqueue(pair.id, side, env);
    const live = this.sockets.list(pair.id, side);
    const frame = JSON.stringify(env);
    for (const ws of live) {
      try {
        ws.send(frame);
      } catch {
        // Socket is closing; the envelope stays queued until it is acked.
      }
    }
    if (side !== "device" || !pair.pushTokens.length || !shouldPush(env)) return;
    // A sleeping phone's connection looks open long after it died, so only an ack proves the phone has it.
    if (live.length === 0) this.push(pair, env);
    else setTimeout(() => this.store.pending(pair.id, side).some((e) => e.id === env.id) && this.push(pair, env), this.ackWaitMs);
  }

  private push(pair: PairRecord, env: Envelope) {
    let summary: string | undefined;
    if (!pair.secure && !isEncBody(env.body)) summary = (env.body as Partial<AgentMsgBody>)?.summary;
    this.pusher
      .send(pair.pushTokens, { pair: pair.id, id: env.id, type: env.type, agent: env.agent, summary })
      .catch((e) => this.log(`push failed: ${(e as Error).message}`));
  }

  ack(pairId: string, side: Side, ids: string[]) {
    this.store.ack(pairId, side, ids);
  }

  // ---------- helpers used by the remote MCP endpoint ----------

  /** Build an MCP-originated envelope for the device, sealing the body when the pair is secure. */
  mcpEnvelope(pair: PairRecord, type: string, body: unknown, agent: string, thread?: string): Envelope {
    const env = makeEnvelope({ pair: pair.id, from: "mcp" as From, type, agent, thread, body });
    if (pair.secure) {
      // The phone that scanned last: a re-scan makes a new key and the old one is gone.
      const pub = pair.devices.findLast((d) => d.devicePub)?.devicePub;
      if (!pub) throw new Error("secure pair has no device key yet; pair the phone first");
      env.body = sealBody(pub, env, body);
    }
    return env;
  }

  /** Enforce the daily reach-out budget. Returns false when exhausted. */
  spendBudget(pair: PairRecord): boolean {
    const day = new Date().toISOString().slice(0, 10);
    if (pair.budget.day !== day) pair.budget = { ...pair.budget, day, used: 0 };
    if (pair.budget.used >= pair.budget.limit) return false;
    pair.budget.used++;
    this.store.touch();
    return true;
  }

  /** May a message ring now? The phone has the last word (SPEC.md §3); counting here too lets the agent know. */
  spendUrgent(pair: PairRecord, now = Date.now()): boolean {
    const sent = (pair.urgent ?? []).filter((t) => now - t < 86_400_000);
    if (sent.length >= URGENT_PER_DAY || sent.some((t) => now - t < URGENT_GAP_MS)) return false;
    pair.urgent = [...sent, now];
    this.store.touch();
    return true;
  }

  registerAsk(pairId: string, questionId: string, expiresAt: number) {
    this.state.pruneAsks(Date.now() - 3600_000);
    this.state.putAsk(`${pairId}|${questionId}`, { pair: pairId, questionId, expiresAt });
  }

  getAnswer(pairId: string, questionId: string): { known: boolean; answer?: AnswerBody; expired: boolean } {
    const a = this.state.getAsk(`${pairId}|${questionId}`);
    if (!a) return { known: false, expired: false };
    return { known: true, answer: a.answer, expired: !a.answer && a.expiresAt < Date.now() };
  }

  waitAnswer(pairId: string, questionId: string, ms: number): Promise<AnswerBody | null> {
    const key = `${pairId}|${questionId}`;
    const a = this.state.getAsk(key);
    if (!a) return Promise.resolve(null);
    if (a.answer) return Promise.resolve(a.answer);
    return new Promise((resolve) => {
      const list = this.waiters.get(key) ?? [];
      this.waiters.set(key, list);
      const done = (ans: AnswerBody) => {
        clearTimeout(t);
        this.waiters.delete(key);
        resolve(ans);
      };
      const t = setTimeout(() => {
        const i = list.indexOf(done);
        if (i >= 0) list.splice(i, 1);
        if (!list.length) this.waiters.delete(key);
        resolve(null);
      }, ms);
      list.push(done);
    });
  }

  /** Drop what waited too long. True when something is still waiting. */
  sweep(pairId: string, now = Date.now()): boolean {
    this.state.pruneAsks(now - 3600_000);
    const inbox = this.state.getInbox(pairId).filter((e) => now - e.ts < INBOX_TTL_MS);
    this.state.setInbox(pairId, inbox);
    // Reading a mailbox drops its old messages.
    return [this.store.pending(pairId, "bridge"), this.store.pending(pairId, "device"), inbox].some((l) => l.length > 0);
  }

  drainMcpInbox(pairId: string): Envelope[] {
    const box = this.state.getInbox(pairId);
    this.state.setInbox(pairId, []);
    return box;
  }

  closeAll() {
    this.sockets.closeAll();
  }
}

/** Only things the person should be woken for: replies, questions, agent-initiated messages. */
function shouldPush(env: Envelope) {
  return env.wake === true || env.type === "msg.agent" || env.type === "ask";
}

export { summarize };
