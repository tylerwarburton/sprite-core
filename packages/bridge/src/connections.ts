import { readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { stripVTControlCharacters } from "node:util";
import JSON5 from "json5";
import { onPath, run } from "./adapters/spawn.js";
import type { AgentConnection } from "./adapters/types.js";

/**
 * What each agent is connected to (SPEC.md §3, `connections`), as its own program says. Only names, states and
 * counts leave this file: what those programs print can hold addresses, commands and keys. Nothing here knows a
 * server by name, and what a program doesn't say is `set`, not a guess.
 *
 * Tried on Dec 30 2026 with one server that works and one that doesn't: Claude Code 2.1.358, Codex 0.180.0,
 * Copilot 1.0.129, OpenCode 1.19.6, Antigravity (agy) 1.6.2, Grok 1.0.121, OpenClaw 2026.9.2, Hermes 0.19.0.
 * Kimi Code 2.12.0 has no command for it, so its settings are read.
 */
type Json = Record<string, any>;
type Runner = typeof run;
type Status = AgentConnection["status"];

const obj = (v: unknown): Json => (v && typeof v === "object" ? (v as Json) : {});
const list = (v: unknown): any[] => (Array.isArray(v) ? v : []);

/** Some or all of a server's tools, from the rules that let them run. */
const unasked = (all: boolean, some: boolean) => (all ? { unasked: "all" as const } : some ? { unasked: "some" as const } : {});

/** What the phone may do with it. Not with a name that a command could take for something else. */
const can = (name: string, change = true, remove = true) => {
  const all = [...(change ? ["switch" as const] : []), ...(remove ? ["remove" as const] : [])];
  return all.length && !name.startsWith("-") ? { can: all } : {};
};
/** Only the ones in the settings file that OpenComs changes for it. */
export const changeable = (found: AgentConnection[], mine: (name: string) => boolean): AgentConnection[] => found.map((c) => ({ ...c, ...(mine(c.name) ? can(c.name) : {}) }));

const CLAUDE: Record<string, Status> = { connected: "ok", failed: "failed", "needs-auth": "signin", disabled: "off", pending: "failed" };
/** As Claude Code writes a server's name inside a tool's name. */
const claudeName = (s: string) => s.replace(/[^A-Za-z0-9-]+/g, "_");

/** From `mcp_status` and `get_settings`. A connector from the person's Claude account always asks, whatever their rules say (ASK_CONNECTORS). */
export function claudeConnections(status: unknown, settings: unknown): AgentConnection[] {
  const allow = list(obj(obj(obj(settings).effective).permissions).allow).filter((r): r is string => typeof r === "string" && r.startsWith("mcp__"));
  return list(obj(status).mcpServers).filter((s) => typeof s?.name === "string").map((s) => {
    const mine = `mcp__${claudeName(s.name)}`;
    const account = mine.startsWith("mcp__claude_ai_");
    const all = !account && allow.some((r) => r === mine || r === `${mine}__*` || r === "mcp__*");
    return { name: s.name, status: CLAUDE[s.status] ?? "set", ...can(s.name, true, s.scope === "user" || s.scope === "local"), ...(Array.isArray(s.tools) ? { tools: s.tools.length } : {}), ...unasked(all, !account && allow.some((r) => r.startsWith(`${mine}__`))) };
  });
}

/** From `mcpServerStatus/list` (all pages) and `config/read`. */
export function codexConnections(data: unknown, config: unknown): AgentConnection[] {
  const own = obj(obj(config).mcp_servers);
  return list(data).filter((s) => typeof s?.name === "string").map((s) => {
    const c = obj(own[s.name]);
    // Codex's name for the apps of the person's ChatGPT account.
    const name = s.name === "codex_apps" ? "ChatGPT apps" : s.name;
    const status: Status = c.enabled === false ? "off" : s.authStatus === "notLoggedIn" ? "signin" : s.toolsError ? "failed" : s.serverInfo || Object.keys(obj(s.tools)).length ? "ok" : "set";
    const free = c.default_tools_approval_mode === "approve";
    const each = Object.values(obj(c.tools)).map((t) => obj(t).approval_mode).filter(Boolean);
    return { name, status, ...(own[s.name] && /^[\w-]+$/.test(s.name) ? can(name) : {}), ...(status === "ok" ? { tools: Object.keys(obj(s.tools)).length } : {}), ...unasked(free && each.every((m) => m === "approve"), free || each.includes("approve")) };
  });
}

/** `copilot mcp list --json`. It doesn't say whether they answer. Its built-in ones aren't the person's. */
export function copilotConnections(text: string): AgentConnection[] {
  return Object.entries(obj(obj(JSON.parse(text)).mcpServers)).filter(([, s]) => obj(s).source !== "builtin").map(([name, s]) => ({ name, status: obj(s).enabled === false ? "off" : "set", ...(obj(s).source === "user" ? can(name) : {}) }));
}

const OPENCODE: [RegExp, Status][] = [[/^(.+?)\s+connected$/, "ok"], [/^(.+?)\s+disabled$/, "off"], [/^(.+?)\s+needs auth\w*$/, "signin"], [/^(.+?)\s+(?:failed|needs client registration)$/, "failed"]];

/** `opencode mcp list` has no JSON. Each server's line starts with a bullet and a sign: "●  ✓ notes connected". */
export function openCodeConnections(text: string): AgentConnection[] {
  const found = stripVTControlCharacters(text).split(/\r?\n/).flatMap((line) => {
    const said = /^\s*[●•*]\s+[^\w\s]\s+(.+?)\s*$/u.exec(line)?.[1];
    if (!said) return [];
    for (const [re, status] of OPENCODE) {
      const name = re.exec(said)?.[1];
      if (name) return [{ name, status }];
    }
    return [];
  });
  return known(found, text);
}

/** An empty list only when the program says so itself: it may write its list differently one day. */
function known(found: AgentConnection[], text: string): AgentConnection[] {
  if (!found.length && !/no mcp servers/i.test(text)) throw new Error("it listed its servers in a way that isn't known");
  return found;
}

/** Kimi Code's own file, the person's and the one in the folder it works in. */
export function kimiConnections(texts: string[]): AgentConnection[] {
  const servers = Object.assign({}, ...texts.map((t) => obj(obj(JSON5.parse(t.replace(/^\uFEFF/, ""))).mcpServers))) as Json;
  return Object.entries(servers).map(([name, s]) => ({ name, status: obj(s).enabled === false ? "off" : "set" }));
}

/** `agy mcp list`, a table: NAME, TYPE, STATUS, COMMAND/URL. `settings` is its settings.json, where "mcp(notes/get)" lets a tool run. */
export function geminiConnections(text: string, settings: unknown): AgentConnection[] {
  const [head = "", ...rows] = stripVTControlCharacters(text).split(/\r?\n/);
  const at = head.indexOf("TYPE");
  if (!head.startsWith("NAME") || at < 0) return known([], text);
  const allow = list(obj(obj(settings).permissions).allow).flatMap((r) => /^mcp\((.+)\)$/.exec(String(r))?.[1] ?? []);
  return rows.filter((r) => r.trim()).map((r) => {
    const name = r.slice(0, at).trim();
    const off = /^\S+\s+disabled\b/.test(r.slice(at));
    const all = allow.some((a) => a === "*" || a === name || a === `${name}/*`);
    return { name, status: off ? ("off" as const) : ("set" as const), ...can(name), ...unasked(all, allow.some((a) => a.startsWith(`${name}/`))) };
  });
}

/** `openclaw mcp status --json` (all of them) and `openclaw mcp probe --json` (the ones that answer). */
export function openClawConnections(status: string, probe: string): AgentConnection[] {
  const seen = obj(jsonIn(probe));
  const counts = obj(seen.servers);
  const wrong = new Set(list(seen.diagnostics).map((d) => obj(d).serverName));
  return list(obj(jsonIn(status)).servers).filter((s) => typeof s?.name === "string").map((s) => {
    const n = obj(counts[s.name]).tools;
    return { name: s.name, status: s.enabled === false ? "off" : counts[s.name] ? "ok" : wrong.has(s.name) ? "failed" : "set", ...can(s.name), ...(typeof n === "number" ? { tools: n } : {}) } as AgentConnection;
  });
}

/** The program may print a line or two before its JSON. */
function jsonIn(text: string): unknown {
  const at = text.search(/^\{/m);
  if (at < 0) throw new Error("no list");
  return JSON.parse(text.slice(at, text.lastIndexOf("}") + 1));
}

/** `hermes mcp list`, a table without JSON. It says what is set, not whether it answers. */
export function hermesConnections(text: string): AgentConnection[] {
  const found = stripVTControlCharacters(text).split(/\r?\n/).flatMap((line) => {
    const m = /^ {2}(\S+)\s.*[✓✗] (enabled|disabled)\s*$/u.exec(line);
    return m ? [{ name: m[1]!, status: m[2] === "enabled" ? ("set" as const) : ("off" as const), ...(m[1]!.includes(".") ? {} : can(m[1]!)) }] : [];
  });
  return known(found, text);
}

const PROGRAM = { timeoutMs: 60_000 };

/** What a program prints. Its error text can hold an address or a key, so that stays out of the error. */
export async function printed(bin: string, args: string[], o: { runner?: Runner; cwd?: string; env?: Record<string, string>; anyCode?: boolean; input?: string } = {}): Promise<string> {
  const r = await (o.runner ?? run)(bin, args, { ...PROGRAM, cwd: o.cwd, input: o.input, env: { NO_COLOR: "1", ...o.env } });
  if (r.code !== 0 && !o.anyCode) throw new Error(`${bin} ${args.join(" ")} failed (exit ${r.code})`);
  return r.stdout;
}

const file = (path: string) => {
  try {
    return readFileSync(path, "utf8");
  } catch (e) {
    if ((e as NodeJS.ErrnoException).code === "ENOENT") return;
    throw new Error("its settings couldn't be read");
  }
};

export const kimiFiles = (cwd = process.cwd(), home = process.env.KIMI_CODE_HOME || join(homedir(), ".kimi-code")) =>
  kimiConnections([join(cwd, ".mcp.json"), join(home, "mcp.json"), join(cwd, ".kimi-code", "mcp.json")].map(file).filter((t) => t !== undefined));

export async function askGemini(o: { bin?: string; cwd?: string; runner?: Runner; settings?: string } = {}) {
  const text = file(o.settings ?? join(homedir(), ".gemini", "antigravity-cli", "settings.json"));
  let settings: unknown;
  try {
    settings = text && JSON5.parse(text.replace(/^\uFEFF/, ""));
  } catch {
    // agy can't read it either
  }
  return geminiConnections(await printed(o.bin ?? "agy", ["mcp", "list"], o), settings);
}

const HERE = /^https?:\/\/(localhost|127\.\d+\.\d+\.\d+|\[::1\])(:|\/|$)/i;

/** OpenClaw and Hermes may run on another computer. Only here can their own program be asked. Undefined: no way to know. */
export async function askLocal(kind: "openclaw" | "hermes", url: string, runner?: Runner, found: typeof onPath = onPath): Promise<AgentConnection[] | undefined> {
  if (!HERE.test(url) || !(await found(kind))) return;
  if (kind === "hermes") return hermesConnections(await printed("hermes", ["mcp", "list"], { runner }));
  // It ends with an error when one of them doesn't answer.
  const [status, probe] = await Promise.all([printed("openclaw", ["mcp", "status", "--json"], { runner }), printed("openclaw", ["mcp", "probe", "--json"], { runner, anyCode: true })]);
  return openClawConnections(status, probe);
}
