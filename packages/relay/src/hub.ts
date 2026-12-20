import type { WebSocket } from "ws";
import { isEncBody, makeEnvelope, summarize, type AgentMsgBody, type AnswerBody, type Envelope, type From } from "./envelope.js";
import { sealBody } from "./crypto.js";
import type { Pusher } from "./push.js";
import type { PairRecord, Side, Store } from "./store.js";

/** Agent ids starting with this prefix are served by the relay's remote MCP endpoint, not the bridge. */
export const MCP_AGENT_PREFIX = "mcp";
export const isMcpAgent = (agent?: string) => !!agent && (agent === MCP_AGENT_PREFIX || agent.startsWith(MCP_AGENT_PREFIX + ":"));

interface PendingAsk {
  pair: string;
  questionId: string;
  answer?: AnswerBody;
  waiters: ((a: AnswerBody) => void)[];
  expiresAt: number;
}

/**
 * Routing core. Device-side envelopes go to the bridge mailbox; bridge and MCP
 * envelopes go to the device mailbox. Live sockets get them immediately; a
 * device with no live socket gets an FCM data push.
 */
export class Hub {
  private sockets = new Map<string, { bridge: Set<WebSocket>; device: Set<WebSocket> }>();
  private asks = new Map<string, PendingAsk>(); // key: pair|questionId
  /** msg.user envelopes addressed to MCP agents (cleartext by design, see README). */
  private mcpInbox = new Map<string, Envelope[]>();

  constructor(public store: Store, private pusher: Pusher, private log: (m: string) => void = () => {}) {}

  attach(pairId: string, side: Side, ws: WebSocket) {
    const s = this.socks(pairId);
    s[side].add(ws);
    ws.on("close", () => s[side].delete(ws));
    for (const env of this.store.pending(pairId, side)) ws.send(JSON.stringify(env));
  }

  isOnline(pairId: string, side: Side) {
    return this.socks(pairId)[side].size > 0;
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
        const pending = a && this.asks.get(`${pair.id}|${a.questionId}`);
        if (pending) {
          pending.answer = a;
          for (const w of pending.waiters.splice(0)) w(a);
          return null;
        }
      }
      if (env.type === "msg.user" && isMcpAgent(env.agent)) {
        const box = this.mcpInbox.get(pair.id) ?? [];
        box.push(env);
        this.mcpInbox.set(pair.id, box.slice(-100));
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
    const live = this.socks(pair.id)[side];
    const frame = JSON.stringify(env);
    for (const ws of live) ws.send(frame);
    if (side === "device" && live.size === 0 && pair.pushTokens.length && shouldPush(env)) {
      let summary: string | undefined;
      if (!pair.secure && !isEncBody(env.body)) summary = (env.body as Partial<AgentMsgBody>)?.summary;
      this.pusher
        .send(pair.pushTokens, { pair: pair.id, id: env.id, type: env.type, agent: env.agent, summary })
        .catch((e) => this.log(`push failed: ${(e as Error).message}`));
    }
  }

  ack(pairId: string, side: Side, ids: string[]) {
    this.store.ack(pairId, side, ids);
  }

  // ---------- helpers used by the remote MCP endpoint ----------

  /** Build an MCP-originated envelope for the device, sealing the body when the pair is secure. */
  mcpEnvelope(pair: PairRecord, type: string, body: unknown, agent: string, thread?: string): Envelope {
    const env = makeEnvelope({ pair: pair.id, from: "mcp" as From, type, agent, thread, body });
    if (pair.secure) {
      const pub = pair.devices.find((d) => d.devicePub)?.devicePub;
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

  registerAsk(pairId: string, questionId: string, expiresAt: number) {
    this.asks.set(`${pairId}|${questionId}`, { pair: pairId, questionId, waiters: [], expiresAt });
    for (const [k, a] of this.asks) if (a.expiresAt < Date.now() - 3600_000) this.asks.delete(k);
  }

  getAnswer(pairId: string, questionId: string): { known: boolean; answer?: AnswerBody; expired: boolean } {
    const a = this.asks.get(`${pairId}|${questionId}`);
    if (!a) return { known: false, expired: false };
    return { known: true, answer: a.answer, expired: !a.answer && a.expiresAt < Date.now() };
  }

  waitAnswer(pairId: string, questionId: string, ms: number): Promise<AnswerBody | null> {
    const a = this.asks.get(`${pairId}|${questionId}`);
    if (!a) return Promise.resolve(null);
    if (a.answer) return Promise.resolve(a.answer);
    return new Promise((resolve) => {
      const t = setTimeout(() => {
        a.waiters = a.waiters.filter((w) => w !== done);
        resolve(null);
      }, ms);
      const done = (ans: AnswerBody) => {
        clearTimeout(t);
        resolve(ans);
      };
      a.waiters.push(done);
    });
  }

  drainMcpInbox(pairId: string): Envelope[] {
    const box = this.mcpInbox.get(pairId) ?? [];
    this.mcpInbox.delete(pairId);
    return box;
  }

  closeAll() {
    for (const s of this.sockets.values()) for (const ws of [...s.bridge, ...s.device]) ws.terminate();
  }

  private socks(pairId: string) {
    let s = this.sockets.get(pairId);
    if (!s) {
      s = { bridge: new Set(), device: new Set() };
      this.sockets.set(pairId, s);
    }
    return s;
  }
}

/** Only things the person should be woken for: replies, questions, agent-initiated messages. */
function shouldPush(env: Envelope) {
  return env.type === "msg.agent" || env.type === "ask";
}

export { summarize };
