import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import { WebSocketServer, type WebSocket } from "ws";
import { makeEnvelope, validateEnvelope, type Envelope } from "./envelope.js";
import { Gate, network } from "./gate.js";
import { Hub } from "./hub.js";
import { handleMcpRequest } from "./mcp-node.js";
import { MemoryPusher, type Pusher } from "./push.js";
import { keepWaiting, NEW_PAIRS_PER_MINUTE, removeDevice, sameSecret, Store, TOO_MANY_PAIRS } from "./store.js";

export interface RelayOptions {
  port?: number;
  host?: string;
  /** Public base URL advertised to clients (defaults to http://host:port). */
  publicUrl?: string;
  /** JSON file for persistence; omit for in-memory only. */
  dataFile?: string;
  pusher?: Pusher;
  /** Allow pairs whose bodies are not end-to-end encrypted (local/dev only). */
  allowInsecure?: boolean;
  askWaitMs?: number;
  /** New pairings a minute from one address. Without it, this computer itself has no limit. */
  newPairsPerMinute?: number;
  log?: (m: string) => void;
}

export interface Relay {
  url: string;
  wsUrl: string;
  port: number;
  hub: Hub;
  store: Store;
  server: Server;
  /** Change the advertised URL (e.g. once a tunnel is up). */
  setPublicUrl(url: string): void;
  close(): Promise<void>;
}

const MAX_BODY = 2 * 1024 * 1024;
const LOOPBACK = /^(::1$|(::ffff:)?127\.)/;

