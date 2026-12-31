/**
 * Signing in for agents that connect through the plain address /mcp/<pair>, with no key in it.
 * OAuth 2.1 as MCP asks for it: the agent registers itself, the person's browser shows a number, and only
 * the phone can allow it, with that number. Name and site of an agent prove nothing: whoever opened the page
 * gets the code, and anyone who knows the pairing can open one and say it is Claude. Each agent gets its own tokens, so one can be removed without the others.
 * Everything belongs to one pairing and is kept in its record. Tokens are kept as hashes only.
 */
import { hmac } from "@noble/hashes/hmac.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { b64u, randomToken } from "./crypto.js";
import { network } from "./gate.js";
import { sameSecret, type PairRecord } from "./store.js";

/** An agent that asked to connect and waits for the phone. */
export interface ConnectRequest {
  id: string;
  /** only the page in the person's browser knows it */
  poll: string;
  name: string;
  host: string;
  /** On the page only. The person types it on the phone, so nobody can allow somebody else's request by mistake. */
  number: string;
  /** wrong numbers so far */
  wrong?: number;
  /** which network it came from, unreadable */
  from: string;
  client: string;
  redirect: string;
  challenge: string;
  state?: string;
  expiresAt: number;
  /** the phone's answer; `code` is what the agent swaps for its tokens */
  answer?: "allowed" | "denied";
  code?: string;
}

/** An agent the person allowed. */
export interface Connection {
  id: string;
  name: string;
  host: string;
  client: string;
  createdAt: number;
  lastAt: number;
  access: { hash: string; until: number }[];
  refresh: string;
  /** Still good until the tokens that replaced it are used: the answer with those may have got lost. */
  before?: string;
  /** The one before that. Whoever still has it isn't alone with this connection, so it ends. */
  spent?: string;
}

export interface Connect {
  requests: ConnectRequest[];
  list: Connection[];
  /** requests of the last hour, and when the person refused one */
  asked?: { at: number; from: string }[];
  refused?: number[];
}

export interface OAuthRequest {
  method: string;
  what: OAuthPath;
  query: URLSearchParams;
  /** the address it came from */
  ip: string;
  text(): Promise<string>;
}
export interface OAuthAnswer { status: number; headers?: Record<string, string>; body?: unknown; html?: string }

type OAuthPath = "resource" | "server" | "authorize" | "wait" | "register" | "token";

export const REQUEST_TTL_MS = 10 * 60_000;
const CODE_TTL_MS = 5 * 60_000;
const ACCESS_TTL_S = 60 * 60;
/** An agent that wasn't here for this long has to ask again. */
export const UNUSED_CONNECTION_MS = 90 * 24 * 60 * 60_000;
/** Anyone who knows the pairing can ask. So few wait at once, few come in an hour, and after a few refusals none. */
const MAX_WAITING = 4;
const MAX_WAITING_PER_NETWORK = 2;
export const ASKS_PER_HOUR = 15;
export const ASKS_PER_HOUR_PER_NETWORK = 5;
export const REFUSALS_PER_HOUR = 3;
const MAX_WRONG = 3;
/** It is kept with the request, and anyone who knows the pairing can make one. */
const MAX_STATE = 4000;
export const MAX_CONNECTIONS = 20;
const HOUR = 60 * 60_000;
const NO_STORE = { "cache-control": "no-store" };

/** Which pairing and what of it a path means, or null when it isn't about signing in. */
export function oauthPath(pathname: string): { pair: string; what: OAuthPath } | null {
  const p = pathname.split("/").filter(Boolean);
  if (p[0] === ".well-known" && p.length === 4) {
    if (p[1] === "oauth-protected-resource" && p[2] === "mcp") return { pair: p[3]!, what: "resource" };
    if ((p[1] === "oauth-authorization-server" || p[1] === "openid-configuration") && p[2] === "oauth") return { pair: p[3]!, what: "server" };
  }
  if (p[0] !== "oauth" || !p[1]) return null;
  if (p.length === 4 && p[2] === ".well-known" && p[3] === "openid-configuration") return { pair: p[1], what: "server" };
  if (p.length === 3 && ["authorize", "wait", "register", "token"].includes(p[2]!)) return { pair: p[1], what: p[2] as OAuthPath };
  return null;
}

