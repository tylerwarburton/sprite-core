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
import type { Envelope } from "../src/envelope.js";
import { troubleFrom } from "../src/full.js";
import { Gate, network } from "../src/gate.js";
import { Hub, type AskRecord, type Conn, type HubState, type MailStore, type Sockets, type Waiting } from "../src/hub.js";
import { hash, lock, sameSecret } from "../src/lock.js";
import { handleMcpFetch } from "../src/mcp-fetch.js";
import { agentKey, oauthPath, plainMcpUrl, routeOAuth, signInHeader, tidyConnect } from "../src/oauth.js";
import { ApnsPusher, type ApnsSettings, FcmPusher, PushRouter } from "../src/push.js";
import { parseReport, REPORT_LIMIT, REPORT_TTL_MS, REPORTS_PER_HOUR } from "../src/reports.js";
import { newPairAnswer, newPairOptions, onFrame, routePair, type PairHost } from "../src/routes.js";
import {
  authInPair, isAbandoned, keepWaiting, lockUp, MAIL_TTL_MS, MAILBOX_BYTES, MAILBOX_LIMIT, newPairId, newPairRecord, oldClients, pairIdFromToken,
  TOO_MANY_PAIRS,
  type OldPairRecord, type PairRecord, type Side,
} from "../src/store.js";

export interface Env extends ApnsSettings {
  PAIRS: DurableObjectNamespace<PairRoom>;
  REPORTS: DurableObjectNamespace<ReportBox>;
  /** New pairings a minute from one address (wrangler.toml). */
  NEW_PAIRS: RateLimit;
  /** Calls a minute to one pairing's address for agents from one network (wrangler.toml). */
  AGENT_CALLS: RateLimit;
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
/** How long a pairing's readable record from before the locks stays, for a relay that has to go back a version. */
const OLD_RECORD_MS = 3 * 24 * 60 * 60 * 1000;
const ASKING_MS = 60 * 60 * 1000;
const ORIGIN_HEADER = "x-opencoms-origin";
const PAIR_HEADER = "x-opencoms-pair";

const CORS = {
  "access-control-allow-origin": "*",
  "access-control-allow-headers": "authorization, content-type, mcp-session-id, mcp-protocol-version",
  "access-control-expose-headers": "mcp-session-id, www-authenticate",
};

function json(status: number, body?: unknown, extra: Record<string, string> = {}): Response {
  return new Response(body === undefined ? null : JSON.stringify(body), {
    status,
    headers: body === undefined ? { ...CORS, ...extra } : { ...CORS, ...extra, "content-type": "application/json" },
  });
}

/** Says whether the relay is full, which nobody can fix at home, or only stumbled. */
function trouble(e: unknown): Response {
  const t = troubleFrom(e);
  console.log(`error: ${(e as Error)?.stack ?? e}`);
  return json(t.reason === "full" ? 503 : 500, t);
}

function bearer(req: Request): string | undefined {
  const h = req.headers.get("authorization");
  return h?.startsWith("Bearer ") ? h.slice(7).trim() : undefined;
}

async function readText(req: Request): Promise<string> {
  const text = await req.text();
  if (text.length > MAX_BODY) throw new Error("request body too large");
  return text;
}

async function readJson(req: Request): Promise<unknown> {
  const text = await readText(req);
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
    else if (oauthPath(url.pathname)) pairId = oauthPath(url.pathname)!.pair;
    else return json(404, { error: "not found" });

    if (!pairId || !/^p_[A-Za-z0-9_-]{1,40}$/.test(pairId)) {
      return json(url.pathname === "/v0/ws" ? 401 : 404, { error: url.pathname === "/v0/ws" ? "bad token" : "unknown pairing" });
    }
    if (parts[0] === "mcp") {
      // By network too, so a stranger who knows the pairing can only stop themselves.
      const { success } = await env.AGENT_CALLS.limit({ key: `${pairId} ${network(req.headers.get("cf-connecting-ip") ?? "")}` });
      if (!success) return json(429, { error: "too many calls, try again in a minute" }, { "retry-after": "60" });
    }
    const stub = env.PAIRS.get(env.PAIRS.idFromName(pairId));
    const fwd = new Request(req);
    fwd.headers.set(ORIGIN_HEADER, origin);
    fwd.headers.set(PAIR_HEADER, pairId);
    try {
      return await stub.fetch(fwd);
    } catch (e) {
      return trouble(e); // an object that can't start can't explain itself
    }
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
      `DELETE FROM mail WHERE side = ? AND seq IN (SELECT seq FROM (
         SELECT seq, ROW_NUMBER() OVER (ORDER BY seq DESC) AS n, SUM(LENGTH(json)) OVER (ORDER BY seq DESC) AS size FROM mail WHERE side = ?
       ) WHERE n > ? OR size > ?)`,
      side, side, MAILBOX_LIMIT, MAILBOX_BYTES,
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
    return this.get<AskRecord>("asked:" + key);
  }
  putAsk(key: string, a: AskRecord) {
    this.put("asked:" + key, a);
  }
  pruneAsks(before: number) {
    let left = 0;
    for (const r of this.sql.exec<{ k: string; v: string }>("SELECT k, v FROM kv WHERE k LIKE 'asked:%'").toArray()) {
      if ((JSON.parse(r.v) as AskRecord).expiresAt < before) this.sql.exec("DELETE FROM kv WHERE k = ?", r.k);
      else left++;
    }
    return left;
  }
  getInbox() {
    return this.get<Waiting[]>("waiting") ?? [];
  }
  setInbox(_pairId: string, list: Waiting[]) {
    if (list.length) {
      this.put("waiting", list);
      this.room.sweepLater();
    } else this.sql.exec("DELETE FROM kv WHERE k = 'waiting'");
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

/** Answers that people reported in the app, for the project owner. Each is deleted after 30 days. */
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
    // Anyone can ask for a pairing that doesn't exist. That must not write or leave anything behind.
    const made = this.sql.exec("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'kv'").toArray().length > 0;
    this.pair = made ? this.load() : null;
    let fcm: FcmPusher | null = null;
    try {
      if (env.FCM_SERVICE_ACCOUNT) fcm = new FcmPusher(env.FCM_SERVICE_ACCOUNT);
    } catch {
      console.log("FCM_SERVICE_ACCOUNT is not valid JSON; push to Android is off");
    }
    const pusher = new PushRouter(fcm, ApnsPusher.from(env));
    this.hub = new Hub(new DoStore(this.sql, this), pusher, (m) => console.log(m), new DoSockets(ctx), new DoHubState(this.sql, this));
  }

