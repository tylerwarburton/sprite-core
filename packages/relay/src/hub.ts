import { isEncBody, makeEnvelope, summarize, type AnswerBody, type Envelope, type From } from "./envelope.js";
import { sealBody } from "./crypto.js";
import type { Pusher } from "./push.js";
import { lock, open, type Locked } from "./lock.js";
import type { PairRecord, Side, Store } from "./store.js";

/**
 * What only matters while someone is looking: progress, the first sentences of a reply, and lists the
 * phone asks for again whenever it connects. A connected device gets these without a write to storage,
 * which is what the hosted relay pays for. Everything else is stored first.
 */
const PASSING = new Set([
  "status", "msg.agent.part", "agents.list", "agents.list.result", "setup.get", "setup.state", "voice.get", "voice.state",
  "approvals.get", "approvals.state", "models.get", "models.state", "note.get", "note.state", "file.get", "file.part", "device.do", "device.did", "ping", "pong", "about", "unsupported",
]);
const isPassing = (env: Envelope) => PASSING.has(env.type) && !env.wake;

/** One side of a pairing may send this much a minute. People and agents stay far below it. */
export const SENDS_PER_MINUTE = 3000;
export const STORED_PER_MINUTE = 300;

/** Agent ids starting with this prefix are served by the relay's remote MCP endpoint, not the bridge. */
export const MCP_AGENT_PREFIX = "mcp";
/** Same as in packages/protocol. */
const URGENT_PER_DAY = 30;
const URGENT_BURST = 5;
const URGENT_BURST_MS = 10 * 60_000;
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
  /** an AnswerBody, for the agent that asked */
  answer?: Locked;
  expiresAt: number;
}

/** A message to a connector. Only `ts` can be read here: the envelope is locked for the agent that fetches it. */
export interface Waiting { ts: number; env: Locked }

/** Durable MCP state: open ask_me questions and the MCP inbox. In memory by default. */
export interface HubState {
  getAsk(key: string): AskRecord | undefined;
  putAsk(key: string, a: AskRecord): void;
  /** Drop asks that expired before `before`. How many are left. */
  pruneAsks(before: number): number;
  getInbox(pairId: string): Waiting[];
  setInbox(pairId: string, list: Waiting[]): void;
}

