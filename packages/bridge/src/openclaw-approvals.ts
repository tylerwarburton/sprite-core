import { createHash, createPrivateKey, generateKeyPairSync, randomBytes, sign } from "node:crypto";
import WebSocket from "ws";
import type { NewServer } from "./connect.js";
import { AGENT_MODES, type AgentConnection, type AgentMode } from "./adapters/types.js";

/**
 * Allow or deny what an OpenClaw agent wants to do, from the phone (SPEC.md §3, `approvals.*`).
 *
 * The bridge joins OpenClaw as its own device with one permission,
 * `operator.approvals`. It's off until the person turns it on from the phone,
 * and OpenClaw must accept the device too. OpenClaw keeps the clock and the
 * result: no answer in time means no, and if someone answered elsewhere first,
 * that answer stands.
 */
export interface Approval {
  id: string;
  /** hash of exactly what is shown; an answer must repeat it */
  seen: string;
  /** agent id as in agents.list, and what to call it */
  agent?: string;
  agentName: string;
  title: string;
  summary: string;
  /** who it goes to, when OpenClaw says so */
  to?: string[];
  /** how many it goes to in all; `to` lists five at most */
  toCount?: number;
  /** everything that will be sent or done */
  text?: string;
  expiresAt: number;
  /** false: part of it is missing here, or OpenClaw doesn't offer it, so it can only be denied */
  canAllow: boolean;
  state: "open" | "allowed" | "denied" | "expired" | "cancelled";
}

export interface ApprovalsState {
  session: string;
  /** waiting = OpenClaw hasn't accepted this computer yet; unavailable = there is no OpenClaw */
  access: "unavailable" | "off" | "connecting" | "waiting" | "on";
  /** what OpenClaw calls the request to join, while waiting */
  request?: string;
  items: Approval[];
  /** agents whose mode the person can choose */
  modes?: { agent: string; mode: AgentMode; offers: AgentMode[]; cantAsk?: boolean }[];
  /** agents whose connected tools the person switches on one by one */
  tools?: AgentTools[];
  /** what each agent here is connected to */
  connections?: AgentConnections[];
}

export interface AgentConnections {
  agent: string;
  state: "idle" | "looking" | "ready" | "failed" | "unknown";
  servers: AgentConnection[];
  /** one can be added */
  add?: true;
  change?: ConnectionChange;
}

/** The last change the phone asked for. */
export interface ConnectionChange { action: "add" | "switch" | "remove"; name: string; state: "working" | "done" | "failed"; why?: "exists" | "address" | "agent" }

export interface AgentTools {
  agent: string;
  state: "idle" | "looking" | "ready" | "failed";
  servers?: { name: string; on: boolean }[];
  tools: { name: string; on: boolean }[];
  blocked?: "version" | "many";
  /** may it run commands and change files? */
  acts?: boolean;
}

export type ApprovalsDo =
  | { session: string; action: "on" | "off" }
  | { session: string; action: "allow" | "deny"; id: string; seen: string }
  | { session: string; action: "mode"; agent: string; mode: AgentMode }
  | { session: string; action: "tools"; agent: string }
  | { session: string; action: "tool"; agent: string; tool: string; to: "on" | "off" }
  | { session: string; action: "acts"; agent: string; to: "on" | "off" }
  | { session: string; action: "add"; agent: string; server: NewServer }
  | { session: string; action: "switch"; agent: string; to: "on" | "off"; server: { name: string } }
  | { session: string; action: "remove"; agent: string; server: { name: string } };

const DO_KEYS: Record<string, string[]> = { on: [], off: [], allow: ["id", "seen"], deny: ["id", "seen"], mode: ["agent", "mode"], tools: ["agent"], tool: ["agent", "tool", "to"], acts: ["agent", "to"], add: ["agent"], switch: ["agent", "to"], remove: ["agent"] };

/** What a server's fields may look like (SPEC.md §3). A command to start isn't one of them. */
const SERVER: Record<string, RegExp> = { url: /^https?:\/\/[^\s]{1,1990}$/, key: /^(?=.{1,4000}$)[\x21-\x7e]([\x20-\x7e]*[\x21-\x7e])?$/, header: /^[A-Za-z0-9-]{1,64}$/ };

