/**
 * The OpenComs relay on Cloudflare Workers.
 *
 * Same wire contract as the Node relay (packages/relay/README.md). Every
 * pairing lives in its own Durable Object (SQLite storage, hibernatable
 * WebSockets), so idle phones and bridges cost nothing and nobody has to run
 * a server. Tokens carry their pair id, so the front Worker can route without
 * a lookup table.
 */
import { DurableObject } from "cloudflare:workers";
import { makeEnvelope, validateEnvelope, type Envelope } from "../src/envelope.js";
import { Gate, network } from "../src/gate.js";
import { Hub, type AskRecord, type Conn, type HubState, type MailStore, type Sockets } from "../src/hub.js";
import { handleMcpFetch } from "../src/mcp-fetch.js";
import { FcmPusher, MemoryPusher, type Pusher } from "../src/push.js";
import { parseReport, REPORT_LIMIT, REPORT_TTL_MS, REPORTS_PER_HOUR } from "../src/reports.js";
import {
  authInPair, claimCode, isAbandoned, keepWaiting, MAIL_TTL_MS, sameSecret, MAILBOX_LIMIT, newPairId, newPairRecord, pairIdFromToken, refreshCode,
  removeDevice, TOO_MANY_PAIRS,
  type PairRecord, type Side,
} from "../src/store.js";

export interface Env {
  PAIRS: DurableObjectNamespace<PairRoom>;
  REPORTS: DurableObjectNamespace<ReportBox>;
  /** New pairings a minute from one address (wrangler.toml). */
  NEW_PAIRS: RateLimit;
  /** Lets the project owner read the reports. Without it nobody can. */
  REPORTS_TOKEN?: string;
  ALLOW_INSECURE?: string;
  FCM_SERVICE_ACCOUNT?: string;
  /** Overrides the advertised base URL (defaults to the request origin). */
  PUBLIC_URL?: string;
  ASK_WAIT_MS?: string;
  /** Tests only: how long a pairing waits for its first phone. */
  WAITING_MS?: string;
}

const VERSION = "0.1.0";
const MAX_BODY = 2 * 1024 * 1024;
const MAX_REPORT = 32 * 1024;
const ORIGIN_HEADER = "x-opencoms-origin";
const PAIR_HEADER = "x-opencoms-pair";

const CORS = {
  "access-control-allow-origin": "*",
  "access-control-allow-headers": "authorization, content-type, mcp-session-id, mcp-protocol-version",
  "access-control-expose-headers": "mcp-session-id",
};

function json(status: number, body?: unknown): Response {
  return new Response(body === undefined ? null : JSON.stringify(body), {
    status,
    headers: body === undefined ? CORS : { ...CORS, "content-type": "application/json" },
  });
}

function bearer(req: Request): string | undefined {
  const h = req.headers.get("authorization");
  return h?.startsWith("Bearer ") ? h.slice(7).trim() : undefined;
}

async function readJson(req: Request): Promise<unknown> {
  const text = await req.text();
  if (text.length > MAX_BODY) throw new Error("request body too large");
  if (!text) return undefined;
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
}

// ---------------------------------------------------------------- front Worker

export default {
  async fetch(req: Request, env: Env): Promise<Response> {
    if (req.method === "OPTIONS") return json(204);
    const url = new URL(req.url);
    const parts = url.pathname.split("/").filter(Boolean);
    const origin = (env.PUBLIC_URL || url.origin).replace(/\/$/, "");

    if (req.method === "GET" && (url.pathname === "/" || url.pathname === "/healthz")) {
      return json(200, { ok: true, service: "opencoms-relay", version: VERSION, host: "cloudflare" });
    }

    if (url.pathname === "/v0/reports") return env.REPORTS.get(env.REPORTS.idFromName("reports")).fetch(req);

    let pairId: string | null = null;
    if (req.method === "POST" && parts.length === 2 && parts[0] === "v0" && parts[1] === "pairs") {
      const { success } = await env.NEW_PAIRS.limit({ key: network(req.headers.get("cf-connecting-ip") ?? "") });
      if (!success) return json(429, { error: TOO_MANY_PAIRS });
      pairId = newPairId();
    }
    else if (url.pathname === "/v0/ws") pairId = pairIdFromToken(url.searchParams.get("token") ?? bearer(req));
    else if (parts[0] === "v0" && parts[1] === "pairs" && parts[2]) pairId = parts[2];
    else if (parts[0] === "mcp" && parts[1]) pairId = parts[1];
    else return json(404, { error: "not found" });

    if (!pairId || !/^p_[A-Za-z0-9_-]{1,40}$/.test(pairId)) {
      return json(url.pathname === "/v0/ws" ? 401 : 404, { error: url.pathname === "/v0/ws" ? "bad token" : "unknown pairing" });
    }
    const stub = env.PAIRS.get(env.PAIRS.idFromName(pairId));
    const fwd = new Request(req);
    fwd.headers.set(ORIGIN_HEADER, origin);
    fwd.headers.set(PAIR_HEADER, pairId);
    return stub.fetch(fwd);
  },
} satisfies ExportedHandler<Env>;

