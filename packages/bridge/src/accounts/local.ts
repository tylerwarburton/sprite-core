import { readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import JSON5 from "json5";
import type { AgentConfig } from "../adapters/index.js";
import type { AccountStatus } from "./index.js";
import { isMine, placeOf, type Place } from "./place.js";

/**
 * Agents that run on this computer by themselves and answer on an address of
 * their own. OpenComs installs and signs in nothing for them: it looks where
 * each one normally listens, or where the person's own settings here say.
 * Their keys are read when needed and only ever sent to that address.
 */
export const LOCAL_AGENTS = ["openclaw", "hermes", "ollama", "lmstudio"] as const;
export type LocalAgent = (typeof LOCAL_AGENTS)[number];
export const isLocalAgent = (id: string): id is LocalAgent => (LOCAL_AGENTS as readonly string[]).includes(id);

export interface LocalAddress {
  /** without /v1 */
  url: string;
  key?: string;
  /** found by looking around, so it's used only once the person links it */
  optIn: boolean;
}

type Env = Record<string, string | undefined>;

export function localAddress(id: LocalAgent, cfg: AgentConfig = {}, env: Env = process.env, home = homedir()): LocalAddress {
  switch (id) {
    case "openclaw": {
      const url = cfg.openclaw?.url ?? env.OPENCLAW_GATEWAY_URL;
      const key = cfg.openclaw?.token ?? env.OPENCLAW_GATEWAY_TOKEN;
      const own = url || key ? undefined : openClawFile(env, home);
      if (own) return { ...own, optIn: true };
      return { url: address(url, 18789), key, optIn: false };
    }
    case "hermes": {
      const file = hermesFile(env, home);
      const port = Number(file.API_SERVER_PORT ?? env.API_SERVER_PORT) || 8642;
      return { url: address(cfg.hermes?.url, port), key: cfg.hermes?.apiKey ?? file.API_SERVER_KEY ?? env.API_SERVER_KEY, optIn: true };
    }
    case "ollama":
      return { url: address(cfg.ollama?.url ?? env.OLLAMA_HOST, 11434), optIn: true };
    case "lmstudio":
      return { url: address(cfg.lmstudio?.url, 1234), key: cfg.lmstudio?.apiKey, optIn: true };
  }
}

/** Accepts what these programs accept: "host", "host:port" or a whole address. */
function address(value: string | undefined, port: number): string {
  const v = value?.trim().replace(/\/+$/, "").replace(/\/v1$/, "");
  if (!v) return `http://127.0.0.1:${port}`;
  if (/^https?:\/\//i.test(v)) return v.replace("//0.0.0.0", "//127.0.0.1");
  const [host, p] = v.split(":");
  return `http://${!host || host === "0.0.0.0" ? "127.0.0.1" : host}:${p || port}`;
}

function read(path: string): string | undefined {
  try {
    return readFileSync(path, "utf8");
  } catch {
    return undefined;
  }
}

/** The port and password OpenClaw itself uses on this computer. */
function openClawFile(env: Env, home: string): { url: string; key: string } | undefined {
  const text = read(env.OPENCLAW_CONFIG_PATH ?? join(env.OPENCLAW_STATE_DIR ?? join(home, ".openclaw"), "openclaw.json"));
  if (!text) return undefined;
  let gateway: { port?: unknown; auth?: { mode?: unknown; token?: unknown; password?: unknown } } | undefined;
  try {
    gateway = JSON5.parse(text)?.gateway;
  } catch {
    return undefined;
  }
  const { mode, token, password } = gateway?.auth ?? {};
  // It may also name a variable or a secret store; OpenComs doesn't go looking there.
  const plain = (x: unknown) => (typeof x === "string" && x && !x.includes("${") ? x : undefined);
  const key = mode === "password" ? plain(password) : plain(token);
  if (!key) return undefined;
  return { url: `http://127.0.0.1:${Number(gateway?.port) || 18789}`, key };
}

/** Where Hermes keeps its settings on this computer. */
export function hermesEnvPath(env: Env = process.env, home = homedir(), platform: string = process.platform): string {
  const dir = env.HERMES_HOME ?? (platform === "win32" ? join(env.LOCALAPPDATA ?? join(home, "AppData", "Local"), "hermes") : join(home, ".hermes"));
  return join(dir, ".env");
}

function hermesFile(env: Env, home: string): Record<string, string> {
  const found: Record<string, string> = {};
  for (const line of (read(hermesEnvPath(env, home)) ?? "").split(/\r?\n/)) {
    const m = /^\s*(?:export\s+)?(API_SERVER_\w+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^#]*?))\s*(?:#.*)?$/.exec(line);
    const value = m && (m[2] ?? m[3] ?? m[4]);
    if (value) found[m[1]!] = value;
  }
  return found;
}

/** Models that turn text into numbers can't hold a conversation. */
export const CHAT_MODELS = /^(?!.*(embed|rerank|whisper|\bbge\b|minilm))/i;

const NAMES: Record<LocalAgent, string> = { openclaw: "OpenClaw", hermes: "Hermes", ollama: "Ollama", lmstudio: "LM Studio" };

/** What to do on this computer when it doesn't answer, in one line. */
function howToStart(id: LocalAgent): string {
  switch (id) {
    case "openclaw":
      return "Start it, and turn on its chat address: openclaw config set gateway.http.endpoints.chatCompletions.enabled true";
    case "hermes":
      return `Put API_SERVER_ENABLED=true and an API_SERVER_KEY in ${hermesEnvPath()}, then run: hermes gateway`;
    case "ollama":
      return "Open Ollama.";
    case "lmstudio":
      return "Start its server: lms server start";
  }
}

/** Is it there, and would it answer? `problem` says what's missing, for the person. */
export async function localStatus(id: LocalAgent, cfg: AgentConfig = {}, f: typeof fetch = fetch, where: typeof placeOf = placeOf): Promise<AccountStatus & { problem?: string }> {
  const { url, key, optIn } = localAddress(id, cfg);
  const get = (path: string) => f(`${url}${path}`, { headers: key ? { authorization: `Bearer ${key}` } : {}, signal: AbortSignal.timeout(2000) }).catch(() => undefined);
  const r = await get("/v1/models");
  if (r?.status === 401 || r?.status === 403) {
    const problem = id === "hermes" && !key ? `Hermes needs a key. ${howToStart(id)}` : `${NAMES[id]} didn't accept the key in its settings on this computer.`;
    return { linked: false, installed: true, detail: problem, problem };
  }
  const list = r?.ok ? ((await r.json().catch(() => undefined)) as { data?: { id?: string }[] } | undefined)?.data : undefined;
  if (!Array.isArray(list)) {
    const here = URL.canParse(url) && isMine(new URL(url).hostname.replace(/^\[|\]$/g, ""));
    const problem = here ? `${NAMES[id]} isn't running on this computer. ${howToStart(id)}` : `${NAMES[id]} isn't answering at ${url}.`;
    return { linked: false, installed: false, detail: problem, problem, ...(here ? {} : await runs(url, where)) };
  }
  if ((id === "ollama" || id === "lmstudio") && !list.some((m) => CHAT_MODELS.test(m.id ?? ""))) {
    const problem = `${NAMES[id]} has no model to talk to yet. Download one in ${NAMES[id]} first.`;
    return { linked: false, installed: true, detail: problem, problem, ...(await runs(url, where)) };
  }
  const place = await runs(url, where);
  return { linked: !optIn, installed: true, detail: describe(place.runs), ...place };
}

async function runs(url: string, where: typeof placeOf): Promise<{ runs?: Place }> {
  const place = await where(url);
  return place ? { runs: place } : {};
}

function describe(p?: Place): string {
  if (!p) return "answers on this computer";
  return p.on === "here" ? "running on this computer" : `running on ${p.name ?? "another computer"}`;
}
