import { createServer, type Server } from "node:http";
import { existsSync, mkdirSync, readFileSync, rmSync } from "node:fs";
import { randomBytes } from "node:crypto";
import { join } from "node:path";
import { configDir, loadConfig, writeWhole } from "../config.js";
import { decodeJwt, openBrowser, PAGE, pkce } from "./chatgpt-auth.js";

/**
 * Sign-in with a Microsoft work or school account, for Microsoft 365 Copilot (adapters/microsoft365.ts) and
 * Copilot Studio (adapters/copilot-studio.ts). The person signs in on Microsoft's own page in their browser;
 * we never see their password. Written from Microsoft's documentation, not yet tried with a real account.
 */

/**
 * OpenComs' app registration at Microsoft: a public name, not a secret. Empty until there is one, and then
 * Microsoft 365 isn't offered unless the person brings their own (docs/subscriptions.md).
 */
const CLIENT_ID = "";

/** All seven are what Microsoft's Chat API asks for; it refuses with fewer. */
export const GRAPH_SCOPES = ["Sites.Read.All", "Mail.Read", "People.Read.All", "OnlineMeetingTranscript.Read.All", "Chat.Read", "ChannelMessage.Read.All", "ExternalItem.Read.All"];

interface App { clientId: string; tenant: string }
interface Creds extends App { accessToken: string; refreshToken: string; expiresAt: number; email?: string }
export interface SignInOptions { log?: (m: string) => void; open?: boolean; timeoutMs?: number; signal?: AbortSignal; fetchImpl?: typeof fetch }

const authority = (tenant: string) => `https://login.microsoftonline.com/${encodeURIComponent(tenant)}/oauth2/v2.0`;

/** Microsoft's reasons, by their codes, in words that say who can fix it. */
export function microsoftProblem(text: string): string {
  if (/AADSTS(65001|65004|90094|90095|900941)\b|consent_required/.test(text)) return "Your organization's Microsoft admin has to approve OpenComs first.";
  if (/AADSTS(50020|500200|700016)\b/.test(text)) return "This account can't use OpenComs. It has to be a work or school account, not a personal one.";
  if (/AADSTS50194\b/.test(text)) return "This app registration takes only its own organization's accounts. Add its tenant ID too.";
  if (/AADSTS53\d{3}\b/.test(text)) return "Your organization's sign-in rules don't allow OpenComs on this computer. Ask your Microsoft admin.";
  if (/access_denied/.test(text)) return "Sign-in was cancelled, or your organization's admin has to approve OpenComs first.";
  return `Microsoft refused the sign-in${/AADSTS\d+/.exec(text) ? ` (${/AADSTS\d+/.exec(text)![0]})` : ""}.`;
}

/** One product's sign-in: its own app registration, permissions and private file. */
export class MicrosoftSignIn {
  private scope: string;
  constructor(private o: { name: string; file: string; permissions: string[]; missing: string; app: () => App | undefined }) {
    this.scope = ["openid", "profile", "email", "offline_access", ...o.permissions].join(" ");
  }

  private get path() {
    return join(configDir(), this.o.file);
  }

  private load(): Creds | undefined {
    if (!existsSync(this.path)) return undefined;
    try {
      const c = JSON.parse(readFileSync(this.path, "utf8")) as Creds;
      return c.refreshToken ? c : undefined;
    } catch {
      return undefined;
    }
  }

  private save(c: Creds) {
    mkdirSync(configDir(), { recursive: true, mode: 0o700 });
    writeWhole(this.path, JSON.stringify(c, null, 2));
  }

  /** Is there everything a sign-in needs? */
  ready = () => !!this.o.app();
  /** Who is signed in, if anyone. */
  account = (): { email?: string } | undefined => this.load();
  unlink = () => rmSync(this.path, { force: true });

