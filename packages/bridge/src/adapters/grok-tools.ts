import { statSync } from "node:fs";
import { inWords, isToolName, opened, serverOf, spelled, twins } from "../tool-rules.js";
import { run, which } from "./spawn.js";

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

export interface ToolRules { args: string[]; /** what stays open, in words */ open: string[]; /** why less is open than the person allowed */ closed?: string; /** allowed servers that stay closed */ shut?: string[]; /** those of them it can't tell from another one */ mixed?: string[]; blocked?: "version" | "many" }

/** Every way grok may spell this name when it looks for a rule. */
function spellings(tool: string): string[] {
  const server = serverOf(tool);
  const its = tool.slice(server.length);
  return [...new Set([tool, `${spelled(server)}${its}`, `${server}${spelled(its)}`, spelled(tool)])];
}

/** Could another server have the same name for grok? Only then does it matter which servers there are. */
export const needsServers = (rules: string[]) => {
  const { servers, tools } = opened(rules);
  return [...servers, ...tools.map(serverOf)].some((s) => /[-_]/.test(s));
};

/**
 * `version`: which grok this is. Only one whose patterns were checked gets anything opened.
 * `known`: the names of the servers it has. Null when it couldn't say, and then the ones that could be mixed up stay closed.
 */
export function toolRules(rules: string[], version: string | undefined, known: string[] | null = [], max = MAX_CHARS): ToolRules {
  const refuse = (patterns: string[]) => patterns.flatMap((p) => ["--deny", `MCPTool(${p})`]);
  const asked = opened(rules);
  if (!asked.servers.length && !asked.tools.length) return { args: refuse(["*"]), open: [] };
  const wanted = [...new Set([...asked.servers, ...asked.tools.map(serverOf)])];
  const mixed = twins([...wanted, ...(known ?? [])]);
  const shut = wanted.filter((s) => mixed.includes(s) || (!known && /[-_]/.test(s)));
  const may = { servers: asked.servers.filter((s) => !shut.includes(s)), tools: asked.tools.filter((t) => !shut.includes(serverOf(t))), but: asked.but.filter((t) => !shut.includes(serverOf(t))) };
  const open = inWords(may);
  const told = shut.length ? { shut, ...(known ? { mixed: shut } : {}), closed: known ? `Grok can't tell ${shut.join(", ")} from another server with almost the same name, so its tools stay off. Rename one of them` : `Grok didn't list its servers, so the tools of ${shut.join(", ")} stay off this time` } : {};
  if (!open.length) return { args: refuse(["*"]), open: [], ...told };
  if (!checked(version)) return { args: refuse(["*"]), open: [], blocked: "version", closed: `Grok ${version ?? "(unknown version)"} hasn't been checked with OpenComs yet, so its connected tools stay off` };
  // A refusal beats everything, so a tool that stays closed inside an open server is simply refused too.
  const starts = may.servers.flatMap((s) => [...new Set([s, spelled(s)])].map((n) => `${n}__`));
  const args = refuse([...allBut([...new Set(may.tools.flatMap(spellings))], starts), ...may.but.flatMap(spellings)]);
  if (args.join(" ").length > max) return { args: refuse(["*"]), open: [], blocked: "many", closed: "Too many connected tools are allowed for one command, so all of them stay off" };
  return { args, open, ...told };
}

const HOW = "Tool blocked. Turn it on in the OpenComs phone app, on Grok's page.";

/** What Grok is told, so it says at once that a tool is blocked instead of looking for a way around it for minutes. */
export function toolNote({ open, blocked, mixed }: Pick<ToolRules, "open" | "blocked" | "mixed">): string {
  const say = blocked === "version" ? "Connected tools are off until OpenComs supports this version of Grok." : blocked === "many" ? "Too many connected tools are on. Turn some off in the OpenComs phone app, on Grok's page." : HOW;
  return `Connected (MCP) tools: ${open.length ? `only these work here: ${open.join(", ")}. Every other one is blocked.` : "none work here, all are blocked."} When a request needs a blocked one, don't look for another way. Answer with this line, and name the tool or service if you know it: "${say}"${mixed ? ` Only for ${mixed.join(", ")}, answer with this line instead: "${mixed.join(", ")} is off because you can't be sure which server that is. Give it a name that no other server has, also not with a dash or underscore swapped."` : ""}`;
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

type Ask = (args: string[]) => Promise<{ code: number; stdout: string }>;

/** The servers grok has, without the ones from the person's account. */
export async function listGrokServers(ask: Ask): Promise<string[]> {
  const r = await ask(["inspect", "--json"]);
  if (r.code !== 0) throw new Error(`grok inspect failed (exit ${r.code})`);
  const servers = (JSON.parse(r.stdout) as { mcpServers?: { name?: unknown }[] }).mcpServers ?? [];
  return [...new Set(servers.map((s) => s.name).filter((n): n is string => typeof n === "string"))];
}

/**
 * The connected tools grok can list, as "server__tool". Servers from the person's account are in no list, so their
 * tools stay refused. A server that doesn't answer is left out.
 */
export async function listGrokTools(ask: Ask, log: (m: string) => void = () => {}): Promise<string[]> {
  const servers = await listGrokServers(ask);
  const mixed = twins(servers);
  if (mixed.length) log(`Grok can't tell these servers apart, so they aren't offered: ${mixed.join(", ")}`);
  const names = servers.filter((n) => isToolName(`${n}__x`) && !mixed.includes(n));
  const lists = await Promise.all(names.map(async (server) => {
    const l = await ask(["mcp", "list-tools", server]).catch(() => undefined);
    // "Tools for kb (16):", then "- kb_get (ref)" on each line
    if (l?.code === 0 && /^Tools for /m.test(l.stdout)) return [...l.stdout.matchAll(/^\s*- ([A-Za-z0-9_-]+)(?= \(|\s*$)/gm)].map((m) => `${server}__${m[1]}`);
    log(`Grok: ${server} didn't list its tools`);
    return undefined;
  }));
  if (names.length && lists.every((l) => !l)) throw new Error("no server answered");
  return [...new Set(lists.flatMap((l) => l ?? []))].filter(isToolName).sort();
}