function isServer(v: unknown, add: boolean): boolean {
  if (!v || typeof v !== "object" || Array.isArray(v)) return false;
  const s = v as Record<string, unknown>;
  if (typeof s.name !== "string" || !(add ? /^[A-Za-z0-9]{1,32}$/ : /^[^]{1,128}$/).test(s.name) || (add && s.url === undefined)) return false;
  return Object.entries(s).every(([k, x]) => k === "name" || (add && Object.hasOwn(SERVER, k) && typeof x === "string" && SERVER[k]!.test(x)));
}

/** Strict on purpose, like setup.do: anything unexpected means the request is dropped. */
export function parseApprovalsDo(body: unknown): ApprovalsDo | null {
  if (!body || typeof body !== "object" || Array.isArray(body)) return null;
  const b = body as Record<string, unknown>;
  if (typeof b.session !== "string" || typeof b.action !== "string" || !Object.hasOwn(DO_KEYS, b.action)) return null;
  const needs = DO_KEYS[b.action]!;
  const changes = b.action === "add" || b.action === "switch" || b.action === "remove";
  if (changes && !isServer(b.server, b.action === "add")) return null;
  if (Object.keys(b).some((k) => k !== "session" && k !== "action" && !(changes && k === "server") && !needs.includes(k)) || needs.some((k) => typeof b[k] !== "string")) return null;
  if (b.action === "mode" && !AGENT_MODES.includes(b.mode as AgentMode)) return null;
  if (needs.includes("to") && b.to !== "on" && b.to !== "off") return null;
  return b as unknown as ApprovalsDo;
}

export interface OpenClawApprovalsOptions {
  /** the gateway's address, http(s) or ws(s) */
  url: string;
  token?: string;
  /** this computer's key for OpenClaw; there is one only while the person has this turned on */
  key: () => string | undefined;
  saveKey: (key: string | undefined) => void;
  /** may this phone decide? (its pairing proof checked out) */
  allowed: () => boolean;
  /** the agent as the phone knows it, by OpenClaw's id */
  agent?: (id: string) => { id: string; name: string } | undefined;
  version?: string;
  log?: (m: string, kept?: string) => void;
  retryMs?: number;
}

/** What OpenClaw's approval.get gives, as far as it's used here. */
interface Snapshot {
  id: string;
  status: "pending" | "allowed" | "denied" | "expired" | "cancelled";
  expiresAtMs: number;
  presentation: {
    kind: string;
    title: string;
    description: string;
    detail?: string;
    hasReviewEvidence?: boolean;
    agentId?: string | null;
    scope?: { kind: string; target?: string; recipients?: string[]; recipientCount?: number; amount?: string; currency?: string };
    allowedDecisions: string[];
  };
}
/** What a plugin on the OpenClaw machine can add: OpenClaw keeps only 512 characters and five names of a plugin's request. */
interface Full { title: string; summary: string; text: string; to?: string[] }
interface Frame { type: string; id?: string; event?: string; ok?: boolean; payload?: any; error?: { message?: string; details?: { code?: string; requestId?: string } } }

/** Long enough for any email; the relay takes at most 256 KB for a whole message. */
const MAX_TEXT = 20_000;
const MAX_ITEMS = 8;
const KEEP_CLOSED_MS = 10 * 60_000;
const CALL_MS = 10_000;

export class OpenClawApprovals {
  /** New every start, and every request must repeat it, so an old request can't be replayed. */
  readonly session = "a_" + randomBytes(12).toString("base64url");
  onChange: (s: ApprovalsState) => void = () => {};
  private access: ApprovalsState["access"] = "off";
  private request?: string;
  private items = new Map<string, Approval & { closedAt?: number }>();
  /** by request: the tool call it's about, and what the plugin gave for it */
  private asked = new Map<string, { call: string; full?: Full }>();
  private ws?: WebSocket;
  private calls = new Map<string, { ok: (v: any) => void; no: (e: Error) => void; timer: NodeJS.Timeout }>();
  private n = 0;
  private retry?: NodeJS.Timeout;
  private expiry?: NodeJS.Timeout;
  private log: (m: string, kept?: string) => void;

  constructor(private o: OpenClawApprovalsOptions) {
    this.log = o.log ?? (() => {});
  }

