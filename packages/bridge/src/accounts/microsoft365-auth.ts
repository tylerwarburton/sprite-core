import { createServer, type Server } from "node:http";
import { existsSync, mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { randomBytes } from "node:crypto";
import { join } from "node:path";
import { configDir, loadConfig } from "../config.js";
import { b64url, decodeJwt, openBrowser, pkce } from "./chatgpt-auth.js";

/**
 * Sign-in with a Microsoft work or school account, for Microsoft 365 Copilot (adapters/microsoft365.ts).
 * The person signs in on Microsoft's own page in their browser; we never see their password.
 * Written from Microsoft's documentation, not yet tried with a real account.
 */

/**
 * OpenComs' app registration at Microsoft: a public name, not a secret. Empty until there is one, and then
 * Microsoft 365 isn't offered unless the person brings their own (docs/subscriptions.md).
 */
const CLIENT_ID = "";

/** All seven are what Microsoft's Chat API asks for; it refuses with fewer. */
export const GRAPH_SCOPES = ["Sites.Read.All", "Mail.Read", "People.Read.All", "OnlineMeetingTranscript.Read.All", "Chat.Read", "ChannelMessage.Read.All", "ExternalItem.Read.All"];
const SCOPE = ["openid", "profile", "email", "offline_access", ...GRAPH_SCOPES.map((s) => `https://graph.microsoft.com/${s}`)].join(" ");

interface Creds { clientId: string; tenant: string; accessToken: string; refreshToken: string; expiresAt: number; email?: string }

function app(): { clientId: string; tenant: string } {
  const own = loadConfig().agents?.microsoft365;
  // "organizations" = any work or school account, no personal ones: the Chat API doesn't take those.
  return { clientId: process.env.OPENCOMS_MICROSOFT_CLIENT_ID || own?.clientId || CLIENT_ID, tenant: process.env.OPENCOMS_MICROSOFT_TENANT || own?.tenant || "organizations" };
}

const authority = (tenant: string) => `https://login.microsoftonline.com/${encodeURIComponent(tenant)}/oauth2/v2.0`;
const storePath = () => join(configDir(), "microsoft365.json");

function load(): Creds | undefined {
  if (!existsSync(storePath())) return undefined;
  try {
    const c = JSON.parse(readFileSync(storePath(), "utf8")) as Creds;
    return c.refreshToken ? c : undefined;
  } catch {
    return undefined;
  }
}

function save(c: Creds) {
  mkdirSync(configDir(), { recursive: true, mode: 0o700 });
  const tmp = storePath() + ".tmp";
  writeFileSync(tmp, JSON.stringify(c, null, 2), { mode: 0o600 });
  renameSync(tmp, storePath());
}

export const microsoftReady = () => !!app().clientId;
/** Who is signed in, if anyone. */
export const microsoftAccount = (): { email?: string } | undefined => load();
export const unlinkMicrosoft = () => rmSync(storePath(), { force: true });

/** Microsoft's reasons, by their codes, in words that say who can fix it. */
export function microsoftProblem(text: string): string {
  if (/AADSTS(65001|65004|90094|90095|900941)\b|consent_required/.test(text)) return "Your organization's Microsoft admin has to approve OpenComs first.";
  if (/AADSTS(50020|500200|700016)\b/.test(text)) return "This account can't use OpenComs. It has to be a work or school account, not a personal one.";
  if (/AADSTS53\d{3}\b/.test(text)) return "Your organization's sign-in rules don't allow OpenComs on this computer. Ask your Microsoft admin.";
  if (/access_denied/.test(text)) return "Sign-in was cancelled, or your organization's admin has to approve OpenComs first.";
  return `Microsoft refused the sign-in${/AADSTS\d+/.exec(text) ? ` (${/AADSTS\d+/.exec(text)![0]})` : ""}.`;
}

async function token(a: { clientId: string; tenant: string }, form: Record<string, string>, fetchImpl: typeof fetch) {
  const res = await fetchImpl(`${authority(a.tenant)}/token`, {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded", accept: "application/json" },
    body: new URLSearchParams({ client_id: a.clientId, scope: SCOPE, ...form }).toString(),
  });
  const j = (await res.json().catch(() => ({}))) as Record<string, any>;
  return { ok: res.ok && typeof j.access_token === "string", status: res.status, j, reason: `${j.error ?? ""} ${j.error_description ?? ""}` };
}

const PAGE = (title: string, body: string) =>
  `<!doctype html><meta charset=utf-8><title>${title}</title><body style="font-family:system-ui;background:#0b0f14;color:#e6edf3;display:grid;place-items:center;height:100vh;margin:0"><div style="text-align:center;max-width:28rem"><h1>${title}</h1><p>${body}</p></div>`;

/** Run the browser sign-in. `log` gets the link to print in case the browser didn't open. */
export async function signInWithMicrosoft(o: { log?: (m: string) => void; open?: boolean; timeoutMs?: number; signal?: AbortSignal; fetchImpl?: typeof fetch } = {}): Promise<void> {
  const a = app();
  if (!a.clientId) throw new Error("Microsoft 365 Copilot can't be linked yet: OpenComs isn't registered with Microsoft.");
  const { verifier, challenge } = pkce();
  const state = b64url(randomBytes(16));
  const nonce = b64url(randomBytes(16));
  let server: Server | undefined;
  let timer: NodeJS.Timeout | undefined;
  let redirectUri = "";
  const code = await new Promise<string>((resolve, reject) => {
    if (o.signal?.aborted) return reject(new Error("Sign-in was cancelled."));
    server = createServer((req, res) => {
      const u = new URL(req.url ?? "/", "http://localhost");
      const p = u.searchParams;
      const say = (status: number, title: string, body: string) => res.writeHead(status, { "content-type": "text/html", connection: "close" }).end(PAGE(title, body));
      if (u.pathname !== "/" || (!p.has("code") && !p.has("error"))) return void res.writeHead(404).end();
      if (p.get("state") !== state) return void say(400, "Sign-in failed", "The sign-in link didn't match. Try again from OpenComs.");
      const got = p.get("code");
      if (got) {
        say(200, "Signed in ✓", "You can close this tab.");
        return resolve(got);
      }
      say(200, "Not linked", "You can close this tab. OpenComs says what to do next.");
      reject(new Error(microsoftProblem(`${p.get("error")} ${p.get("error_description") ?? ""}`)));
    });
    server.on("error", reject);
    // Microsoft lets a desktop app use any port, but the address has to be spelled "localhost", as registered.
    server.listen(0, "127.0.0.1", () => {
      const at = server!.address();
      redirectUri = `http://localhost:${typeof at === "object" && at ? at.port : 0}`;
      const q = new URLSearchParams({
        client_id: a.clientId, response_type: "code", redirect_uri: redirectUri, response_mode: "query", scope: SCOPE,
        state, nonce, code_challenge: challenge, code_challenge_method: "S256", prompt: "select_account",
      });
      const url = `${authority(a.tenant)}/authorize?${q}`;
      if (o.open !== false) openBrowser(url);
      (o.log ?? console.log)(`Opening your browser to sign in to Microsoft. If it didn't open, paste this link into your browser:\n\n${url}\n`);
    });
    o.signal?.addEventListener("abort", () => reject(new Error("Sign-in was cancelled.")), { once: true });
    timer = setTimeout(() => reject(new Error("Timed out waiting for sign-in (10 minutes).")), o.timeoutMs ?? 600_000);
  }).finally(() => {
    clearTimeout(timer);
    server?.close();
  });

  const r = await token(a, { grant_type: "authorization_code", code, redirect_uri: redirectUri, code_verifier: verifier }, o.fetchImpl ?? fetch);
  if (!r.ok) throw new Error(microsoftProblem(r.reason));
  if (!r.j.refresh_token) throw new Error("Microsoft didn't allow OpenComs to stay signed in.");
  // Straight from Microsoft's token endpoint over TLS, so its claims are checked, not its signature (OIDC Core 3.1.3.7).
  const claims = r.j.id_token ? decodeJwt(r.j.id_token) : {};
  if (claims.nonce !== nonce || claims.aud !== a.clientId) throw new Error("The sign-in check failed. Try again.");
  save({ ...a, accessToken: r.j.access_token, refreshToken: r.j.refresh_token, expiresAt: Date.now() + (r.j.expires_in ?? 3600) * 1000, email: claims.preferred_username ?? claims.email });
}

let refreshing: Promise<string> | undefined;

/** A valid access token, refreshed (one at a time) when it is about to expire. */
export async function microsoftToken(fetchImpl: typeof fetch = fetch): Promise<string> {
  const c = load();
  if (!c) throw new Error("Microsoft 365 Copilot isn't linked. Link it in the phone app.");
  if (c.expiresAt - Date.now() > 120_000) return c.accessToken;
  refreshing ??= (async () => {
    const r = await token(c, { grant_type: "refresh_token", refresh_token: c.refreshToken }, fetchImpl);
    if (!r.ok) {
      if (r.status >= 500) throw new Error("Microsoft's sign-in isn't answering. Try again in a few minutes.");
      throw new Error(/invalid_grant/.test(r.reason) ? "The Microsoft sign-in ran out. Link Microsoft 365 Copilot again in the phone app." : microsoftProblem(r.reason));
    }
    // Unlinked meanwhile: don't bring it back.
    if (load()) save({ ...c, accessToken: r.j.access_token, refreshToken: r.j.refresh_token ?? c.refreshToken, expiresAt: Date.now() + (r.j.expires_in ?? 3600) * 1000 });
    return r.j.access_token as string;
  })().finally(() => (refreshing = undefined));
  return refreshing;
}