export const plainMcpUrl = (origin: string, pair: PairRecord) => `${origin}/mcp/${pair.id}`;

/** With this a client finds out by itself how to sign in. */
export const signInHeader = (origin: string, pair: PairRecord) =>
  ({ "www-authenticate": `Bearer resource_metadata="${origin}/.well-known/oauth-protected-resource/mcp/${pair.id}"` });

const hash = (s: string) => b64u.enc(sha256(new TextEncoder().encode(s)));
const connect = (pair: PairRecord): Connect => (pair.connect ??= { requests: [], list: [] });
const open = (pair: PairRecord, now = Date.now()) => (pair.connect?.requests ?? []).filter((r) => r.expiresAt > now);

/** Drop what is only kept to count requests, once it no longer counts. True when some is left. */
export function tidyConnect(pair: PairRecord, now = Date.now()): boolean {
  const c = pair.connect;
  if (!c) return false;
  c.requests = open(pair, now);
  c.asked = (c.asked ?? []).filter((a) => now - a.at < HOUR);
  c.refused = (c.refused ?? []).filter((t) => now - t < HOUR);
  c.list = c.list.filter((x) => now - x.lastAt < UNUSED_CONNECTION_MS);
  return c.requests.length + c.asked.length + c.refused.length > 0;
}

/** May this token use the pairing's tools? [save] is called when the record changed. */
export function mayUseTools(pair: PairRecord, token: string | undefined, save: () => void, now = Date.now()): boolean {
  if (!token || !pair.connect) return false;
  const h = hash(token);
  for (const c of pair.connect.list) {
    const i = c.access.findIndex((a) => sameSecret(a.hash, h));
    if (i < 0) continue;
    if (c.access[i]!.until <= now) return false;
    const got = c.before && i === c.access.length - 1;
    if (got) {
      c.spent = c.before;
      c.before = undefined;
    }
    if (got || now - c.lastAt > HOUR) {
      c.lastAt = now;
      save();
    }
    return true;
  }
  return false;
}

/** What the phone shows: who waits, and who was allowed. */
export function connections(pair: PairRecord, url: string) {
  return {
    url,
    requests: open(pair).filter((r) => !r.answer).map(({ id, name, host, expiresAt }) => ({ id, name, host, expiresAt })),
    connections: (pair.connect?.list ?? []).map(({ id, name, host, createdAt, lastAt }) => ({ id, name, host, createdAt, lastAt })),
  };
}

/** The phone allows a request with the number from the browser, refuses it, or removes an agent. */
export function answerConnection(pair: PairRecord, b: { id?: unknown; allow?: unknown; number?: unknown; remove?: unknown } | undefined, now = Date.now()): "done" | "gone" | "wrong number" {
  const c = pair.connect;
  if (!c || typeof b?.id !== "string") return "gone";
  if (b.remove === true) {
    const left = c.list.filter((x) => x.id !== b.id);
    const found = left.length !== c.list.length;
    c.list = left;
    return found ? "done" : "gone";
  }
  const r = open(pair, now).find((x) => x.id === b.id && !x.answer);
  if (!r || typeof b.allow !== "boolean") return "gone";
  const right = b.allow && typeof b.number === "string" && sameSecret(r.number, b.number);
  if (b.allow && !right) {
    r.wrong = (r.wrong ?? 0) + 1;
    if (r.wrong < MAX_WRONG) return "wrong number";
  }
  r.answer = right ? "allowed" : "denied";
  if (right) r.code = randomToken();
  else c.refused = [...(c.refused ?? []).filter((t) => now - t < HOUR), now];
  r.expiresAt = now + CODE_TTL_MS;
  return b.allow && !right ? "wrong number" : "done";
}

