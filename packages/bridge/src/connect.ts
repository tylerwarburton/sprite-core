import { randomBytes } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, realpathSync, renameSync, rmSync, statSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join } from "node:path";
import { applyEdits, modify, parse, type JSONPath } from "jsonc-parser";
import { printed } from "./connections.js";
import type { run } from "./adapters/spawn.js";

/**
 * Adding, switching and removing a server in an agent's own settings (SPEC.md §3, `connections`), so it is there
 * outside OpenComs too. Each agent's own command does it where it has one that needs no answers.
 *
 * What may hold a key never goes into a command, where other programs on the computer could read it. The command gets a
 * stand-in, and the real value replaces that in the settings file the agent keeps in clear text anyway.
 *
 * Tried on Dec 30 2026 with the versions in connections.ts.
 */
export interface NewServer { name: string; url: string; key?: string; header?: string }
export type Change = ({ action: "add" } & NewServer) | { action: "switch"; name: string; on: boolean } | { action: "remove"; name: string };
export type Changer = (c: Change) => Promise<void>;

type Runner = typeof run;
type Swap = [standIn: string, real: string];

/** The header a key goes in. */
export const headerOf = (s: NewServer): [string, string] | undefined => (s.key ? [s.header ?? "Authorization", s.header ? s.key : `Bearer ${s.key}`] : undefined);
const headersOf = (s: NewServer) => {
  const h = headerOf(s);
  return h ? { headers: { [h[0]]: h[1] } } : {};
};

/** The address after the host can hold a key as well. */
function disguised(s: NewServer): { url: string; header?: [string, string]; swaps: Swap[] } {
  const swaps: Swap[] = [];
  const hide = (real: string) => {
    const standIn = `opencoms${randomBytes(12).toString("hex")}`;
    swaps.push([standIn, real]);
    return standIn;
  };
  const at = /^https?:\/\/[^/?]+\/?/i.exec(s.url)?.[0] ?? "";
  const rest = s.url.slice(at.length);
  const h = headerOf(s);
  return { url: rest ? at + hide(rest) : s.url, ...(h ? { header: [h[0], hide(h[1])] as [string, string] } : {}), swaps };
}

/** Whole or not at all, with the same rights as before: these files hold keys. */
function save(path: string, text: string) {
  const real = existsSync(path) ? realpathSync(path) : path;
  const mode = existsSync(real) ? statSync(real).mode & 0o777 : 0o600;
  mkdirSync(dirname(real), { recursive: true });
  const next = `${real}.${randomBytes(6).toString("hex")}`;
  try {
    writeFileSync(next, text, { mode });
    renameSync(next, real);
  } catch (e) {
    rmSync(next, { force: true });
    throw new Error(`its settings couldn't be saved (${(e as NodeJS.ErrnoException).code})`);
  }
}

const inQuotes = (s: string) => JSON.stringify(s).slice(1, -1);

/** Put the real values where the agent's command wrote the stand-ins. */
function reveal(files: string[], swaps: Swap[], write = inQuotes) {
  if (!swaps.length) return;
  for (const f of files.filter((f) => existsSync(f))) {
    let text = readFileSync(f, "utf8");
    if (!swaps.every(([standIn]) => text.includes(standIn))) continue;
    for (const [standIn, real] of swaps) text = text.split(standIn).join(write(real));
    return save(f, text);
  }
  throw new Error("its settings aren't where they were expected");
}

interface Program {
  bin: string;
  add: (name: string, url: string, header?: [string, string]) => string[];
  switch?: (name: string, on: boolean) => string[];
  remove: (name: string) => string[];
  /** where `add` may write */
  files: () => string[];
  /** its settings aren't JSON or TOML */
  write?: (s: string) => string;
  /** something it needs before it uses the change */
  after?: string[];
}

function byCommand(p: Program, o: { bin?: string; cwd?: string; runner?: Runner; env?: Record<string, string> } = {}): Changer {
  const call = (args: string[]) => printed(o.bin ?? p.bin, args, o).catch(() => {
    // Its arguments don't belong in a log.
    throw new Error(`${p.bin} refused it`);
  });
  return async (c) => {
    if (c.action === "add") {
      const d = disguised(c);
      await call(p.add(c.name, d.url, d.header));
      try {
        reveal(p.files(), d.swaps, p.write);
      } catch (e) {
        await call(p.remove(c.name)).catch(() => {});
        throw e;
      }
    } else if (c.action === "remove") await call(p.remove(c.name));
    else if (p.switch) await call(p.switch(c.name, c.on));
    else throw new Error("it has no switch");
    if (p.after) await call(p.after).catch(() => {});
  };
}

const at = (...p: string[]) => join(homedir(), ...p);
const line = (sep: string) => (h?: [string, string]) => (h ? ["--header", h.join(sep)] : []);

export const changeCopilot = (o?: Parameters<typeof byCommand>[1]) =>
  byCommand({
    bin: "copilot",
    add: (name, url, h) => ["mcp", "add", "--transport", "http", ...line(": ")(h), name, url],
    switch: (name, on) => ["mcp", on ? "enable" : "disable", name],
    remove: (name) => ["mcp", "remove", name],
    files: () => [join(process.env.COPILOT_HOME || at(".copilot"), "mcp-config.json")],
  }, o);