  private read(k: string): string | undefined {
    return this.sql.exec<{ v: string }>("SELECT v FROM kv WHERE k = ?", k).toArray()[0]?.v;
  }

  /** Which readable record the locked one was made from, and when. */
  private lockedFrom() {
    const v = this.read("link-from");
    return v ? (JSON.parse(v) as { hash: string; at: number }) : undefined;
  }

  private load(): PairRecord | null {
    const [now, old] = [this.read("link"), this.read("pair")];
    if (!old) return now ? (JSON.parse(now) as PairRecord) : null;
    const put = (k: string, v: string) => this.sql.exec("INSERT OR REPLACE INTO kv (k, v) VALUES (?, ?)", k, v);
    let pair: PairRecord;
    // An earlier version may have been back for a while. If it changed something, what it left counts.
    if (now && this.lockedFrom()?.hash === hash(old)) {
      pair = JSON.parse(now) as PairRecord;
      if (!pair.oldClients) {
        // The first version with the locks forgot them.
        pair.oldClients = oldClients(JSON.parse(old) as OldPairRecord);
        put("link", JSON.stringify(pair));
      }
    } else {
      pair = lockUp(JSON.parse(old) as OldPairRecord);
      this.sql.exec("DELETE FROM kv WHERE k = 'waiting' OR k LIKE 'asked:%'"); // locked with another key
      put("link", JSON.stringify(pair));
      put("link-from", JSON.stringify({ hash: hash(old), at: Date.now() }));
      this.ctx.waitUntil(this.wakeBy(Date.now() + OLD_RECORD_MS));
    }
    // What an earlier version left readable is locked now, and the readable one goes at once.
    const inbox = JSON.parse(this.read("inbox") ?? "[]") as Envelope[];
    if (inbox.length) put("waiting", JSON.stringify(inbox.map((env): Waiting => ({ ts: env.ts, env: lock(pair.lockPub, pair.id, env) }))));
    for (const r of this.sql.exec<{ k: string; v: string }>("SELECT k, v FROM kv WHERE k LIKE 'ask:%'").toArray()) {
      const { answer, ...a } = JSON.parse(r.v) as Omit<AskRecord, "answer"> & { answer?: unknown };
      put(r.k.replace("ask:", "asked:"), JSON.stringify({ ...a, ...(answer ? { answer: lock(pair.lockPub, pair.id, answer) } : {}) } satisfies AskRecord));
    }
    this.sql.exec("DELETE FROM kv WHERE k = 'inbox' OR k LIKE 'ask:%'");
    return pair;
  }