// ---------------------------------------------------------------- per-pair Durable Object

/** Mailbox + pair record in the object's SQLite storage. */
class DoStore implements MailStore {
  constructor(private sql: SqlStorage, private room: PairRoom) {}

  enqueue(_pairId: string, side: Side, env: Envelope) {
    this.sql.exec("INSERT OR IGNORE INTO mail (side, id, ts, json) VALUES (?, ?, ?, ?)", side, env.id, env.ts, JSON.stringify(env));
    this.room.sweepLater();
    this.sql.exec(
      "DELETE FROM mail WHERE side = ? AND seq NOT IN (SELECT seq FROM mail WHERE side = ? ORDER BY seq DESC LIMIT ?)",
      side, side, MAILBOX_LIMIT,
    );
  }

  pending(_pairId: string, side: Side): Envelope[] {
    this.sql.exec("DELETE FROM mail WHERE side = ? AND ts < ?", side, Date.now() - MAIL_TTL_MS);
    return this.sql.exec<{ json: string }>("SELECT json FROM mail WHERE side = ? ORDER BY seq", side).toArray().map((r) => JSON.parse(r.json) as Envelope);
  }

  ack(_pairId: string, side: Side, ids: string[]) {
    for (const id of ids) this.sql.exec("DELETE FROM mail WHERE side = ? AND id = ?", side, id);
  }

  clear(_pairId: string, side: Side) {
    this.sql.exec("DELETE FROM mail WHERE side = ?", side);
  }

  /** The hub mutated the pair record (budget, push tokens): persist it. */
  touch() {
    this.room.savePair();
  }
}

class DoHubState implements HubState {
  constructor(private sql: SqlStorage, private room: PairRoom) {}
  private get<T>(k: string): T | undefined {
    const row = this.sql.exec<{ v: string }>("SELECT v FROM kv WHERE k = ?", k).toArray()[0];
    return row ? (JSON.parse(row.v) as T) : undefined;
  }
  private put(k: string, v: unknown) {
    this.sql.exec("INSERT OR REPLACE INTO kv (k, v) VALUES (?, ?)", k, JSON.stringify(v));
  }
  getAsk(key: string) {
    return this.get<AskRecord>("ask:" + key);
  }
  putAsk(key: string, a: AskRecord) {
    this.put("ask:" + key, a);
  }
  pruneAsks(before: number) {
    for (const r of this.sql.exec<{ k: string; v: string }>("SELECT k, v FROM kv WHERE k LIKE 'ask:%'").toArray()) {
      if ((JSON.parse(r.v) as AskRecord).expiresAt < before) this.sql.exec("DELETE FROM kv WHERE k = ?", r.k);
    }
  }
  getInbox() {
    return this.get<Envelope[]>("inbox") ?? [];
  }
  setInbox(_pairId: string, list: Envelope[]) {
    if (list.length) {
      this.put("inbox", list);
      this.room.sweepLater();
    } else this.sql.exec("DELETE FROM kv WHERE k = 'inbox'");
  }
}

class DoSockets implements Sockets {
  constructor(private ctx: DurableObjectState) {}
  list(_pairId: string, side: Side): Conn[] {
    return this.ctx.getWebSockets(side).filter((ws) => ws.readyState === WebSocket.OPEN);
  }
  closeAll() {
    for (const ws of this.ctx.getWebSockets()) ws.close(1001, "relay shutting down");
  }
}