  private async ask(a: App, form: Record<string, string>, fetchImpl: typeof fetch) {
    const res = await fetchImpl(`${authority(a.tenant)}/token`, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded", accept: "application/json" },
      body: new URLSearchParams({ client_id: a.clientId, scope: this.scope, ...form }).toString(),
    });
    const j = (await res.json().catch(() => ({}))) as Record<string, any>;
    return { ok: res.ok && typeof j.access_token === "string", status: res.status, j, reason: `${j.error ?? ""} ${j.error_description ?? ""}` };
  }

  /** Run the browser sign-in. `log` gets the link to print in case the browser didn't open. */
  async signIn(o: SignInOptions = {}): Promise<void> {
    const a = this.o.app();
    if (!a) throw new Error(`${this.o.name} can't be linked yet: ${this.o.missing}.`);
    const { verifier, challenge } = pkce();
    const state = randomBytes(16).toString("base64url");
    const nonce = randomBytes(16).toString("base64url");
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
          client_id: a.clientId, response_type: "code", redirect_uri: redirectUri, response_mode: "query", scope: this.scope,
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

    const r = await this.ask(a, { grant_type: "authorization_code", code, redirect_uri: redirectUri, code_verifier: verifier }, o.fetchImpl ?? fetch);
    if (!r.ok) throw new Error(microsoftProblem(r.reason));
    if (!r.j.refresh_token) throw new Error("Microsoft didn't allow OpenComs to stay signed in.");
    // Straight from Microsoft's token endpoint over TLS, so its claims are checked, not its signature (OIDC Core 3.1.3.7).
    const claims = r.j.id_token ? decodeJwt(r.j.id_token) : {};
    if (claims.nonce !== nonce || claims.aud !== a.clientId) throw new Error("The sign-in check failed. Try again.");
    this.save({ ...a, accessToken: r.j.access_token, refreshToken: r.j.refresh_token, expiresAt: Date.now() + (r.j.expires_in ?? 3600) * 1000, email: claims.preferred_username ?? claims.email });
  }

  private refreshing?: Promise<string>;

  /** A valid access token, refreshed (one at a time) when it is about to expire. */
  async token(fetchImpl: typeof fetch = fetch): Promise<string> {
    const c = this.load();
    if (!c) throw new Error(`${this.o.name} isn't linked. Link it in the phone app.`);
    if (c.expiresAt - Date.now() > 120_000) return c.accessToken;
    this.refreshing ??= (async () => {
      const r = await this.ask(c, { grant_type: "refresh_token", refresh_token: c.refreshToken }, fetchImpl);
      if (!r.ok) {
        if (r.status >= 500) throw new Error("Microsoft's sign-in isn't answering. Try again in a few minutes.");
        throw new Error(/invalid_grant/.test(r.reason) ? `The Microsoft sign-in ran out. Link ${this.o.name} again in the phone app.` : microsoftProblem(r.reason));
      }
      // Unlinked meanwhile: don't bring it back.
      if (this.load()) this.save({ ...c, accessToken: r.j.access_token, refreshToken: r.j.refresh_token ?? c.refreshToken, expiresAt: Date.now() + (r.j.expires_in ?? 3600) * 1000 });
      return r.j.access_token as string;
    })().finally(() => (this.refreshing = undefined));
    return this.refreshing;
  }
}

export const microsoft365 = new MicrosoftSignIn({
  name: "Microsoft 365 Copilot",
  file: "microsoft365.json",
  permissions: GRAPH_SCOPES.map((s) => `https://graph.microsoft.com/${s}`),
  missing: "OpenComs isn't registered with Microsoft",
  app: () => {
    const own = loadConfig().agents?.microsoft365;
    const clientId = process.env.OPENCOMS_MICROSOFT_CLIENT_ID || own?.clientId || CLIENT_ID;
    // "organizations" = any work or school account, no personal ones: the Chat API doesn't take those.
    return clientId ? { clientId, tenant: process.env.OPENCOMS_MICROSOFT_TENANT || own?.tenant || "organizations" } : undefined;
  },
});

export const copilotStudio = new MicrosoftSignIn({
  name: "Copilot Studio",
  file: "copilot-studio.json",
  permissions: ["https://api.powerplatform.com/.default"],
  missing: "add your agent on the computer first",
  app: () => {
    const own = loadConfig().agents?.copilotStudio;
    // Microsoft wants this registration in the same organization as the agent, so OpenComs can't bring one.
    return own?.clientId && own.tenant && studioAddress(own.url) ? { clientId: own.clientId, tenant: own.tenant } : undefined;
  },
});

/** The accounts signed in to this way, by their id. */
export const MICROSOFT: Record<string, Pick<MicrosoftSignIn, "signIn" | "unlink">> = { microsoft365, "copilot-studio": copilotStudio };

/**
 * Where a Copilot Studio agent answers, from the "connection string" its maker copies. Only Microsoft's own
 * address counts, because the person's sign-in is sent there.
 */
export function studioAddress(text: string | undefined): URL | undefined {
  if (!text || !URL.canParse(text)) return undefined;
  const u = new URL(text);
  if (u.protocol !== "https:" || u.port || u.username || u.password || !u.hostname.endsWith(".environment.api.powerplatform.com") || !u.pathname.startsWith("/copilotstudio/")) return undefined;
  u.pathname = `${u.pathname.replace(/\/conversations.*$/, "").replace(/\/+$/, "")}/conversations`;
  if (!u.searchParams.has("api-version")) u.searchParams.set("api-version", "2022-03-01-preview");
  u.hash = "";
  return u;
}