  state(): ApprovalsState {
    const items = [...this.items.values()]
      .filter((i) => !i.closedAt || Date.now() - i.closedAt < KEEP_CLOSED_MS)
      .sort((a, b) => Number(!!a.closedAt) - Number(!!b.closedAt) || a.expiresAt - b.expiresAt)
      .slice(0, MAX_ITEMS)
      .map(({ closedAt: _, ...i }) => i);
    // A phone that hasn't proved itself learns nothing about what the agents are doing.
    return { session: this.session, access: this.access, ...(this.request ? { request: this.request } : {}), items: this.o.allowed() ? items : [] };
  }

  /** Someone could still answer. */
  get busy() {
    return [...this.items.values()].some((i) => i.state === "open");
  }

  start() {
    if (this.o.key()) this.connect();
  }

  stop() {
    clearTimeout(this.retry);
    clearTimeout(this.expiry);
    const ws = this.ws;
    this.ws = undefined;
    ws?.close();
    this.dropCalls("stopped");
    this.request = undefined;
    this.access = "off";
  }

  async do(body: unknown): Promise<ApprovalsState> {
    const d = parseApprovalsDo(body);
    if (!d || d.session !== this.session || !this.o.allowed()) {
      this.log("ignored an approvals request that wasn't valid");
      return this.state();
    }
    if (d.action === "on") {
      if (!this.o.key()) this.o.saveKey(generateKeyPairSync("ed25519").privateKey.export({ format: "der", type: "pkcs8" }).toString("base64url"));
      if (!this.ws) this.connect();
    } else if (d.action === "off") {
      this.stop();
      this.items.clear();
      this.asked.clear();
      // Without the key nobody can use this device again, whatever OpenClaw remembers of it.
      this.o.saveKey(undefined);
    } else if (d.action === "allow" || d.action === "deny") {
      await this.decide(d.id, d.seen, d.action);
    }
    return this.state();
  }

  private async decide(id: string, seen: string, action: "allow" | "deny") {
    const item = this.items.get(id);
    if (item?.state !== "open" || item.seen !== seen) return this.log("ignored an answer to a request that isn't open");
    if (item.expiresAt <= Date.now()) return this.refresh(id);
    if (action === "allow" && !item.canAllow) return this.log("ignored an Allow for a request that can only be denied here");
    try {
      const r = await this.call("approval.resolve", { id, kind: "plugin", decision: action === "allow" ? "allow-once" : "deny" });
      this.take(r.approval);
      const state = this.items.get(id)?.state;
      this.log(`${item.agentName}: ${item.title}: ${state}`, `${item.agentName}: a request: ${state}`);
    } catch (e) {
      this.log(`couldn't answer OpenClaw: ${(e as Error).message}`);
      await this.refresh(id);
    }
  }

  // ---- OpenClaw's gateway connection ----

  private connect() {
    clearTimeout(this.retry);
    if (this.access !== "waiting") this.access = "connecting";
    const ws = new WebSocket(this.o.url.replace(/^http/, "ws").replace(/\/$/, ""), { handshakeTimeout: CALL_MS });
    this.ws = ws;
    ws.on("message", (d) => {
      if (this.ws !== ws) return;
      try {
        this.receive(JSON.parse(String(d)) as Frame);
      } catch (e) {
        this.log(`OpenClaw sent something unreadable: ${(e as Error).message}`);
      }
    });
    ws.on("error", (e) => this.ws === ws && this.log(`OpenClaw approvals: ${e.message}`));
    ws.on("close", () => {
      if (this.ws !== ws) return;
      this.ws = undefined;
      this.dropCalls("connection closed");
      if (this.access === "on") this.set("connecting");
      this.retry = setTimeout(() => this.connect(), this.o.retryMs ?? 10_000);
    });
  }

  private receive(m: Frame) {
    if (m.type === "res" && m.id) {
      const c = this.calls.get(m.id);
      if (!c) return;
      this.calls.delete(m.id);
      clearTimeout(c.timer);
      if (m.ok) c.ok(m.payload);
      else c.no(Object.assign(new Error(m.error?.message ?? "refused"), { details: m.error?.details }));
    } else if (m.event === "connect.challenge") {
      void this.hello(m.payload);
    } else if (m.event === "plugin.approval.requested" || m.event === "plugin.approval.resolved") {
      if (typeof m.payload?.id !== "string") return;
      this.note(m.payload);
      void this.refresh(m.payload.id);
    }
  }