/** Answers that people reported in the app, for the project owner. Each is deleted after 90 days. */
export class ReportBox extends DurableObject<Env> {
  private sql = this.ctx.storage.sql;
  private gate = new Gate(REPORTS_PER_HOUR, 3_600_000);

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql.exec("CREATE TABLE IF NOT EXISTS reports (id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, json TEXT NOT NULL)");
  }

  private prune() {
    this.sql.exec("DELETE FROM reports WHERE ts < ?", Date.now() - REPORT_TTL_MS);
  }

  async alarm() {
    this.prune();
    const oldest = this.sql.exec<{ ts: number | null }>("SELECT MIN(ts) AS ts FROM reports").one().ts;
    if (oldest !== null) await this.ctx.storage.setAlarm(oldest + REPORT_TTL_MS + 1000);
  }

  async fetch(req: Request): Promise<Response> {
    if (req.method === "POST") {
      if (!this.gate.allow(network(req.headers.get("cf-connecting-ip") ?? ""))) return json(429, { error: "too many reports, try again later" });
      if (Number(req.headers.get("content-length") ?? 0) > MAX_REPORT) return json(413, { error: "report too large" });
      const text = await req.text();
      if (text.length > MAX_REPORT) return json(413, { error: "report too large" });
      let body: unknown;
      try {
        body = JSON.parse(text);
      } catch {
        // refused below
      }
      const report = parseReport(body);
      if (!report) return json(400, { error: "reason and text required" });
      this.prune();
      // Full means someone is flooding it: keep what is there.
      if (this.sql.exec<{ n: number }>("SELECT COUNT(*) AS n FROM reports").one().n >= REPORT_LIMIT) return json(503, { error: "can't take more reports now" });
      this.sql.exec("INSERT INTO reports (ts, json) VALUES (?, ?)", report.ts, JSON.stringify(report));
      if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(report.ts + REPORT_TTL_MS + 1000);
      return json(201, { ok: true });
    }
    if (!this.env.REPORTS_TOKEN || !sameSecret(bearer(req), this.env.REPORTS_TOKEN)) return json(401, { error: "bad token" });
    if (req.method !== "GET") return json(404, { error: "not found" });
    this.prune();
    const rows = this.sql.exec<{ id: number; json: string }>("SELECT id, json FROM reports ORDER BY id DESC").toArray();
    return json(200, { reports: rows.map((r) => ({ id: r.id, ...(JSON.parse(r.json) as object) })) });
  }
}

