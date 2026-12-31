import { statSync } from "node:fs";
import { grokConfig } from "../connect.js";
import { inWords, isToolName, opened, serverOf } from "../tool-rules.js";
import { run, which } from "./spawn.js";
import type { AgentConnection } from "./types.js";

/**
 * Which connected (MCP) tools Grok may use when OpenComs runs it.
 *
 * `grok -p` can't stop to ask, and uses connected tools without asking. Seen with one that reads; ones that send, pay
 * or delete are taken to run the same way. It loads the servers in the person's Claude and Cursor settings, plus ones
 * from their account that no list shows. So everything is refused except the tools and servers the person allowed.
 *
 * Checked with grok 2.0.25 on Windows, Dec 24 2026: `--permission-mode dontAsk` holds nothing back, a refusal beats
 * every `--allow`, and refusals understand [!abc] and *. So the refusals together have to match every other name.
 */

/** Patterns that together match every name except the ones in `allowed`, and the ones that begin like one in `starts`. */
export function allBut(allowed: string[], starts: string[] = []): string[] {
  if (!allowed.length && !starts.length) return ["*"];
  const names = new Set([...allowed, ...starts]);
  const next = new Map<string, Set<string>>(); // start of an allowed name -> characters that may follow it
  for (const name of names)
    for (let i = 0; i < name.length; i++) {
      const start = name.slice(0, i);
      next.set(start, (next.get(start) ?? new Set()).add(name[i]!));
    }
  const out: string[] = [];
  for (const [start, chars] of next) {
    const set = [...chars].sort((a, b) => Number(a === "-") - Number(b === "-")).join(""); // last, "-" is only itself
    out.push(`${start}[!${set}]*`);
    if (start && !names.has(start)) out.push(start);
  }
  for (const name of allowed) if (!next.has(name)) out.push(`${name}?*`);
  return out;
}

/** Windows allows 32,767 characters for a whole command, and the message needs its share. Elsewhere there is room for far more. */
const MAX_CHARS = process.platform === "win32" ? 12_000 : 60_000;

/** 2.0.25 was tried. Its later 2.0 fixes count too; 2.1 could read patterns differently. */
const checked = (version = "") => Number(/^2\.0\.(\d+)$/.exec(version)?.[1] ?? 0) >= 25;

type Why = "alike" | "dashes" | "unlisted";
export interface ToolRules { args: string[]; /** what stays open, in words */ open: string[]; /** why less is open than the person allowed, for the log */ closed?: string; /** allowed servers that stay closed */ shut?: { server: string; why: Why }[]; blocked?: "version" | "many" }

/**
 * How grok 2.0.30 starts the names of a server's tools when it looks for a rule: it writes "server-tool" and turns the
 * first dash into "__". So db's db_stats is "db__db_stats", but home-box's tools_search is "home__box-tools_search"
 * (read letter by letter from its own refusals, Dec 30 2026). Older ones, such as 1.0.121, keep "home-box__tools_search".
 */
const start = (server: string) => `${server}-`.replace("-", "__");
const spellings = (tool: string) => {
  const server = serverOf(tool);
  return [...new Set([tool, `${start(server)}${tool.slice(server.length + 2)}`])];
};

/** With that spelling a server "home" with a tool "box-x" looks like a server "home-box" with a tool "x". */
const alike = (a: string, b: string) => a !== b && [start(a), `${a}__`].some((x) => [start(b), `${b}__`].some((y) => x.startsWith(y) || y.startsWith(x)));

/** A single tool with a plain name can't be mixed up with another server's, so then it doesn't matter which servers there are. */
const plain = (tool: string) => !tool.includes("-") && !tool.slice(serverOf(tool).length + 2).includes("__");
const mixable = (rules: string[]) => {
  const { servers, tools } = opened(rules);
  return new Set([...servers, ...tools.filter((t) => !plain(t)).map(serverOf)]);
};
export const needsServers = (rules: string[]) => mixable(rules).size > 0;

function shutServers(rules: string[], known: string[] | null): { server: string; why: Why }[] {
  const { servers, tools } = opened(rules);
  const all = new Set([...servers, ...tools.map(serverOf), ...(known ?? [])]);
  return [...mixable(rules)].flatMap((server): { server: string; why: Why }[] => {
    // Two dashes: how grok spells those hasn't been seen.
    const why = server.split("-").length > 2 ? "dashes" : !known ? "unlisted" : [...all].some((o) => alike(o, server)) ? "alike" : undefined;
    return why ? [{ server, why }] : [];
  });
}