export async function startRelay(opts: RelayOptions = {}): Promise<Relay> {
  const log = opts.log ?? ((m: string) => console.log(`[relay] ${m}`));
  const store = new Store(opts.dataFile);
  const hub = new Hub(store, opts.pusher ?? new MemoryPusher(), log);
  const newPairs = new Gate(opts.newPairsPerMinute ?? NEW_PAIRS_PER_MINUTE, 60_000);
  const allowInsecure = opts.allowInsecure ?? false;
  let publicUrl = opts.publicUrl ?? "";

  const server = createServer((req, res) => {
    route(req, res).catch((e) => {
      log(`error: ${(e as Error).stack ?? e}`);
      if (!res.headersSent) send(res, 500, { error: "internal error" });
    });
  });

  async function route(req: IncomingMessage, res: ServerResponse) {
    res.setHeader("access-control-allow-origin", "*");
    res.setHeader("access-control-allow-headers", "authorization, content-type, mcp-session-id, mcp-protocol-version");
    res.setHeader("access-control-expose-headers", "mcp-session-id");
    if (req.method === "OPTIONS") return send(res, 204);
    const url = new URL(req.url ?? "/", "http://x");
    const parts = url.pathname.split("/").filter(Boolean);

    if (req.method === "GET" && (url.pathname === "/" || url.pathname === "/healthz")) {
      return send(res, 200, { ok: true, service: "opencoms-relay", version: "0.1.0" });
    }

    // ---- remote MCP: /mcp/<pair>/<secret>  (or /mcp/<pair> with Bearer <secret>) ----
    if (parts[0] === "mcp" && parts[1]) {
      const pair = store.pairs.get(parts[1]);
      const secret = parts[2] ?? bearer(req);
      if (!pair || !secret || !sameSecret(secret, pair.mcpSecret)) return send(res, 401, { error: "unknown MCP URL" });
      const body = req.method === "POST" ? await readJson(req) : undefined;
      return handleMcpRequest(hub, pair, req, res, body, { askWaitMs: opts.askWaitMs });
    }

    if (parts[0] !== "v0") return send(res, 404, { error: "not found" });

    // POST /v0/pairs  -> bridge creates a pairing
    if (req.method === "POST" && parts.length === 2 && parts[1] === "pairs") {
      const b = (await readJson(req)) as { bridgePub?: string; secure?: boolean };
      const secure = b?.secure !== false;
      if (!secure && !allowInsecure) return send(res, 400, { error: "this relay requires end-to-end encrypted pairs" });
      if (secure && !b?.bridgePub) return send(res, 400, { error: "bridgePub required for secure pairs" });
      const from = req.socket.remoteAddress ?? "";
      if ((opts.newPairsPerMinute !== undefined || !LOOPBACK.test(from)) && !newPairs.allow(network(from))) return send(res, 429, { error: TOO_MANY_PAIRS });
      const p = store.createPair({ secure, bridgePub: b?.bridgePub });
      log(`pair created ${p.id} (${secure ? "e2e" : "plaintext/dev"})`);
      return send(res, 201, {
        pair: p.id,
        bridgeToken: p.bridgeToken,
        code: p.code,
        codeExpiresAt: p.codeExpiresAt,
        mcpUrl: `${publicUrl}/mcp/${p.id}/${p.mcpSecret}`,
        secure,
      });
    }

    if (parts[1] !== "pairs" || !parts[2]) return send(res, 404, { error: "not found" });
    const pairId = parts[2];
    const action = parts[3];

    // POST /v0/pairs/:pair/claim -> phone claims with one-time code (no auth)
    if (req.method === "POST" && action === "claim") {
      const b = (await readJson(req)) as { code?: string; devicePub?: string; deviceName?: string };
      const pair = store.pairs.get(pairId);
      if (pair?.secure && !b?.devicePub) return send(res, 400, { error: "devicePub required for secure pairs" });
      const r = store.claim(pairId, String(b?.code ?? ""), { name: String(b?.deviceName ?? "phone").slice(0, 80), devicePub: b?.devicePub });
      if (r === "bad-pair") return send(res, 404, { error: "unknown pairing" });
      if (r === "bad-code") return send(res, 403, { error: "pairing code is wrong, used, or expired; show a new QR" });
      log(`device "${r.name}" joined ${pairId}`);
      // Tell the bridge (cleartext pair.done from "relay"; contains only the device public key).
      const p = store.pairs.get(pairId)!;
      hub.deliver(p, "bridge", makeEnvelope({ pair: pairId, from: "relay", type: "pair.done", body: { deviceName: r.name, devicePub: r.devicePub ?? null } }));
      return send(res, 200, { deviceToken: r.token, pair: pairId, secure: p.secure, bridgePub: p.bridgePub ?? null });
    }

    const auth = store.auth(bearer(req));
    if (!auth || auth.pair.id !== pairId) return send(res, 401, { error: "bad token" });
    const { pair, side } = auth;

    // POST /v0/pairs/:pair/envelopes
    if (req.method === "POST" && action === "envelopes") {
      const b = await readJson(req);
      const list = (Array.isArray(b) ? b : [b]) as Envelope[];
      const accepted: string[] = [];
      const rejected: { id?: string; error: string }[] = [];
      for (const env of list) {
        const err = validateEnvelope(env) ?? hub.accept(pair, side, env);
        if (err) rejected.push({ id: (env as Envelope)?.id, error: err });
        else accepted.push(env.id);
      }
      const otherOnline = hub.isOnline(pair.id, side === "device" ? "bridge" : "device");
      return send(res, rejected.length && !accepted.length ? 400 : 200, {
        accepted, rejected, [side === "device" ? "bridgeOnline" : "deviceOnline"]: otherOnline,
      });
    }

    // GET /v0/pairs/:pair/envelopes?wait=25  (long poll)
    if (req.method === "GET" && action === "envelopes") {
      const waitS = Math.min(Number(url.searchParams.get("wait") ?? 0) || 0, 55);
      let pending = store.pending(pair.id, side);
      if (!pending.length && waitS > 0) {
        pending = await new Promise<Envelope[]>((resolve) => {
          const deadline = Date.now() + waitS * 1000;
          const iv = setInterval(() => {
            const p = store.pending(pair.id, side);
            if (p.length || Date.now() >= deadline || res.destroyed) {
              clearInterval(iv);
              resolve(p);
            }
          }, 100);
        });
      }
      return send(res, 200, { envelopes: pending, [side === "device" ? "bridgeOnline" : "deviceOnline"]: hub.isOnline(pair.id, side === "device" ? "bridge" : "device") });
    }

    // POST /v0/pairs/:pair/ack {ids}
    if (req.method === "POST" && action === "ack") {
      const b = (await readJson(req)) as { ids?: string[] };
      hub.ack(pair.id, side, Array.isArray(b?.ids) ? b.ids.map(String) : []);
      return send(res, 200, { ok: true });
    }

    // POST /v0/pairs/:pair/push-token {token}
    if (req.method === "POST" && action === "push-token" && side === "device") {
      const b = (await readJson(req)) as { token?: string };
      if (!b?.token) return send(res, 400, { error: "token required" });
      if (!pair.pushTokens.includes(b.token)) pair.pushTokens = [...pair.pushTokens.slice(-4), b.token];
      store.touch();
      return send(res, 200, { ok: true });
    }

    // POST /v0/pairs/:pair/code -> bridge asks for a fresh one-time code (re-show QR)
    if (req.method === "POST" && action === "code" && side === "bridge") {
      const p = store.newCode(pair.id)!;
      return send(res, 200, { code: p.code, codeExpiresAt: p.codeExpiresAt });
    }

    // GET /v0/pairs/:pair -> status
    if (req.method === "GET" && !action) {
      return send(res, 200, {
        pair: pair.id, secure: pair.secure, devices: pair.devices.map((d) => ({ name: d.name, hasKey: !!d.devicePub })),
        bridgeOnline: hub.isOnline(pair.id, "bridge"), deviceOnline: hub.isOnline(pair.id, "device"),
        mcpUrl: side === "bridge" ? `${publicUrl}/mcp/${pair.id}/${pair.mcpSecret}` : undefined,
      });
    }

    // POST /v0/pairs/:pair/leave {pushToken?} -> this phone unlinked itself
    if (req.method === "POST" && action === "leave" && auth.device) {
      const b = (await readJson(req)) as { pushToken?: string } | undefined;
      if (removeDevice(pair, auth.device, b?.pushToken)) {
        store.clear(pair.id, "device");
        hub.drainMcpInbox(pair.id);
      }
      store.touch();
      return send(res, 200, { ok: true });
    }

    // DELETE /v0/pairs/:pair -> unlink (either side) revokes everything
    if (req.method === "DELETE" && !action) {
      store.deletePair(pair.id);
      log(`pair ${pair.id} unlinked`);
      return send(res, 200, { ok: true });
    }

    return send(res, 404, { error: "not found" });
  }

  // ---- WebSocket: /v0/ws?token=...  (Authorization header also accepted) ----
  const wss = new WebSocketServer({ noServer: true, maxPayload: 512 * 1024 });
  server.on("upgrade", (req, socket, head) => {
    const url = new URL(req.url ?? "/", "http://x");
    if (url.pathname !== "/v0/ws") return socket.destroy();
    const auth = store.auth(url.searchParams.get("token") ?? bearer(req));
    if (!auth) {
      socket.write("HTTP/1.1 401 Unauthorized\r\n\r\n");
      return socket.destroy();
    }
    wss.handleUpgrade(req, socket, head, (ws) => onSocket(ws, auth.pair.id, auth.side));
  });

  function onSocket(ws: WebSocket, pairId: string, side: "bridge" | "device") {
    let alive = true;
    ws.on("pong", () => (alive = true));
    const ping = setInterval(() => {
      if (!alive) return ws.terminate();
      alive = false;
      ws.ping();
    }, 25_000);
    ws.on("close", () => clearInterval(ping));
    ws.on("message", (data) => {
      let msg: unknown;
      try {
        msg = JSON.parse(String(data));
      } catch {
        return ws.send(JSON.stringify({ ctl: "error", error: "invalid JSON" }));
      }
      const pair = store.pairs.get(pairId);
      if (!pair) return ws.close(4001, "unlinked");
      const m = msg as { ctl?: string; ids?: string[] };
      if (m.ctl === "ack") return hub.ack(pairId, side, Array.isArray(m.ids) ? m.ids.map(String) : []);
      if (m.ctl === "ping") return ws.send(JSON.stringify({ ctl: "pong", otherOnline: hub.isOnline(pairId, side === "device" ? "bridge" : "device") }));
      const err = validateEnvelope(msg) ?? hub.accept(pair, side, msg as Envelope);
      ws.send(JSON.stringify(err ? { ctl: "nack", id: (msg as Envelope)?.id, error: err } : { ctl: "accepted", id: (msg as Envelope).id }));
    });
    hub.attach(pairId, side, ws);
    if (side === "bridge" && keepWaiting(store.pairs.get(pairId)!)) store.touch();
  }

  const dropAbandoned = () => store.dropAbandoned((id) => hub.isOnline(id, "bridge")).forEach((id) => log(`pair ${id} never got a phone, removed`));
  const cleaning = setInterval(dropAbandoned, 60 * 60_000);
  cleaning.unref();

  await new Promise<void>((resolve, reject) => {
    server.once("error", reject);
    server.listen(opts.port ?? 8787, opts.host ?? "0.0.0.0", () => {
      server.off("error", reject);
      resolve();
    });
  });
  const port = (server.address() as AddressInfo).port;
  if (!publicUrl) publicUrl = `http://${opts.host && opts.host !== "0.0.0.0" ? opts.host : "127.0.0.1"}:${port}`;
  publicUrl = publicUrl.replace(/\/$/, "");

  return {
    get url() {
      return publicUrl;
    },
    get wsUrl() {
      return publicUrl.replace(/^http/, "ws") + "/v0/ws";
    },
    setPublicUrl(u: string) {
      publicUrl = u.replace(/\/$/, "");
    },
    port,
    hub,
    store,
    server,
    async close() {
      clearInterval(cleaning);
      hub.closeAll();
      wss.close();
      await new Promise<void>((r) => server.close(() => r()));
      store.close();
    },
  };
}

function bearer(req: IncomingMessage): string | undefined {
  const h = req.headers.authorization;
  return h?.startsWith("Bearer ") ? h.slice(7).trim() : undefined;
}

function send(res: ServerResponse, status: number, body?: unknown) {
  res.writeHead(status, body === undefined ? {} : { "content-type": "application/json" });
  res.end(body === undefined ? undefined : JSON.stringify(body));
}

async function readJson(req: IncomingMessage): Promise<unknown> {
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const c of req) {
    size += (c as Buffer).length;
    if (size > MAX_BODY) throw new Error("request body too large");
    chunks.push(c as Buffer);
  }
  if (!chunks.length) return undefined;
  try {
    return JSON.parse(Buffer.concat(chunks).toString("utf8"));
  } catch {
    return undefined;
  }
}