export class PairRoom extends DurableObject<Env> {
  private sql: SqlStorage;
  private pair: PairRecord | null;
  private hub: Hub;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec("CREATE TABLE IF NOT EXISTS kv (k TEXT PRIMARY KEY, v TEXT NOT NULL)");
    this.sql.exec(
      "CREATE TABLE IF NOT EXISTS mail (seq INTEGER PRIMARY KEY AUTOINCREMENT, side TEXT NOT NULL, id TEXT NOT NULL, ts INTEGER NOT NULL, json TEXT NOT NULL, UNIQUE (side, id))",
    );
    const row = this.sql.exec<{ v: string }>("SELECT v FROM kv WHERE k = 'pair'").toArray()[0];
    this.pair = row ? (JSON.parse(row.v) as PairRecord) : null;
    let pusher: Pusher = new MemoryPusher();
    if (env.FCM_SERVICE_ACCOUNT) {
      try {
        pusher = new FcmPusher(env.FCM_SERVICE_ACCOUNT);
      } catch {
        console.log("FCM_SERVICE_ACCOUNT is not valid JSON; push is off");
      }
    }
    this.hub = new Hub(new DoStore(this.sql, this), pusher, (m) => console.log(m), new DoSockets(ctx), new DoHubState(this.sql, this));
  }

  /** Nobody may ever come back for a message, so it can't wait for a visit to be deleted. */
  sweepLater() {
    this.ctx.waitUntil(this.wakeBy(Date.now() + MAIL_TTL_MS + 1000));
  }

  /** There is one alarm for everything, so it goes off for whatever comes first. */
  private async wakeBy(at: number) {
    const set = await this.ctx.storage.getAlarm();
    if (set === null || set > at) await this.ctx.storage.setAlarm(at);
  }

  async alarm() {
    const pair = this.pair;
    if (!pair) return;
    if (this.hub.isOnline(pair.id, "bridge")) this.stillWaiting();
    if (isAbandoned(pair)) return this.forget();
    if (pair.unclaimedUntil !== undefined) await this.wakeBy(pair.unclaimedUntil + 1000);
    if (this.hub.sweep(pair.id)) await this.wakeBy(Date.now() + MAIL_TTL_MS + 1000);
  }

  /** The computer is here, waiting for its first phone. */
  private stillWaiting() {
    if (this.pair && keepWaiting(this.pair, Date.now(), Number(this.env.WAITING_MS) || undefined)) this.savePair();
  }

  private async forget() {
    this.pair = null;
    await this.ctx.storage.deleteAll();
  }

  savePair() {
    if (this.pair) this.sql.exec("INSERT OR REPLACE INTO kv (k, v) VALUES ('pair', ?)", JSON.stringify(this.pair));
  }

  async fetch(req: Request): Promise<Response> {
    try {
      return await this.route(req);
    } catch (e) {
      console.log(`error: ${(e as Error).stack ?? e}`);
      return json(500, { error: "internal error" });
    }
  }

  private async route(req: Request): Promise<Response> {
    const url = new URL(req.url);
    const parts = url.pathname.split("/").filter(Boolean);
    const origin = req.headers.get(ORIGIN_HEADER) ?? url.origin;
    const pairId = req.headers.get(PAIR_HEADER) ?? "";
    const mcpUrl = (p: PairRecord) => `${origin}/mcp/${p.id}/${p.mcpSecret}`;

    // POST /v0/pairs -> create this object's pairing
    if (req.method === "POST" && parts.length === 2 && parts[1] === "pairs") {
      if (this.pair) return json(409, { error: "pair id collision, try again" });
      const b = (await readJson(req)) as { bridgePub?: string; secure?: boolean } | undefined;
      const secure = b?.secure !== false;
      if (!secure && this.env.ALLOW_INSECURE !== "1") return json(400, { error: "this relay requires end-to-end encrypted pairs" });
      if (secure && !b?.bridgePub) return json(400, { error: "bridgePub required for secure pairs" });
      this.pair = newPairRecord({ secure, bridgePub: b?.bridgePub, id: pairId });
      if (this.env.WAITING_MS) this.stillWaiting();
      this.savePair();
      await this.wakeBy(this.pair.unclaimedUntil! + 1000);
      const p = this.pair;
      return json(201, { pair: p.id, bridgeToken: p.bridgeToken, code: p.code, codeExpiresAt: p.codeExpiresAt, mcpUrl: mcpUrl(p), secure });
    }

    const pair = this.pair;
    if (!pair || pair.id !== pairId) return json(url.pathname === "/v0/ws" ? 401 : 404, { error: url.pathname === "/v0/ws" ? "bad token" : "unknown pairing" });

    // ---- remote MCP: /mcp/<pair>/<secret> (or Bearer <secret>) ----
    if (parts[0] === "mcp") {
      const secret = parts[2] ?? bearer(req);
      if (!secret || !sameSecret(secret, pair.mcpSecret)) return json(401, { error: "unknown MCP URL" });
      const body = req.method === "POST" ? await readJson(req) : undefined;
      const res = await handleMcpFetch(this.hub, pair, req, body, { askWaitMs: Number(this.env.ASK_WAIT_MS) || undefined });
      const out = new Response(res.body, res);
      for (const [k, v] of Object.entries(CORS)) out.headers.set(k, v);
      return out;
    }

    // ---- WebSocket: /v0/ws?token= ----
    if (url.pathname === "/v0/ws") {
      const auth = authInPair(pair, url.searchParams.get("token") ?? bearer(req));
      if (!auth) return json(401, { error: "bad token" });
      if (req.headers.get("upgrade")?.toLowerCase() !== "websocket") return json(426, { error: "expected a WebSocket upgrade" });
      const { 0: client, 1: server } = new WebSocketPair();
      this.ctx.acceptWebSocket(server, [auth.side]);
      if (auth.side === "bridge") this.stillWaiting();
      this.hub.flushTo(pair.id, auth.side, server);
      return new Response(null, { status: 101, webSocket: client });
    }

    const action = parts[3];

    // POST /v0/pairs/:pair/claim (no auth; one-time code)
    if (req.method === "POST" && action === "claim") {
      const b = (await readJson(req)) as { code?: string; devicePub?: string; deviceName?: string } | undefined;
      if (pair.secure && !b?.devicePub) return json(400, { error: "devicePub required for secure pairs" });
      const r = claimCode(pair, String(b?.code ?? ""), { name: String(b?.deviceName ?? "phone").slice(0, 80), devicePub: b?.devicePub });
      if (r === "bad-code") return json(403, { error: "pairing code is wrong, used, or expired; show a new QR" });
      this.savePair();
      this.hub.deliver(pair, "bridge", makeEnvelope({ pair: pair.id, from: "relay", type: "pair.done", body: { deviceName: r.name, devicePub: r.devicePub ?? null } }));
      return json(200, { deviceToken: r.token, pair: pair.id, secure: pair.secure, bridgePub: pair.bridgePub ?? null });
    }

    const auth = authInPair(pair, bearer(req));
    if (!auth) return json(401, { error: "bad token" });
    const side = auth.side;
    const other: Side = side === "device" ? "bridge" : "device";
    const otherKey = side === "device" ? "bridgeOnline" : "deviceOnline";

    if (req.method === "POST" && action === "envelopes") {
      const b = await readJson(req);
      const list = (Array.isArray(b) ? b : [b]) as Envelope[];
      const accepted: string[] = [];
      const rejected: { id?: string; error: string }[] = [];
      for (const env of list) {
        const err = validateEnvelope(env) ?? this.hub.accept(pair, side, env);
        if (err) rejected.push({ id: env?.id, error: err });
        else accepted.push(env.id);
      }
      return json(rejected.length && !accepted.length ? 400 : 200, { accepted, rejected, [otherKey]: this.hub.isOnline(pair.id, other) });
    }

    if (req.method === "GET" && action === "envelopes") {
      const waitS = Math.min(Number(url.searchParams.get("wait") ?? 0) || 0, 55);
      const deadline = Date.now() + waitS * 1000;
      let pending = this.hub.store.pending(pair.id, side);
      while (!pending.length && Date.now() < deadline) {
        await new Promise((r) => setTimeout(r, 200));
        if (!this.pair) break;
        pending = this.hub.store.pending(pair.id, side);
      }
      return json(200, { envelopes: pending, [otherKey]: this.hub.isOnline(pair.id, other) });
    }

    if (req.method === "POST" && action === "ack") {
      const b = (await readJson(req)) as { ids?: string[] } | undefined;
      this.hub.ack(pair.id, side, Array.isArray(b?.ids) ? b.ids.map(String) : []);
      return json(200, { ok: true });
    }

    if (req.method === "POST" && action === "push-token" && side === "device") {
      const b = (await readJson(req)) as { token?: string } | undefined;
      if (!b?.token) return json(400, { error: "token required" });
      if (!pair.pushTokens.includes(b.token)) pair.pushTokens = [...pair.pushTokens.slice(-4), b.token];
      this.savePair();
      return json(200, { ok: true });
    }

    if (req.method === "POST" && action === "leave" && auth.device) {
      const b = (await readJson(req)) as { pushToken?: string } | undefined;
      if (removeDevice(pair, auth.device, b?.pushToken)) {
        this.hub.store.clear(pair.id, "device");
        this.hub.drainMcpInbox(pair.id);
      }
      this.savePair();
      return json(200, { ok: true });
    }

    if (req.method === "POST" && action === "code" && side === "bridge") {
      refreshCode(pair);
      this.savePair();
      return json(200, { code: pair.code, codeExpiresAt: pair.codeExpiresAt });
    }

    if (req.method === "GET" && !action) {
      return json(200, {
        pair: pair.id, secure: pair.secure, devices: pair.devices.map((d) => ({ name: d.name, hasKey: !!d.devicePub })),
        bridgeOnline: this.hub.isOnline(pair.id, "bridge"), deviceOnline: this.hub.isOnline(pair.id, "device"),
        mcpUrl: side === "bridge" ? mcpUrl(pair) : undefined,
      });
    }

    if (req.method === "DELETE" && !action) {
      for (const ws of this.ctx.getWebSockets()) ws.close(4001, "unlinked");
      await this.forget();
      return json(200, { ok: true });
    }

    return json(404, { error: "not found" });
  }

  async webSocketMessage(ws: WebSocket, data: string | ArrayBuffer) {
    const side = this.ctx.getTags(ws)[0] as Side;
    const pair = this.pair;
    if (!pair) return ws.close(4001, "unlinked");
    let msg: unknown;
    try {
      msg = JSON.parse(typeof data === "string" ? data : new TextDecoder().decode(data));
    } catch {
      return ws.send(JSON.stringify({ ctl: "error", error: "invalid JSON" }));
    }
    const m = msg as { ctl?: string; ids?: string[] };
    if (m.ctl === "ack") return this.hub.ack(pair.id, side, Array.isArray(m.ids) ? m.ids.map(String) : []);
    if (m.ctl === "ping") return ws.send(JSON.stringify({ ctl: "pong", otherOnline: this.hub.isOnline(pair.id, side === "device" ? "bridge" : "device") }));
    const err = validateEnvelope(msg) ?? this.hub.accept(pair, side, msg as Envelope);
    ws.send(JSON.stringify(err ? { ctl: "nack", id: (msg as Envelope)?.id, error: err } : { ctl: "accepted", id: (msg as Envelope).id }));
  }

  async webSocketClose(ws: WebSocket, code: number) {
    try {
      ws.close(code === 1005 || code === 1006 ? 1000 : code, "bye");
    } catch {
      // already closed
    }
  }
}