  /** The record from before the locks holds the phone's name and tokens. */
  private dropOld() {
    this.sql.exec("DELETE FROM kv WHERE k IN ('pair', 'link-from')");
  }

  private makeTables() {
    this.sql.exec("CREATE TABLE IF NOT EXISTS kv (k TEXT PRIMARY KEY, v TEXT NOT NULL)");
    this.sql.exec(
      "CREATE TABLE IF NOT EXISTS mail (seq INTEGER PRIMARY KEY AUTOINCREMENT, side TEXT NOT NULL, id TEXT NOT NULL, ts INTEGER NOT NULL, json TEXT NOT NULL, UNIQUE (side, id))",
    );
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
    if (this.hub.isOnline(pair.id, "bridge") || this.hub.isOnline(pair.id, "device")) this.stillWaiting();
    if (isAbandoned(pair)) return this.forget();
    if (pair.unclaimedUntil !== undefined) await this.wakeBy(pair.unclaimedUntil + 1000);
    const asking = tidyConnect(pair);
    this.savePair();
    const from = this.lockedFrom();
    if (from && Date.now() >= from.at + OLD_RECORD_MS) this.dropOld();
    else if (from) await this.wakeBy(from.at + OLD_RECORD_MS);
    if (this.hub.sweep(pair.id)) await this.wakeBy(Date.now() + MAIL_TTL_MS + 1000);
    if (asking) await this.wakeBy(Date.now() + ASKING_MS);
  }

  /** The computer or the phone is here, so the pairing gets its full time again. */
  private stillWaiting() {
    const p = this.pair;
    if (!p || !keepWaiting(p, Date.now(), (!p.devices.length && Number(this.env.WAITING_MS)) || undefined)) return;
    this.savePair();
    this.ctx.waitUntil(this.wakeBy(p.unclaimedUntil! + 1000));
  }

  private async forget() {
    this.pair = null;
    await this.ctx.storage.deleteAll();
  }

  savePair() {
    if (this.pair) this.sql.exec("INSERT OR REPLACE INTO kv (k, v) VALUES ('link', ?)", JSON.stringify(this.pair));
  }

  async fetch(req: Request): Promise<Response> {
    try {
      return await this.route(req);
    } catch (e) {
      return trouble(e);
    }
  }