export class MemoryHubState implements HubState {
  private asks = new Map<string, AskRecord>();
  private inbox = new Map<string, Waiting[]>();
  getAsk(k: string) {
    return this.asks.get(k);
  }
  putAsk(k: string, a: AskRecord) {
    this.asks.set(k, a);
  }
  pruneAsks(before: number) {
    for (const [k, a] of this.asks) if (a.expiresAt < before) this.asks.delete(k);
    return this.asks.size;
  }
  getInbox(p: string) {
    return this.inbox.get(p) ?? [];
  }
  setInbox(p: string, l: Waiting[]) {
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
 * device that has no live socket, or doesn't confirm in time, gets a push.
 */
export class Hub {
  /** In-flight ask_me calls waiting for an answer (only lives as long as the request). */
  private waiters = new Map<string, ((a: AnswerBody) => void)[]>();

  constructor(
    public store: MailStore,
    private pusher: Pusher,
    private log: (m: string) => void = () => {},
    public sockets: Sockets = new NodeSockets(),
    private state: HubState = new MemoryHubState(),
    /** how long a connected phone has to confirm a message before it gets a push too */
    private ackWaitMs = 4000,
  ) {}

  /** Passing messages that a connected device hasn't confirmed yet. Unconfirmed after [ackWaitMs], they are stored after all. */
  private held = new Map<string, Map<string, { env: Envelope; timer: ReturnType<typeof setTimeout> }>>();
  private sent = new Map<string, { since: number; all: number; stored: number }>();

  private hold(pairId: string, side: Side, env: Envelope) {
    const key = `${pairId}|${side}`;
    const box = this.held.get(key) ?? new Map<string, { env: Envelope; timer: ReturnType<typeof setTimeout> }>();
    if (box.has(env.id)) return;
    this.held.set(key, box);
    const timer = setTimeout(() => {
      this.letGo(pairId, side, env.id);
      try {
        this.store.enqueue(pairId, side, env);
      } catch (e) {
        this.log(`couldn't keep a message: ${(e as Error).message}`);
      }
    }, this.ackWaitMs);
    box.set(env.id, { env, timer });
  }

  private letGo(pairId: string, side: Side, id: string) {
    const key = `${pairId}|${side}`;
    const box = this.held.get(key);
    const h = box?.get(id);
    if (!box || !h) return false;
    clearTimeout(h.timer);
    box.delete(id);
    if (!box.size) this.held.delete(key);
    return true;
  }

  /** Everything this side hasn't confirmed, oldest first. */
  waiting(pairId: string, side: Side): Envelope[] {
    const stored = this.store.pending(pairId, side);
    const held = this.held.get(`${pairId}|${side}`);
    return held ? [...stored, ...[...held.values()].map((h) => h.env)].sort((a, b) => a.ts - b.ts) : stored;
  }

  /** Drop what waits for this side. */
  clear(pairId: string, side: Side) {
    for (const id of [...(this.held.get(`${pairId}|${side}`)?.keys() ?? [])]) this.letGo(pairId, side, id);
    this.store.clear(pairId, side);
  }

  private tooMany(pairId: string, side: Side, stored: boolean, now = Date.now()): boolean {
    const key = `${pairId}|${side}`;
    let n = this.sent.get(key);
    if (!n || now - n.since >= 60_000) {
      // Nobody else's count matters once its minute is over.
      for (const [k, v] of this.sent) if (now - v.since >= 60_000) this.sent.delete(k);
      this.sent.set(key, (n = { since: now, all: 0, stored: 0 }));
    }
    n.all++;
    if (stored) n.stored++;
    return n.all > SENDS_PER_MINUTE || (stored && n.stored > STORED_PER_MINUTE);
  }

  /** Node relay: register a `ws` socket and flush its mailbox. */
  attach(pairId: string, side: Side, ws: NodeLikeSocket) {
    (this.sockets as NodeSockets).add(pairId, side, ws);
    this.flushTo(pairId, side, ws);
  }

  /** Send everything still queued for this side down a freshly connected socket. */
  flushTo(pairId: string, side: Side, conn: Conn) {
    for (const env of this.waiting(pairId, side)) conn.send(JSON.stringify(env));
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
    if (this.tooMany(pair.id, senderSide, !isPassing(env) || !this.isOnline(pair.id, fromDevice ? "bridge" : "device"))) return "too many messages, slow down";

    if (fromDevice) {
      // Answers to relay-MCP questions are consumed here.
      if (env.type === "answer" && !isEncBody(env.body)) {
        const a = env.body as AnswerBody;
        const key = a ? `${pair.id}|${a.questionId}` : "";
        const pending = key ? this.state.getAsk(key) : undefined;
        if (pending) {
          this.state.putAsk(key, { ...pending, answer: lock(pair.lockPub, pair.id, a) });
          for (const w of this.waiters.get(key)?.splice(0) ?? []) w(a);
          return null;
        }
      }
      if (env.type === "msg.user" && isMcpAgent(env.agent)) {
        this.state.setInbox(pair.id, [...this.state.getInbox(pair.id), { ts: env.ts, env: lock(pair.lockPub, pair.id, env) }].slice(-100));
        return null;
      }
      this.deliver(pair, "bridge", env);
    } else {
      this.deliver(pair, "device", env);
    }
    return null;
  }

  deliver(pair: PairRecord, side: Side, env: Envelope) {
    const live = this.sockets.list(pair.id, side);
    if (live.length && isPassing(env)) this.hold(pair.id, side, env);
    else this.store.enqueue(pair.id, side, env);
    const frame = JSON.stringify(env);
    for (const ws of live) {
      try {
        ws.send(frame);
      } catch {
        // Socket is closing; the envelope waits until it is acked.
      }
    }
    if (side !== "device" || !pair.pushTokens.length || !shouldPush(env)) return;
    // A sleeping phone's connection looks open long after it died, so only an ack proves the phone has it.
    if (live.length === 0) this.push(pair);
    else setTimeout(() => this.store.pending(pair.id, side).some((e) => e.id === env.id) && this.push(pair), this.ackWaitMs);
  }

  /**
   * An agent wants to be let in (oauth.ts): the phone looks at once. Anyone who knows the pair's id can ask,
   * so [wake] a sleeping phone only for the first.
   */
  askPhone(pair: PairRecord, wake: boolean) {
    for (const ws of this.sockets.list(pair.id, "device")) {
      try {
        ws.send('{"ctl":"connect"}');
      } catch {
        // It looks again when it connects.
      }
    }
    if (wake && pair.pushTokens.length) this.push(pair);
  }

  private push(pair: PairRecord) {
    this.pusher
      .send(pair.pushTokens)
      .then((gone) => {
        if (!gone?.length) return;
        pair.pushTokens = pair.pushTokens.filter((t) => !gone.includes(t));
        this.store.touch();
      })
      .catch((e) => this.log(`push failed: ${(e as Error).message}`));
  }

  ack(pairId: string, side: Side, ids: string[]) {
    const stored = ids.filter((id) => !this.letGo(pairId, side, id));
    if (stored.length) this.store.ack(pairId, side, stored);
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
    if (sent.length >= URGENT_PER_DAY || sent.filter((t) => now - t < URGENT_BURST_MS).length >= URGENT_BURST) return false;
    pair.urgent = [...sent, now];
    this.store.touch();
    return true;
  }

  registerAsk(pairId: string, questionId: string, expiresAt: number) {
    this.state.pruneAsks(Date.now() - 3600_000);
    this.state.putAsk(`${pairId}|${questionId}`, { pair: pairId, questionId, expiresAt });
  }

  /** [key] opens what is locked for this pairing (authInPair, agentKey). */
  getAnswer(pairId: string, questionId: string, key: string): { known: boolean; answer?: AnswerBody; expired: boolean } {
    const a = this.state.getAsk(`${pairId}|${questionId}`);
    if (!a) return { known: false, expired: false };
    return { known: true, answer: a.answer && open<AnswerBody>(key, pairId, a.answer), expired: !a.answer && a.expiresAt < Date.now() };
  }

  waitAnswer(pairId: string, questionId: string, ms: number, keyToOpen: string): Promise<AnswerBody | null> {
    const key = `${pairId}|${questionId}`;
    const a = this.state.getAsk(key);
    if (!a) return Promise.resolve(null);
    if (a.answer) return Promise.resolve(open<AnswerBody>(keyToOpen, pairId, a.answer));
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
    const asks = this.state.pruneAsks(now - 3600_000);
    const inbox = this.state.getInbox(pairId).filter((e) => now - e.ts < INBOX_TTL_MS);
    this.state.setInbox(pairId, inbox);
    // Reading a mailbox drops its old messages.
    return [this.store.pending(pairId, "bridge"), this.store.pending(pairId, "device"), inbox].some((l) => l.length > 0) || asks > 0;
  }

  /** With [agent], what is for others stays for them. */
  drainMcpInbox(pairId: string, key: string, agent?: string): Envelope[] {
    const box = this.state.getInbox(pairId).map((w) => ({ w, env: open<Envelope>(key, pairId, w.env) }));
    const mine = ({ env: e }: { env: Envelope }) => !agent || e.agent === agent || e.agent === "mcp";
    this.state.setInbox(pairId, box.filter((x) => !mine(x)).map((x) => x.w));
    return box.filter(mine).map((x) => x.env);
  }

  clearMcpInbox(pairId: string) {
    this.state.setInbox(pairId, []);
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