  private async hello({ nonce, ts }: { nonce: string; ts: number }) {
    const key = this.o.key();
    if (!key) return this.stop();
    const priv = createPrivateKey({ key: Buffer.from(key, "base64url"), format: "der", type: "pkcs8" });
    const publicKey = priv.export({ format: "jwk" }).x!;
    const id = createHash("sha256").update(Buffer.from(publicKey, "base64url")).digest("hex");
    // One of the client names OpenClaw knows; the person sees displayName.
    const client = { id: "gateway-client", displayName: "OpenComs", version: this.o.version ?? "0", platform: process.platform, mode: "ui" };
    const scopes = ["operator.approvals"];
    const payload = ["v3", id, client.id, client.mode, "operator", scopes.join(","), ts, this.o.token ?? "", nonce, client.platform, ""].join("|");
    try {
      await this.call("connect", {
        minProtocol: 4,
        maxProtocol: 4,
        client,
        role: "operator",
        scopes,
        caps: ["approvals"],
        ...(this.o.token ? { auth: { token: this.o.token } } : {}),
        device: { id, publicKey, signature: sign(null, Buffer.from(payload), priv).toString("base64url"), signedAt: ts, nonce },
      });
      const list = (await this.call("plugin.approval.list", {})) as { id: string; request?: { toolCallId?: string } }[];
      list.forEach((x) => this.note(x));
      const open = [...this.items.values()].filter((i) => i.state === "open").map((i) => i.id);
      await Promise.all([...new Set([...list.map((x) => x.id), ...open])].map((x) => this.refresh(x)));
      this.request = undefined;
      this.set("on");
      this.log("OpenClaw approvals: on");
    } catch (e) {
      const d = (e as { details?: { code?: string; requestId?: string } }).details;
      if (d?.code === "PAIRING_REQUIRED") {
        if (this.request !== d.requestId) this.log(`OpenClaw hasn't accepted this computer yet. On the OpenClaw machine: openclaw devices approve ${d.requestId ?? ""}`);
        this.request = d.requestId;
        this.set("waiting");
      } else this.log(`OpenClaw approvals: ${(e as Error).message}`);
      this.ws?.close();
    }
  }

  private call(method: string, params: unknown): Promise<any> {
    return new Promise((ok, no) => {
      if (this.ws?.readyState !== WebSocket.OPEN) return no(new Error("not connected"));
      const id = String(++this.n);
      const timer = setTimeout(() => {
        this.calls.delete(id);
        no(new Error("no answer from OpenClaw"));
      }, CALL_MS);
      this.calls.set(id, { ok, no, timer });
      this.ws.send(JSON.stringify({ type: "req", id, method, params }));
    });
  }

  private dropCalls(why: string) {
    for (const c of this.calls.values()) {
      clearTimeout(c.timer);
      c.no(new Error(why));
    }
    this.calls.clear();
  }

  private set(access: ApprovalsState["access"]) {
    this.access = access;
    this.changed();
  }

  private changed() {
    clearTimeout(this.expiry);
    const next = Math.min(...[...this.items.values()].filter((i) => i.state === "open").map((i) => i.expiresAt));
    // Shortly after, so that OpenClaw has recorded it.
    if (Number.isFinite(next)) this.expiry = setTimeout(() => void this.expire(), Math.max(0, next - Date.now()) + 500);
    this.onChange(this.state());
  }

  private async expire() {
    const late = [...this.items.values()].filter((i) => i.state === "open" && i.expiresAt <= Date.now());
    await Promise.all(late.map((i) => this.refresh(i.id)));
    for (const i of late) if (this.items.get(i.id)?.state === "open") Object.assign(this.items.get(i.id)!, { state: "expired", closedAt: Date.now() });
    this.changed();
  }

  /** Ask OpenClaw how this request stands. */
  private async refresh(id: string) {
    try {
      const r = await this.call("approval.get", { id, includeReviewEvidence: true });
      const full = r.approval.status === "pending" && r.reviewEvidence === undefined ? await this.lookUp(r.approval) : undefined;
      this.take(r.approval, r.reviewEvidence, full);
    } catch (e) {
      this.log(`couldn't read a request from OpenClaw: ${(e as Error).message}`);
    }
  }

