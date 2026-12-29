import { createHash, randomBytes, randomUUID } from "node:crypto";
import { createServer, type Server } from "node:http";
import { existsSync, readFileSync, mkdirSync } from "node:fs";
import { join } from "node:path";
import { spawn } from "node:child_process";
import { configDir, writeWhole } from "../config.js";

/**
 * "Sign in with ChatGPT" with plan usage, the flow OpenAI documents for
 * open-source, locally run apps (developers.openai.com/siwc/token-sharing-open-source).
 * The person signs in on OpenAI's own page in their browser; we never see
 * their password. Requests then count against their ChatGPT Plus/Pro plan.
 */
export const AUTH_BASE = "https://auth.openai.com/api/accounts";
export const RESOURCE = "https://api.openai.com/v1";
const SCOPES = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct";
const CALLBACK_PATH = "/auth/callback";
const AGENT_NAME = "OpenComs";

export interface ChatGptCreds {
  client_id: string;
  ext_agent_host_id: string;
  id_token?: string;
  access_token: string;
  refresh_token: string;
  expires_at: number;
  scopes: string;
  sub?: string;
  email?: string;
  saved_at: number;
}

interface Store {
  /** stable, opaque, one per computer (never an email or user id) */
  host_id?: string;
  creds?: ChatGptCreds;
}

const storePath = () => join(configDir(), "chatgpt.json");

export function loadStore(): Store {
  const p = storePath();
  if (!existsSync(p)) return {};
  try {
    return JSON.parse(readFileSync(p, "utf8")) as Store;
  } catch {
    return {};
  }
}

function saveStore(s: Store) {
  mkdirSync(configDir(), { recursive: true, mode: 0o700 });
  writeWhole(storePath(), JSON.stringify(s, null, 2));
}

export function hostId(): string {
  const s = loadStore();
  if (!s.host_id) {
    s.host_id = `urn:uuid:${randomUUID()}`;
    saveStore(s);
  }
  return s.host_id;
}

export function pkce() {
  const verifier = randomBytes(32).toString("base64url");
  const challenge = createHash("sha256").update(verifier).digest("base64url");
  return { verifier, challenge };
}

export function decodeJwt(t: string): Record<string, any> {
  const part = t.split(".")[1];
  if (!part) throw new Error("bad id_token");
  return JSON.parse(Buffer.from(part, "base64url").toString("utf8"));
}

export function buildAuthorizeUrl(o: { clientId?: string; hostId: string; redirectUri: string; state: string; nonce: string; challenge: string; idTokenHint?: string }) {
  const q = new URLSearchParams({
    client_id: o.clientId ?? "dynamic_agent_client",
    ext_agent_host_id: o.hostId,
    response_type: "code",
    redirect_uri: o.redirectUri,
    scope: SCOPES,
    resource: RESOURCE,
    state: o.state,
    nonce: o.nonce,
    code_challenge_method: "S256",
    code_challenge: o.challenge,
  });
  if (!o.clientId) q.set("agent_name_hint", AGENT_NAME);
  if (o.idTokenHint) q.set("id_token_hint", o.idTokenHint);
  return `${AUTH_BASE}/authorize?${q}`;
}

export function openBrowser(url: string) {
  try {
    const [cmd, args] =
      process.platform === "win32" ? ["cmd", ["/c", "start", '""', url.replace(/&/g, "^&")]] : process.platform === "darwin" ? ["open", [url]] : ["xdg-open", [url]];
    spawn(cmd as string, args as string[], { stdio: "ignore", detached: true, windowsVerbatimArguments: process.platform === "win32" }).on("error", () => {}).unref();
  } catch {}
}

function tokenRequest(form: Record<string, string>, fetchImpl: typeof fetch = fetch) {
  return fetchImpl(`${AUTH_BASE}/oauth/token`, {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded", accept: "application/json" },
    body: new URLSearchParams(form).toString(),
  });
}

/** What the browser shows once the person is done there. */
export const PAGE = (title: string, body: string) =>
  `<!doctype html><meta charset=utf-8><title>${title}</title><body style="font-family:system-ui;background:#0b0f14;color:#e6edf3;display:grid;place-items:center;height:100vh;margin:0"><div style="text-align:center;max-width:28rem"><h1>${title}</h1><p>${body}</p></div>`;

/**
 * Run the browser sign-in. Resolves once the plan-usage grant is saved.
 * `log` gets the URL to print in case the browser didn't open.
 */