/** [ask]: tell the phone. `first`: nobody else is waiting for it. */
export async function routeOAuth(origin: string, pair: PairRecord, req: OAuthRequest, save: () => void, ask: (first: boolean) => void): Promise<OAuthAnswer> {
  const issuer = `${origin}/oauth/${pair.id}`;
  const url = plainMcpUrl(origin, pair);
  const wants = req.what === "register" || req.what === "token" ? "POST" : "GET";
  if (req.method !== wants) return { status: 405, headers: { allow: wants }, body: { error: "method not allowed" } };
  switch (req.what) {
    case "resource":
      return { status: 200, body: { resource: url, authorization_servers: [issuer], bearer_methods_supported: ["header"], resource_name: "OpenComs" } };
    case "server":
      return {
        status: 200,
        body: {
          issuer,
          authorization_endpoint: `${issuer}/authorize`,
          token_endpoint: `${issuer}/token`,
          registration_endpoint: `${issuer}/register`,
          response_types_supported: ["code"],
          response_modes_supported: ["query"],
          grant_types_supported: ["authorization_code", "refresh_token"],
          code_challenge_methods_supported: ["S256"],
          token_endpoint_auth_methods_supported: ["none"],
          authorization_response_iss_parameter_supported: true,
        },
      };
    case "register":
      return register(pair, await req.text());
    case "authorize":
      return authorize(pair, req.query, req.ip, url, issuer, save, ask);
    case "wait": {
      const r = open(pair).find((x) => sameSecret(x.poll, req.query.get("r")));
      if (!r) return { status: 200, headers: NO_STORE, body: { state: "gone" } };
      if (!r.answer) return { status: 200, headers: NO_STORE, body: { state: "waiting" } };
      return { status: 200, headers: NO_STORE, body: { state: r.answer, to: back(r.redirect, issuer, r.state, r.code ? { code: r.code } : { error: "access_denied" }) } };
    }
    case "token":
      return token(pair, new URLSearchParams(await req.text()), url, save);
  }
}

const bad = (error: string, error_description: string): OAuthAnswer => ({ status: 400, headers: NO_STORE, body: { error, error_description } });

// ---------------------------------------------------------------- who asks

interface Client { n: string; r: string[] }

/** The id holds what the agent said about itself, signed. So nothing is kept for one that never comes back. */
const sign = (pair: PairRecord, body: string, what = "client") => b64u.enc(hmac(sha256, new TextEncoder().encode(pair.bridgeToken), new TextEncoder().encode(`oauth ${what}|${body}`)));

function clientOf(pair: PairRecord, id: string | null): Client | null {
  const [body, mac] = (id ?? "").split(".");
  if (!body || !sameSecret(sign(pair, body), mac)) return null;
  return JSON.parse(new TextDecoder().decode(b64u.dec(body))) as Client;
}

function parseUrl(s: unknown): URL | null {
  try {
    return typeof s === "string" && s.length <= 500 ? new URL(s) : null;
  } catch {
    return null;
  }
}
const isLoopback = (u: URL) => u.protocol === "http:" && ["localhost", "127.0.0.1", "[::1]"].includes(u.hostname);
const mayReturnTo = (u: URL | null): u is URL => !!u && !u.hash && !u.username && !u.password && (u.protocol === "https:" || isLoopback(u));

/** A program on the person's computer takes whichever port is free (RFC 8252). */
function sameRedirect(a: string, b: string): boolean {
  if (a === b) return true;
  const [x, y] = [parseUrl(a), parseUrl(b)];
  if (!x || !y || !isLoopback(x) || !isLoopback(y)) return false;
  x.port = y.port = "";
  return x.href === y.href;
}

function register(pair: PairRecord, text: string): OAuthAnswer {
  let b: { client_name?: unknown; redirect_uris?: unknown } | null;
  try {
    b = JSON.parse(text) as typeof b;
  } catch {
    b = null;
  }
  const uris = Array.isArray(b?.redirect_uris) ? b.redirect_uris : [];
  if (!uris.length || uris.length > 5 || !uris.every((u) => mayReturnTo(parseUrl(u)))) return bad("invalid_redirect_uri", "one to five https or loopback redirect_uris are required");
  // It is shown to the person, so nothing that turns the text around or adds lines.
  const name = (typeof b?.client_name === "string" ? b.client_name : "").replace(/[\p{C}\p{Z}]+/gu, " ").trim().slice(0, 40) || "An agent";
  const body = b64u.enc(new TextEncoder().encode(JSON.stringify({ n: name, r: uris } satisfies Client)));
  return {
    status: 201, headers: NO_STORE,
    body: {
      client_id: `${body}.${sign(pair, body)}`, client_name: name, redirect_uris: uris,
      grant_types: ["authorization_code", "refresh_token"], response_types: ["code"], token_endpoint_auth_method: "none",
    },
  };
}