  private note(x: { id: string; request?: { toolCallId?: string | null } }) {
    const call = x.request?.toolCallId;
    if (call && !this.asked.has(x.id)) this.asked.set(x.id, { call });
  }

  /** The whole request from the plugin that made it (README), or undefined if it doesn't offer that. */
  private async lookUp(s: Snapshot): Promise<Full | undefined> {
    const a = this.asked.get(s.id);
    if (!a || a.full) return a?.full;
    try {
      const r = await fetch(`${this.o.url.replace(/^ws/, "http").replace(/\/$/, "")}/opencoms/approval?call=${encodeURIComponent(a.call)}`, {
        headers: this.o.token ? { authorization: `Bearer ${this.o.token}` } : {},
        redirect: "error",
        signal: AbortSignal.timeout(CALL_MS),
      });
      if (!r.ok) return;
      const f = (await r.json()) as Full;
      // Some models reuse call ids, so it must also be about the same thing.
      if (typeof f?.text !== "string" || !f.text || !same(f.title, s.presentation.title) || !same(f.summary, s.presentation.description)) return;
      if (f.to !== undefined && !(Array.isArray(f.to) && f.to.every((x) => typeof x === "string"))) return;
      return (a.full = f);
    } catch (e) {
      this.log(`couldn't read a whole request from OpenClaw: ${(e as Error).message}`);
    }
  }

  private take(s: Snapshot, evidence?: string, more?: Full) {
    const old = this.items.get(s.id);
    if (s.status !== "pending") {
      this.asked.delete(s.id);
      // Closed before this phone could see it: nothing to show.
      if (!old || old.closedAt) return;
      Object.assign(old, { state: s.status, closedAt: Date.now() });
      return this.changed();
    }
    const p = s.presentation;
    if (p.kind !== "plugin" || old?.closedAt) return;
    const full = evidence ?? more?.text ?? p.detail;
    const who = p.agentId ? this.o.agent?.(p.agentId) : undefined;
    const shown = {
      title: p.title,
      summary: p.description,
      ...(p.scope ? recipients(p.scope) : {}),
      ...(more?.to?.length && more.to.length >= (p.scope?.recipientCount ?? 0) ? { to: more.to, toCount: more.to.length } : {}),
      ...(full ? { text: full.slice(0, MAX_TEXT) } : {}),
      agentName: who?.name ?? p.agentId ?? "OpenClaw",
      expiresAt: s.expiresAtMs,
    };
    // Nobody should allow a message without seeing everyone it goes to.
    const allNamed = (shown.toCount ?? 0) <= (shown.to?.length ?? 0);
    const whole = allNamed && !(full === undefined && looksCut(p.description)) && (full?.length ?? 0) <= MAX_TEXT && !(p.hasReviewEvidence && evidence === undefined);
    const seen = createHash("sha256").update(JSON.stringify([s.id, shown])).digest("base64url").slice(0, 22);
    this.items.set(s.id, { id: s.id, seen, ...(who ? { agent: who.id } : {}), ...shown, canAllow: whole && p.allowedDecisions.includes("allow-once"), state: "open" });
    // Forget the oldest answers.
    for (const [id, i] of this.items) if (i.closedAt && Date.now() - i.closedAt > KEEP_CLOSED_MS) this.items.delete(id);
    this.changed();
  }
}

/** OpenClaw cleans up odd characters, so only letters and digits are compared. */
const same = (a: unknown, b: string) => typeof a === "string" && a.replace(/[^\p{L}\p{N}]/gu, "") === b.replace(/[^\p{L}\p{N}]/gu, "");

/** A description at OpenClaw's limit of 512, or one that says itself that there is more. */
const looksCut = (s: string) => s.length >= 500 || /(…|\.\.\.|\[[^\]]*(cut|more|truncated)[^\]]*\])\s*$/i.test(s);

function recipients(s: NonNullable<Snapshot["presentation"]["scope"]>): { to?: string[]; toCount?: number } {
  if (s.recipients?.length) return { to: s.recipients, toCount: s.recipientCount ?? s.recipients.length };
  return s.target ? { to: [s.target], ...(s.recipientCount ? { toCount: s.recipientCount } : {}) } : {};
}
