import { statSync } from "node:fs";
import { run, which } from "./spawn.js";

/**
 * Which connected (MCP) tools Grok may use when OpenComs runs it.
 *
 * `grok -p` can't stop to ask, and uses connected tools without asking. Seen with one that reads; ones that send, pay
 * or delete are taken to run the same way. It loads the servers in the person's Claude and Cursor settings, plus ones
 * from their account that no list shows. So everything is refused except the tools the person allowed, by exact name.
 *
 * Checked with grok 2.0.25 on Windows, Dec 24 2026: `--permission-mode dontAsk` holds nothing back, a refusal beats
 * every `--allow`, and refusals understand [!abc] and *. So the refusals together have to match every other name.
 */

/** "server__tool", as Grok names it. Anything else could change what a pattern means. */
export const isToolName = (s: unknown): s is string => typeof s === "string" && s.length <= 128 && /^[A-Za-z0-9][A-Za-z0-9-]*(_[A-Za-z0-9-]+)*__[A-Za-z0-9_-]+$/.test(s);

/** Patterns that together match every name except the ones in `allowed`. */
export function allBut(allowed: string[]): string[] {
  if (!allowed.length) return ["*"];
  const names = new Set(allowed);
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
  for (const name of names) if (!next.has(name)) out.push(`${name}?*`);
  return out;
}

/** Windows allows 32,767 characters for a whole command, and the message needs its share. */
const MAX_CHARS = 12_000;

/** 2.0.25 was tried. Its later 2.0 fixes count too; 2.1 could read patterns differently. */
const checked = (version = "") => Number(/^2\.0\.(\d+)$/.exec(version)?.[1] ?? 0) >= 25;

export interface ToolRules { args: string[]; /** what stays open */ open: string[]; /** why less is open than the person allowed */ closed?: string }

/** `version`: which grok this is. Only one whose patterns were checked gets anything opened. */
export function toolRules(allowed: string[], version: string | undefined): ToolRules {
  const refuse = (patterns: string[]) => patterns.flatMap((p) => ["--deny", `MCPTool(${p})`]);
  const open = [...new Set(allowed.filter(isToolName))].sort();
  if (!open.length) return { args: refuse(["*"]), open: [] };
  if (!checked(version)) return { args: refuse(["*"]), open: [], closed: `Grok ${version ?? "(unknown version)"} hasn't been checked with OpenComs yet, so its connected tools stay off` };
  const args = refuse(allBut(open));
  if (args.join(" ").length > MAX_CHARS) return { args: refuse(["*"]), open: [], closed: "Too many connected tools are allowed for one command, so all of them stay off" };
  return { args, open };
}

/** What Grok is told, so it doesn't spend minutes looking for a tool it can't use. */
export const toolNote = (open: string[]) =>
  `Connected (MCP) tools: ${open.length ? `only these work here: ${open.join(", ")}. Every other one is refused.` : "none work here."} If you need one that is refused, say so right away and don't look for another way.`;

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