export const changeGemini = (o?: Parameters<typeof byCommand>[1]) =>
  byCommand({
    bin: "agy",
    add: (name, url, h) => ["mcp", "add", "--type", "http", ...line(": ")(h), name, url],
    switch: (name, on) => ["mcp", on ? "enable" : "disable", name],
    remove: (name) => ["mcp", "remove", name],
    files: () => [at(".gemini", "config", "mcp_config.json")],
  }, o);

export const grokConfig = () => join(process.env.GROK_HOME || at(".grok"), "config.toml");
/** Without a switch: OpenComs has its own for what Grok may use. */
export const changeGrok = (o?: Parameters<typeof byCommand>[1]) =>
  byCommand({
    bin: "grok",
    add: (name, url, h) => ["mcp", "add", "--scope", "user", "--transport", "http", ...line(": ")(h), name, url],
    remove: (name) => ["mcp", "remove", "--scope", "user", name],
    files: () => [grokConfig()],
  }, o);

export const changeOpenClaw = (runner?: Runner) =>
  byCommand({
    bin: "openclaw",
    add: (name, url, h) => ["mcp", "add", name, "--url", url, "--transport", "streamable-http", "--no-probe", ...line("=")(h)],
    switch: (name, on) => ["mcp", "configure", name, on ? "--enable" : "--disable"],
    remove: (name) => ["mcp", "unset", name],
    files: () => [process.env.OPENCLAW_CONFIG_PATH || join(process.env.OPENCLAW_STATE_DIR || at(".openclaw"), "openclaw.json")],
    after: ["mcp", "reload"],
  }, { runner });

/** `hermes mcp add` asks questions, so its settings are set one by one. It reads them when it starts. */
export function changeHermes(runner?: Runner): Changer {
  const file = () => join(process.env.HERMES_HOME || at(".hermes"), "config.yaml");
  const call = (args: string[], input?: string) => printed("hermes", args, { runner, input }).catch(() => {
    throw new Error("hermes refused it");
  });
  return async (c) => {
    if (c.action === "switch") return void (await call(["config", "set", `mcp_servers.${c.name}.enabled`, String(c.on)]));
    if (c.action === "remove") return void (await call(["mcp", "remove", c.name], "y\n"));
    const d = disguised(c);
    // Its file has no quotes around them, and there these mean something else.
    if (d.swaps.some(([, real]) => /: | #|:$/.test(real))) throw new Error("its settings can't hold that key");
    try {
      await call(["config", "set", `mcp_servers.${c.name}.url`, d.url]);
      if (d.header) await call(["config", "set", `mcp_servers.${c.name}.headers.${d.header[0]}`, d.header[1]]);
      reveal([file()], d.swaps, (s) => s);
    } catch (e) {
      await call(["mcp", "remove", c.name], "y\n").catch(() => {});
      throw e;
    }
  };
}

/** One value in a settings file. Comments and everything else in it stay as they are. */
function edit(file: string, path: JSONPath, value: unknown) {
  const text = existsSync(file) ? readFileSync(file, "utf8") : "{}\n";
  const errors: [] = [];
  parse(text, errors, { allowTrailingComma: true });
  if (errors.length) throw new Error("its settings can't be read");
  save(file, applyEdits(text, modify(text, path, value, { formattingOptions: { insertSpaces: true, tabSize: 2 } })));
}

/** The servers a settings file has under `key`. */
export function serversIn(file: string, key: string): Record<string, any> {
  try {
    const found = parse(readFileSync(file, "utf8"), [], { allowTrailingComma: true })?.[key];
    return found && typeof found === "object" ? found : {};
  } catch {
    return {};
  }
}

const has = (file: string, key: string, name: string) => Object.hasOwn(serversIn(file, key), name);

/** Kimi Code has no command for it. */
export const kimiFile = () => join(process.env.KIMI_CODE_HOME || at(".kimi-code"), "mcp.json");
export const changeKimi = (file = kimiFile()): Changer => async (c) => {
  if (c.action === "add") return edit(file, ["mcpServers", c.name], { url: c.url, ...headersOf(c) });
  if (!has(file, "mcpServers", c.name)) throw new Error("it isn't in its settings");
  edit(file, ["mcpServers", c.name, ...(c.action === "switch" ? ["enabled"] : [])], c.action === "switch" ? c.on : undefined);
};

/** OpenCode's command only adds. Its later versions write "disabled" instead of "enabled", and both read both. */
export const openCodeFiles = (dir = join(process.env.XDG_CONFIG_HOME || at(".config"), "opencode")) => ["opencode.jsonc", "opencode.json", "config.json"].map((f) => join(dir, f));
export const changeOpenCode = (files = openCodeFiles()): Changer => async (c) => {
  if (c.action === "add") return edit(files.find((f) => existsSync(f)) ?? files[1]!, ["mcp", c.name], { type: "remote", url: c.url, ...headersOf(c) });
  const mine = files.filter((f) => has(f, "mcp", c.name));
  if (!mine.length) throw new Error("it isn't in its settings");
  for (const f of mine) {
    if (c.action === "remove") edit(f, ["mcp", c.name], undefined);
    else {
      if (serversIn(f, "mcp")[c.name].disabled !== undefined) edit(f, ["mcp", c.name, "disabled"], undefined);
      edit(f, ["mcp", c.name, "enabled"], c.on);
    }
  }
};