// ---------------------------------------------------------------- the page in the browser

function back(redirect: string, issuer: string, state: string | undefined, add: Record<string, string>): string {
  const u = new URL(redirect);
  for (const [k, v] of Object.entries({ ...add, ...(state ? { state } : {}), iss: issuer })) u.searchParams.set(k, v);
  return u.href;
}

function authorize(pair: PairRecord, q: URLSearchParams, ip: string, url: string, issuer: string, save: () => void, ask: (first: boolean) => void): OAuthAnswer {
  const client = clientOf(pair, q.get("client_id"));
  const redirect = q.get("redirect_uri") ?? (client?.r.length === 1 ? client.r[0]! : "");
  // Never send the person on to an address the agent didn't register.
  if (!client?.r.some((r) => sameRedirect(r, redirect))) return page(400, "This link doesn't work", "Go back and connect again.");
  const state = q.get("state") || undefined;
  if (state && state.length > MAX_STATE) return page(400, "This link doesn't work", "Go back and connect again.");
  const no = (error: string): OAuthAnswer => ({ status: 302, headers: { ...NO_STORE, location: back(redirect, issuer, state, { error }) } });
  if (q.get("response_type") !== "code") return no("unsupported_response_type");
  const challenge = q.get("code_challenge") ?? "";
  if (q.get("code_challenge_method") !== "S256" || !/^[A-Za-z0-9_-]{43}$/.test(challenge)) return no("invalid_request");
  const resource = q.get("resource");
  if (resource && resource.replace(/\/$/, "") !== url) return no("invalid_target");
  if (!pair.devices.length) return page(409, "No phone yet", "Connect your phone to OpenComs first, then try again.");
  const now = Date.now();
  const c = connect(pair);
  const from = sign(pair, network(ip), "network");
  const id = hash(q.get("client_id")!);
  const others = open(pair, now);
  // The same agent from the same place again: the person loaded the page anew, so only the new number counts.
  const waiting = others.filter((x) => !x.answer && !(x.client === id && x.from === from));
  const asked = (c.asked ?? []).filter((a) => now - a.at < HOUR);
  const here = <T extends { from: string }>(l: T[]) => l.filter((x) => x.from === from).length;
  // A new one never pushes out one that waits.
  if (waiting.length >= MAX_WAITING || here(waiting) >= MAX_WAITING_PER_NETWORK) return page(429, "Others are waiting", "Open OpenComs on your phone and answer those first. Then connect again.");
  if (asked.length >= ASKS_PER_HOUR || here(asked) >= ASKS_PER_HOUR_PER_NETWORK || (c.refused ?? []).filter((t) => now - t < HOUR).length >= REFUSALS_PER_HOUR) {
    return page(429, "Too many tries", "Wait an hour, then connect again.");
  }
  const u = new URL(redirect);
  const r: ConnectRequest = {
    id: randomToken(9), poll: randomToken(), name: client.n, host: isLoopback(u) ? "a program on your computer" : u.host,
    number: String(1000 + (crypto.getRandomValues(new Uint32Array(1))[0]! % 9000)),
    from, client: id, redirect, challenge, state, expiresAt: now + REQUEST_TTL_MS,
  };
  c.requests = [...others.filter((x) => x.answer), ...waiting, r];
  c.asked = [...asked, { at: now, from }];
  save();
  ask(!others.some((x) => !x.answer));
  return page(200, r.number, "Open OpenComs on your phone and type this number.", r.poll);
}

const plain = (s: string) => s.replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);