/** A server with a dash that stays closed whatever the person switches on. */
const misnamed = (name: string, all: string[]) => name.includes("-") && shutServers([`${name}__*`], all).length > 0;

const WHY: Record<Why, string> = {
  alike: "its name is too much like another server's. Rename one of them, without dashes.",
  dashes: "its name has more than one dash. Rename it, without dashes.",
  unlisted: "Grok couldn't list its servers this time. Try again.",
};

/**
 * `version`: which grok this is. Only one whose patterns were checked gets anything opened.
 * `known`: the names of the servers it has. Null when it couldn't say, and then the ones that could be mixed up stay closed.
 */
export function toolRules(rules: string[], version: string | undefined, known: string[] | null = [], max = MAX_CHARS): ToolRules {
  const refuse = (patterns: string[]) => patterns.flatMap((p) => ["--deny", `MCPTool(${p})`]);
  const asked = opened(rules);
  if (!asked.servers.length && !asked.tools.length) return { args: refuse(["*"]), open: [] };
  const shut = shutServers(rules, known);
  const ok = (server: string) => !shut.some((s) => s.server === server);
  const may = { servers: asked.servers.filter(ok), tools: asked.tools.filter((t) => ok(serverOf(t))), but: asked.but.filter((t) => ok(serverOf(t))) };
  const open = inWords(may);
  const told = shut.length ? { shut, closed: shut.map((s) => `Grok's tools of ${s.server} stay off: ${WHY[s.why]}`).join(" ") } : {};
  if (!open.length) return { args: refuse(["*"]), open: [], ...told };
  if (!checked(version)) return { args: refuse(["*"]), open: [], blocked: "version", closed: `Grok ${version ?? "(unknown version)"} hasn't been checked with OpenComs yet, so its connected tools stay off` };
  const starts = may.servers.flatMap((s) => [...new Set([`${s}__`, start(s)])]);
  // A refusal beats everything, so a tool that stays closed inside an open server is simply refused too.
  // Any character may stand for a dash in its own name: refusing a similar one too is better than missing it.
  const but = may.but.flatMap((t) => spellings(t).map((n) => n.slice(0, -t.slice(serverOf(t).length + 2).length) + t.slice(serverOf(t).length + 2).replaceAll("-", "*")));
  const args = refuse([...allBut([...new Set(may.tools.flatMap(spellings))], starts), ...but]);
  if (args.join(" ").length > max) return { args: refuse(["*"]), open: [], blocked: "many", closed: "Too many connected tools are allowed for one command, so all of them stay off" };
  return { args, open, ...told };
}

const HOW = "Tool blocked. Turn it on in the OpenComs phone app, on Grok's page.";

/** What Grok is told, so it says at once that a tool is blocked instead of looking for a way around it for minutes. */
export function toolNote({ open, blocked, shut = [] }: Pick<ToolRules, "open" | "blocked" | "shut">): string {
  const say = blocked === "version" ? "Connected tools are off until OpenComs supports this version of Grok." : blocked === "many" ? "Too many connected tools are on. Turn some off in the OpenComs phone app, on Grok's page." : HOW;
  return `Connected (MCP) tools: ${open.length ? `only these work here: ${open.join(", ")}. Every other one is blocked.` : "none work here, all are blocked."} When a request needs a blocked one, don't look for another way. Answer with this line, and name the tool or service if you know it: "${say}"${shut.map((s) => ` But for ${s.server}, answer with: "${s.server} is off because ${WHY[s.why]}"`).join("")}`;
}

/**
 * Keeps Grok from running commands and changing files, in two layers:
 * - Refusals. Bash is also its background commands; Edit is also deleting, saving a connected resource to a file, and
 *   starting another agent, a scheduled task or a workflow. Tried with every tool of grok 1.0.120 and 2.0.25, also
 *   with --always-approve and through the script tool of 2.0.25 (Execute): nothing got through.
 * - Only tools that look things up are offered, for one that a later grok might not count as either. These are 1.0's
 *   names, which 2.0 understands. One name that grok doesn't know makes it ignore the whole --tools list and offer
 *   everything, so add none without trying, and see grok-offers.ts for versions nobody tried.
 */