  private async route(req: Request): Promise<Response> {
    const url = new URL(req.url);
    const parts = url.pathname.split("/").filter(Boolean);
    const origin = req.headers.get(ORIGIN_HEADER) ?? url.origin;
    const pairId = req.headers.get(PAIR_HEADER) ?? "";
    const mcpUrl = (p: PairRecord, secret: string) => `${origin}/mcp/${p.id}/${secret}`;

    // POST /v0/pairs -> create this object's pairing
    if (req.method === "POST" && parts.length === 2 && parts[1] === "pairs") {
      if (this.pair) return json(409, { error: "pair id collision, try again" });
      const want = newPairOptions(await readJson(req), this.env.ALLOW_INSECURE === "1");
      if ("status" in want) return json(want.status, want.body);
      this.makeTables();
      const fresh = newPairRecord({ ...want, id: pairId });
      this.pair = fresh.pair;
      if (this.env.WAITING_MS) this.stillWaiting();
      this.savePair();
      await this.wakeBy(this.pair.unclaimedUntil! + 1000);
      const made = newPairAnswer(fresh, mcpUrl(this.pair, fresh.mcpSecret));
      return json(made.status, made.body);
    }

    const pair = this.pair;
    if (!pair || pair.id !== pairId) return json(url.pathname === "/v0/ws" ? 401 : 404, { error: url.pathname === "/v0/ws" ? "bad token" : "unknown pairing" });

    // ---- remote MCP: /mcp/<pair>/<secret> (or Bearer <secret>) ----
    if (parts[0] === "mcp") {
      const key = agentKey(pair, parts[2], bearer(req), () => this.savePair());
      if (!key) {
        return json(401, { error: "unknown MCP URL" }, parts[2] ? {} : signInHeader(origin, pair));
      }
      const body = req.method === "POST" ? await readJson(req) : undefined;
      const res = await handleMcpFetch(this.hub, pair, key, req, body, { askWaitMs: Number(this.env.ASK_WAIT_MS) || undefined });
      const out = new Response(res.body, res);
      for (const [k, v] of Object.entries(CORS)) out.headers.set(k, v);
      return out;
    }

    // ---- signing in for the address without a key ----
    const signIn = oauthPath(url.pathname);
    if (signIn) {
      const a = await routeOAuth(origin, pair, { method: req.method, what: signIn.what, query: url.searchParams, ip: req.headers.get("cf-connecting-ip") ?? "", text: () => readText(req) }, () => {
        this.savePair();
        this.ctx.waitUntil(this.wakeBy(Date.now() + ASKING_MS + 1000));
      }, (first) => this.hub.askPhone(pair, first));
      return a.html === undefined ? json(a.status, a.body, a.headers) : new Response(a.html, { status: a.status, headers: { ...a.headers, "content-type": "text/html; charset=utf-8" } });
    }

    // ---- WebSocket: /v0/ws?token= ----
    if (url.pathname === "/v0/ws") {
      const auth = authInPair(pair, url.searchParams.get("token") ?? bearer(req));
      if (!auth) return json(401, { error: "bad token" });
      if (req.headers.get("upgrade")?.toLowerCase() !== "websocket") return json(426, { error: "expected a WebSocket upgrade" });
      const { 0: client, 1: server } = new WebSocketPair();
      this.ctx.acceptWebSocket(server, [auth.side]);
      this.stillWaiting();
      this.hub.flushTo(pair.id, auth.side, server);
      return new Response(null, { status: 101, webSocket: client });
    }

    const host: PairHost = {
      hub: this.hub, mcpUrl,
      plainMcpUrl: (p) => plainMcpUrl(origin, p),
      save: () => {
        this.savePair();
        // What an earlier version left would let a phone or an address back in that is gone.
        if (req.method === "POST" && ["leave", "mcp-url", "claim"].includes(parts[3] ?? "")) this.dropOld();
        // The last phone left: the time until this pairing goes is short now.
        if (!pair.devices.length) {
          this.stillWaiting();
          this.ctx.waitUntil(this.wakeBy(pair.unclaimedUntil! + 1000));
        }
      },
      forget: () => {
        for (const ws of this.ctx.getWebSockets()) ws.close(4001, "unlinked");
        return this.forget();
      },
      gone: () => !this.pair,
    };
    const r = await routePair(host, pair, { method: req.method, action: parts[3], token: bearer(req), wait: url.searchParams.get("wait"), json: () => readJson(req) });
    return json(r.status, r.body);
  }

  async webSocketMessage(ws: WebSocket, data: string | ArrayBuffer) {
    const side = this.ctx.getTags(ws)[0] as Side;
    const pair = this.pair;
    if (!pair) return ws.close(4001, "unlinked");
    let back: object | undefined;
    try {
      back = onFrame(this.hub, pair, side, typeof data === "string" ? data : new TextDecoder().decode(data));
    } catch (e) {
      // Not confirmed, so the sender keeps it. Connecting again tells it what is wrong.
      console.log(`error: ${(e as Error).stack ?? e}`);
      return ws.close(1013, troubleFrom(e).reason);
    }
    if (back) ws.send(JSON.stringify(back));
  }

  async webSocketClose(ws: WebSocket, code: number) {
    try {
      ws.close(code === 1005 || code === 1006 ? 1000 : code, "bye");
    } catch {
      // already closed
    }
  }
}