/** One big line, one small line. [poll]: wait for the phone's answer, then go on by itself. */
function page(status: number, big: string, small: string, poll?: string): OAuthAnswer {
  const nonce = randomToken(12);
  const script = poll === undefined ? "" : `<a id="open" href="opencoms://open?connect=1" hidden>Open OpenComs</a>
<script nonce="${nonce}">
if (/Android/.test(navigator.userAgent)) document.getElementById("open").hidden = false;
const say = (a, b) => { document.getElementById("big").textContent = a; document.getElementById("small").textContent = b; document.getElementById("open").hidden = true; };
async function look() {
  let s = { state: "waiting" };
  try { s = await (await fetch("wait?r=${poll}")).json(); } catch {}
  if (s.to) { say(s.state === "allowed" ? "Allowed" : "Not allowed", "Going back\u2026"); location.replace(s.to); }
  else if (s.state === "gone") say("That took too long", "Go back and connect again.");
  else setTimeout(look, 2000);
}
look();
</script>`;
  return {
    status,
    headers: {
      ...NO_STORE, "referrer-policy": "no-referrer", "x-content-type-options": "nosniff", "x-frame-options": "DENY",
      "content-security-policy": `default-src 'none'; style-src 'nonce-${nonce}'; script-src 'nonce-${nonce}'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'`,
    },
    html: `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>OpenComs</title>
<style nonce="${nonce}">body{margin:0;min-height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:20px;padding:24px;box-sizing:border-box;background:#101114;color:#f3f3f1;font:18px/1.45 system-ui,sans-serif;text-align:center}h1{margin:0;font-size:56px;line-height:1.1;letter-spacing:.04em}p{margin:0;max-width:22em}a{margin-top:12px;padding:15px 28px;border-radius:99px;background:#f3f3f1;color:#101114;text-decoration:none;font-weight:600}a[hidden]{display:none}</style></head>
<body><h1 id="big">${plain(big)}</h1><p id="small">${plain(small)}</p>${script}</body></html>`,
  };
}

// ---------------------------------------------------------------- tokens

function token(pair: PairRecord, f: URLSearchParams, url: string, save: () => void): OAuthAnswer {
  const now = Date.now();
  const id = f.get("client_id");
  const resource = f.get("resource");
  if (!clientOf(pair, id)) return { ...bad("invalid_client", "register first"), status: 401 };
  if (resource && resource.replace(/\/$/, "") !== url) return bad("invalid_target", "this server only speaks for its own address");
  const client = hash(id!);
  const c = connect(pair);

  if (f.get("grant_type") === "authorization_code") {
    const r = open(pair, now).find((x) => sameSecret(x.code, f.get("code")));
    if (!r) return bad("invalid_grant", "the code is wrong, used or expired");
    // One try, right or wrong.
    c.requests = c.requests.filter((x) => x !== r);
    save();
    const redirect = f.get("redirect_uri");
    if (r.client !== client || (redirect !== null && redirect !== r.redirect) || !sameSecret(hash(f.get("code_verifier") ?? ""), r.challenge)) {
      return bad("invalid_grant", "the code belongs to another request");
    }
    const made: Connection = { id: randomToken(9), name: r.name, host: r.host, client, createdAt: now, lastAt: now, access: [], refresh: "" };
    // Full: the one that wasn't used for the longest time makes room.
    c.list = [...c.list.filter((x) => now - x.lastAt < UNUSED_CONNECTION_MS).sort((a, b) => a.lastAt - b.lastAt).slice(-(MAX_CONNECTIONS - 1)), made];
    return issue(made, now, save);
  }

  if (f.get("grant_type") === "refresh_token") {
    const h = hash(f.get("refresh_token") ?? "");
    // Used after it was replaced: somebody has a copy. Nobody can tell who, so both have to ask again (RFC 9700, 4.14).
    const copied = c.list.find((x) => x.client === client && sameSecret(x.spent, h));
    if (copied) {
      c.list = c.list.filter((x) => x !== copied);
      save();
    }
    const con = c.list.find((x) => x.client === client && now - x.lastAt < UNUSED_CONNECTION_MS && (sameSecret(x.refresh, h) || sameSecret(x.before, h)));
    if (!con) return bad("invalid_grant", "connect again");
    con.before = h;
    con.lastAt = now;
    return issue(con, now, save);
  }
  return bad("unsupported_grant_type", "authorization_code or refresh_token");
}

function issue(c: Connection, now: number, save: () => void): OAuthAnswer {
  const access = randomToken();
  const refresh = randomToken();
  c.access = [...c.access.filter((a) => a.until > now).slice(-2), { hash: hash(access), until: now + ACCESS_TTL_S * 1000 }];
  c.refresh = hash(refresh);
  save();
  return { status: 200, headers: NO_STORE, body: { access_token: access, token_type: "Bearer", expires_in: ACCESS_TTL_S, refresh_token: refresh } };
}