export const NO_ACTING = [
  ...["Bash", "Edit", "Write"].flatMap((k) => ["--deny", k]),
  "--disallowed-tools", "Execute,EditNotebook",
  "--tools", "read_file,list_dir,grep,web_search,web_fetch,todo_write",
  "--no-subagents",
];

export const NO_ACTING_NOTE = `You can't run commands or change files here. When a request needs that, don't look for another way. Answer with this line: "I can't change things on your computer yet. You can allow it in the OpenComs phone app, on Grok's page."`;

let known: { key: string; version: Promise<string | undefined> } | undefined;

/** Grok updates itself, so look again when its file changes. */
export function grokVersion(bin = "grok", ask: typeof run = run): Promise<string | undefined> {
  const file = which(bin);
  if (!file) return Promise.resolve(undefined);
  let key = file;
  try {
    const s = statSync(file);
    key = `${file} ${s.mtimeMs} ${s.size}`;
  } catch {
    return Promise.resolve(undefined);
  }
  if (known?.key === key) return known.version;
  const version = ask(bin, ["--version"], { timeoutMs: 20_000 }).then((r) => /\b\d+\.\d+\.\d+\b/.exec(r.stdout)?.[0], () => undefined);
  const mine = (known = { key, version });
  void version.then((v) => {
    if (!v && known === mine) known = undefined; // try again next time
  });
  return version;
}

type Ask = (args: string[]) => Promise<{ code: number; stdout: string; stderr?: string }>;

/** The servers grok has, without the ones from the person's account. */
export const listGrokServers = async (ask: Ask): Promise<string[]> => [...(await grokServers(ask)).keys()];

/** By name: is it in the person's own config.toml? The rest comes from a project, or from the settings of Claude and Cursor. */
async function grokServers(ask: Ask): Promise<Map<string, boolean>> {
  const r = await ask(["inspect", "--json"]);
  if (r.code !== 0) throw new Error(`grok inspect failed (exit ${r.code})`);
  const servers = (JSON.parse(r.stdout) as { mcpServers?: { name?: unknown; source?: { path?: unknown } }[] }).mcpServers ?? [];
  const own = grokConfig();
  return new Map(servers.flatMap((s) => (typeof s.name === "string" ? [[s.name, s.source?.path === own] as const] : [])));
}

/**
 * The connected tools grok can list, as "server__tool". Servers from the person's account are in no list, so their
 * tools stay refused. A server that doesn't answer is left out here, but not for `onServers`.
 */
export async function listGrokTools(ask: Ask, log: (m: string) => void = () => {}, onServers: (c: AgentConnection[]) => void = () => {}): Promise<string[]> {
  const found = await grokServers(ask);
  const servers = [...found.keys()];
  const names = servers.filter((n) => isToolName(`${n}__x`));
  const off = new Set<string>();
  const lists = await Promise.all(names.map(async (server) => {
    const l = await ask(["mcp", "list-tools", server]).catch(() => undefined);
    // "Tools for db (16):", then "- db_get (ref)" on each line
    if (l?.code === 0 && /^Tools for /m.test(l.stdout)) return [...l.stdout.matchAll(/^\s*- ([A-Za-z0-9_-]+)(?= \(|\s*$)/gm)].map((m) => `${server}__${m[1]}`);
    if (/disabled in config/.test(`${l?.stdout}${l?.stderr}`)) off.add(server);
    else log(`Grok: ${server} didn't list its tools`);
    return undefined;
  }));
  onServers(servers.map((name) => {
    const l = lists[names.indexOf(name)];
    const can = found.get(name) && !name.startsWith("-") ? { can: ["remove" as const] } : {};
    if (!names.includes(name) || misnamed(name, servers)) return { name, status: "name", ...can };
    return l ? { name, status: "ok", tools: l.length, ...can } : { name, status: off.has(name) ? "off" : "failed", ...can };
  }));
  if (names.length > off.size && lists.every((l) => !l)) throw new Error("no server answered");
  return [...new Set(lists.flatMap((l) => l ?? []))].filter(isToolName).sort();
}