export async function signInWithChatGpt(o: { log?: (m: string) => void; open?: boolean; timeoutMs?: number; port?: number; signal?: AbortSignal } = {}): Promise<ChatGptCreds> {
  const log = o.log ?? console.log;
  const store = loadStore();
  const host = hostId();
  const prev = store.creds;
  const { verifier, challenge } = pkce();
  const state = randomBytes(16).toString("base64url");
  const nonce = randomBytes(16).toString("base64url");

  // Start the loopback listener before opening the browser (127.0.0.1, never "localhost").
  let server: Server | undefined;
  const result = await new Promise<{ code: string; clientId: string; redirectUri: string; scope: string }>((resolve, reject) => {
    let redirectUri = "";
    server = createServer((req, res) => {
      const u = new URL(req.url ?? "/", "http://127.0.0.1");
      if (u.pathname !== CALLBACK_PATH) {
        res.writeHead(404).end();
        return;
      }
      const p = u.searchParams;
      if (p.get("state") !== state) {
        res.writeHead(400, { "content-type": "text/html" }).end(PAGE("Sign-in failed", "The sign-in link didn't match. Run the command again."));
        return;
      }
      if (p.get("error")) {
        res.writeHead(200, { "content-type": "text/html" }).end(PAGE("Not linked", "You chose not to link ChatGPT. You can close this tab."));
        reject(new Error(p.get("error") === "access_denied" ? "Sign-in was cancelled." : `Sign-in failed: ${p.get("error_description") ?? p.get("error")}`));
        return;
      }
      const code = p.get("code");
      const clientId = p.get("client_id") ?? prev?.client_id;
      if (!code || !clientId) {
        res.writeHead(400, { "content-type": "text/html" }).end(PAGE("Sign-in failed", "OpenAI didn't send a sign-in code. Run the command again."));
        reject(new Error("No code in callback"));
        return;
      }
      if (prev?.client_id && p.get("client_id") && p.get("client_id") !== prev.client_id) {
        res.writeHead(400, { "content-type": "text/html" }).end(PAGE("Sign-in failed", "Unexpected app registration. Run the command again."));
        reject(new Error("Callback client_id changed"));
        return;
      }
      res.writeHead(200, { "content-type": "text/html" }).end(PAGE("ChatGPT linked ✓", "OpenComs can now use your ChatGPT plan. You can close this tab."));
      resolve({ code, clientId, redirectUri, scope: p.get("scope") ?? "" });
    });
    server.on("error", reject);
    server.listen(o.port ?? 0, "127.0.0.1", () => {
      const addr = server!.address();
      const port = typeof addr === "object" && addr ? addr.port : 0;
      redirectUri = `http://127.0.0.1:${port}${CALLBACK_PATH}`;
      const url = buildAuthorizeUrl({ clientId: prev?.client_id, hostId: host, redirectUri, state, nonce, challenge, idTokenHint: prev?.id_token });
      if (o.open !== false) openBrowser(url);
      log(`Opening your browser to sign in to ChatGPT. If it didn't open, paste this link into your browser:\n\n${url}\n`);
    });
    o.signal?.addEventListener("abort", () => reject(new Error("Sign-in was cancelled.")));
    setTimeout(() => reject(new Error("Timed out waiting for sign-in (10 minutes).")), o.timeoutMs ?? 600_000).unref();
  }).finally(() => server?.close());

  const res = await tokenRequest({ grant_type: "authorization_code", client_id: result.clientId, code: result.code, code_verifier: verifier, redirect_uri: result.redirectUri, resource: RESOURCE });
  const j = (await res.json().catch(() => ({}))) as Record<string, any>;
  if (!res.ok) throw new Error(`OpenAI refused the sign-in (${res.status}): ${j.error_description ?? j.error ?? "unknown error"}`);
  const scopes: string = j.scope ?? result.scope;
  if (!scopes.split(/\s+/).includes("chatgpt.tokens.use.direct")) {
    throw new Error("Signed in, but plan usage wasn't granted. Run the command again and allow OpenComs to use your ChatGPT plan (needs Plus or Pro).");
  }
  // The ID token came straight from OpenAI's token endpoint over TLS, so per
  // OIDC Core 3.1.3.7 we check its claims rather than fetching JWKS.
  let sub: string | undefined;
  let email: string | undefined;
  if (j.id_token) {
    const c = decodeJwt(j.id_token);
    if (c.nonce && c.nonce !== nonce) throw new Error("Sign-in check failed (nonce mismatch). Run the command again.");
    if (c.aud && ![c.aud].flat().includes(result.clientId)) throw new Error("Sign-in check failed (wrong audience).");
    if (c.exp && c.exp * 1000 < Date.now() - 60_000) throw new Error("Sign-in check failed (expired token).");
    sub = c.sub;
    email = c.email;
  }
  const creds: ChatGptCreds = {
    client_id: result.clientId,
    ext_agent_host_id: host,
    id_token: j.id_token,
    access_token: j.access_token,
    refresh_token: j.refresh_token,
    expires_at: Date.now() + (j.expires_in ?? 3600) * 1000,
    scopes,
    sub,
    email,
    saved_at: Date.now(),
  };
  saveStore({ ...loadStore(), host_id: host, creds });
  return creds;
}

let refreshing: Promise<ChatGptCreds> | undefined;

/** A valid access token, refreshing it (serialized) when it is about to expire. */
export async function chatGptAccessToken(fetchImpl: typeof fetch = fetch): Promise<string> {
  const c = loadStore().creds;
  if (!c) throw new Error("ChatGPT isn't linked. Link it in the phone app.");
  if (c.expires_at - Date.now() > 120_000) return c.access_token;
  refreshing ??= (async () => {
    const res = await tokenRequest({ grant_type: "refresh_token", client_id: c.client_id, refresh_token: c.refresh_token, resource: RESOURCE }, fetchImpl);
    const j = (await res.json().catch(() => ({}))) as Record<string, any>;
    // Trouble at OpenAI passes; only a refusal ends the link.
    if (res.status === 429 || res.status >= 500) throw new Error(`ChatGPT is having trouble right now (error ${res.status}). Try again in a minute.`);
    if (!res.ok) throw new Error(`ChatGPT link expired (${j.error ?? res.status}). Link ChatGPT again in the phone app.`);
    const next: ChatGptCreds = {
      ...c,
      access_token: j.access_token,
      refresh_token: j.refresh_token ?? c.refresh_token,
      id_token: j.id_token ?? c.id_token,
      expires_at: Date.now() + (j.expires_in ?? 3600) * 1000,
      scopes: j.scope ?? c.scopes,
      saved_at: Date.now(),
    };
    saveStore({ ...loadStore(), creds: next });
    return next;
  })().finally(() => (refreshing = undefined));
  return (await refreshing).access_token;
}

export function chatGptLinked() {
  return !!loadStore().creds?.refresh_token;
}

export function unlinkChatGpt() {
  const s = loadStore();
  delete s.creds;
  saveStore(s);
}
