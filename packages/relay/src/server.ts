import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import { WebSocketServer, type WebSocket } from "ws";
import { Gate, network } from "./gate.js";
import { Hub } from "./hub.js";
import { handleMcpRequest } from "./mcp-node.js";
import { mayUseTools, oauthPath, plainMcpUrl, routeOAuth, signInHeader, tidyConnect } from "./oauth.js";
import { MemoryPusher, type Pusher } from "./push.js";
import { newPairAnswer, newPairOptions, onFrame, routePair, type PairHost } from "./routes.js";
import { keepWaiting, NEW_PAIRS_PER_MINUTE, sameSecret, Store, TOO_MANY_PAIRS, type PairRecord } from "./store.js";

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
  const mcpUrl = (p: PairRecord) => `${publicUrl}/mcp/${p.id}/${p.mcpSecret}`;

  const server = createServer((req, res) => {
    route(req, res).catch((e) => {
      log(`error: ${(e as Error).stack ?? e}`);
      if (!res.headersSent) send(res, 500, { error: "internal error" });
    });
  });

  async function route(req: IncomingMessage, res: ServerResponse) {
    res.setHeader("access-control-allow-origin", "*");
    res.setHeader("access-control-allow-headers", "authorization, content-type, mcp-session-id, mcp-protocol-version");
    res.setHeader("access-control-expose-headers", "mcp-session-id, www-authenticate");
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
      if (!pair || !(sameSecret(secret, pair.mcpSecret) || (!parts[2] && mayUseTools(pair, secret, () => store.touch())))) {
        return send(res, 401, { error: "unknown MCP URL" }, pair && !parts[2] ? signInHeader(publicUrl, pair) : {});
      }
      const body = req.method === "POST" ? await readJson(req) : undefined;
      return handleMcpRequest(hub, pair, req, res, body, { askWaitMs: opts.askWaitMs });
    }

    // ---- signing in for the address without a key ----
    const signIn = oauthPath(url.pathname);
    if (signIn) {
      const pair = store.pairs.get(signIn.pair);
      if (!pair) return send(res, 404, { error: "unknown pairing" });
      const a = await routeOAuth(publicUrl, pair, { method: req.method ?? "GET", what: signIn.what, query: url.searchParams, ip: req.socket.remoteAddress ?? "", text: () => readText(req) }, () => store.touch(), (first) => hub.askPhone(pair, first));
      if (a.html === undefined) return send(res, a.status, a.body, a.headers);
      res.writeHead(a.status, { ...a.headers, "content-type": "text/html; charset=utf-8" });
      return void res.end(a.html);
    }

    if (parts[0] !== "v0") return send(res, 404, { error: "not found" });

    // POST /v0/pairs  -> bridge creates a pairing
    if (req.method === "POST" && parts.length === 2 && parts[1] === "pairs") {
      const want = newPairOptions(await readJson(req), allowInsecure);
      if ("status" in want) return send(res, want.status, want.body);
      const from = req.socket.remoteAddress ?? "";
      if ((opts.newPairsPerMinute !== undefined || !LOOPBACK.test(from)) && !newPairs.allow(network(from))) return send(res, 429, { error: TOO_MANY_PAIRS });
      const p = store.createPair(want);
      log(`pair created ${p.id} (${p.secure ? "e2e" : "plaintext/dev"})`);
      const made = newPairAnswer(p, mcpUrl(p));
      return send(res, made.status, made.body);
    }

    if (parts[1] !== "pairs" || !parts[2]) return send(res, 404, { error: "not found" });
    const pair = store.pairs.get(parts[2]);
    const action = parts[3];
    if (!pair) return action === "claim" ? send(res, 404, { error: "unknown pairing" }) : send(res, 401, { error: "bad token" });
    const host: PairHost = {
      hub, mcpUrl, log,
      plainMcpUrl: (p) => plainMcpUrl(publicUrl, p),
      save: () => store.touch(),
      forget: () => store.deletePair(pair.id),
      gone: () => res.destroyed || !store.pairs.has(pair.id),
    };
    const r = await routePair(host, pair, { method: req.method ?? "GET", action, token: bearer(req), wait: url.searchParams.get("wait"), json: () => readJson(req) });
    return send(res, r.status, r.body);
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
      const pair = store.pairs.get(pairId);
      if (!pair) return ws.close(4001, "unlinked");
      const back = onFrame(hub, pair, side, String(data));
      if (back) ws.send(JSON.stringify(back));
    });
    hub.attach(pairId, side, ws);
    if (keepWaiting(store.pairs.get(pairId)!)) store.touch();
  }

  const dropAbandoned = () => store.dropAbandoned((id) => hub.isOnline(id, "bridge") || hub.isOnline(id, "device")).forEach((id) => log(`nobody came back to pair ${id}, removed`));
  const cleaning = setInterval(() => {
    dropAbandoned();
    for (const p of store.pairs.values()) tidyConnect(p);
    store.touch();
  }, 60 * 60_000);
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

function send(res: ServerResponse, status: number, body?: unknown, headers: Record<string, string> = {}) {
  res.writeHead(status, body === undefined ? headers : { ...headers, "content-type": "application/json" });
  res.end(body === undefined ? undefined : JSON.stringify(body));
}

async function readText(req: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const c of req) {
    size += (c as Buffer).length;
    if (size > MAX_BODY) throw new Error("request body too large");
    chunks.push(c as Buffer);
  }
  return Buffer.concat(chunks).toString("utf8");
}

async function readJson(req: IncomingMessage): Promise<unknown> {
  const text = await readText(req);
  if (!text) return undefined;
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
}
