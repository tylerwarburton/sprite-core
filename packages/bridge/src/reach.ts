import { mkdirSync } from "node:fs";
import { readFile } from "node:fs/promises";
import { homedir } from "node:os";
import { dirname, join } from "node:path";
import { stripVTControlCharacters } from "node:util";
import { openBrowser } from "./accounts/chatgpt-auth.js";
import { noDesktop, onPath, run, start } from "./adapters/spawn.js";
import { writeWhole } from "./config.js";
import type { SetupVendor } from "./setup.js";

/** What these commands need from the computer, so that tests can stand in for it. */
export interface ReachWorld {
  has(cmd: string): Promise<boolean>;
  /** [input]: what to answer when it asks something */
  run(cmd: string, args: string[], input?: string): Promise<{ code: number | null; stdout: string; stderr: string }>;
  /** undefined when there is no such file */
  read(file: string): Promise<string | undefined>;
  write(file: string, text: string): void;
  copy(text: string): Promise<boolean>;
  open(url: string): void;
  /** no screen at all, not even one that is only seen from elsewhere */
  noDesktop(): boolean;
}

const NAME = "opencoms";

interface Tool {
  /** the agent's own id in `setup.*` */
  vendor: SetupVendor;
  cmd: string;
  name: string;
  /** its own commands, where it has them */
  add?: (url: string) => string[];
  remove?: string[];
  /** for one that asks questions and ends well whatever happened: the answers, and what it says when it worked */
  asks?: { add: string; added: RegExp; remove: string };
  /** its settings file, for what it has no command for */
  file?: () => string;
}

/** Tools that take a remote MCP server for every chat of theirs on this computer. */
const TOOLS: Tool[] = [
  // https://code.claude.com/docs/en/mcp
  { vendor: "claude", cmd: "claude", name: "Claude Code", add: (url) => ["mcp", "add", "--transport", "http", "--scope", "user", NAME, url], remove: ["mcp", "remove", "--scope", "user", NAME] },
  // https://learn.chatgpt.com/docs/extend/mcp (the ChatGPT desktop app shares it)
  { vendor: "chatgpt", cmd: "codex", name: "Codex and the ChatGPT desktop app", add: (url) => ["mcp", "add", NAME, "--url", url], remove: ["mcp", "remove", NAME] },
  // https://docs.grok.com/build/features/mcp-servers
  { vendor: "grok", cmd: "grok", name: "Grok Build", add: (url) => ["mcp", "add", "--transport", "http", NAME, url], remove: ["mcp", "remove", NAME] },
  // https://docs.github.com/en/copilot/how-tos/copilot-cli/customize-copilot/add-mcp-servers
  { vendor: "copilot", cmd: "copilot", name: "Copilot CLI", add: (url) => ["mcp", "add", "--transport", "http", NAME, url], remove: ["mcp", "remove", NAME] },
  // https://antigravity.google/docs/mcp/
  { vendor: "gemini", cmd: "agy", name: "Antigravity", add: (url) => ["mcp", "add", "--type", "http", NAME, url], remove: ["mcp", "remove", NAME] },
  // https://opencode.ai/docs/mcp-servers (adding again replaces it, and there is no command to remove one)
  { vendor: "opencode", cmd: "opencode", name: "OpenCode", add: (url) => ["mcp", "add", NAME, "--url", url], file: () => join(process.env.XDG_CONFIG_HOME ?? join(homedir(), ".config"), "opencode", "opencode.jsonc") },
  // https://www.kimi.com/code/docs/en/kimi-code-cli/customization/mcp.html
  { vendor: "kimi", cmd: "kimi", name: "Kimi Code", file: () => join(process.env.KIMI_CODE_HOME ?? join(homedir(), ".kimi-code"), "mcp.json") },
  // https://docs.openclaw.ai/tools/mcp
  { vendor: "openclaw", cmd: "openclaw", name: "OpenClaw", add: (url) => ["mcp", "add", NAME, "--transport", "streamable-http", "--url", url], remove: ["mcp", "unset", NAME] },
  // https://hermesagent.com/docs/user-guide/features/mcp. Tried with 0.19.0, whose questions are: is a key needed (no), use all tools (Enter: yes). Enter is no when it couldn't connect.
  { vendor: "hermes", cmd: "hermes", name: "Hermes Agent", add: (url) => ["mcp", "add", NAME, "--url", url], remove: ["mcp", "remove", NAME], asks: { add: "n\n\n", added: /Saved 'opencoms'(?!.*\(disabled\))/, remove: "\n" } },
];

/** Where the person adds the address by hand, because the vendor has no other way in. Grok Bot's is in its desktop app, which has no link. */
const PAGES = {
  claude: undefined, // filled in, see openPage
  chatgpt: "https://chatgpt.com/plugins",
  gemini: "https://gemini.google.com/",
  grok: null,
} as const;
export type PageVendor = keyof typeof PAGES;
export const PAGE_VENDORS = Object.keys(PAGES) as PageVendor[];

const realWorld: ReachWorld = {
  has: onPath,
  // From the home folder: some tools save to the project they are started in.
  run: (cmd, args, input) => run(cmd, args, { timeoutMs: 60_000, cwd: homedir(), input }),
  read: (file) => readFile(file, "utf8").catch((e: NodeJS.ErrnoException) => {
    if (e.code === "ENOENT") return undefined;
    throw e;
  }),
  write: (file, text) => {
    mkdirSync(dirname(file), { recursive: true });
    writeWhole(file, text);
  },
  copy,
  open: openBrowser,
  noDesktop,
};

export interface ReachResult { name: string; ok: boolean; line: string }

/** The tools on this computer that can do this. */
export async function reachTools(w: Pick<ReachWorld, "has"> = realWorld): Promise<{ vendor: SetupVendor; name: string }[]> {
  const here = await Promise.all(TOOLS.map((t) => w.has(t.cmd)));
  return TOOLS.filter((_, i) => here[i]).map(({ vendor, name }) => ({ vendor, name }));
}

/**
 * Lets the person's other chats on this computer message the phone, or stops that ([url] undefined). [only]: just this agent's.
 * Returns a line for each tool found. The address is a secret, so no line ever holds it.
 */
export async function setReach(url: string | undefined, w: ReachWorld = realWorld, only?: SetupVendor): Promise<ReachResult[]> {
  if (url !== undefined) checkAddress(url);
  const lines: ReachResult[] = [];
  for (const t of TOOLS) {
    if (only && t.vendor !== only) continue;
    if (!(await w.has(t.cmd))) continue;
    const done = (ok: boolean, what: string) => void lines.push({ name: t.name, ok, line: `${t.name}: ${what}` });
    try {
      // Also before adding: the address may have been replaced, and a second one of the same name is refused.
      let gone = false;
      if (t.remove) {
        const r = await w.run(t.cmd, t.remove, t.asks?.remove).catch((e: Error) => ({ code: 1, stdout: "", stderr: e.message }));
        // Each says in its own words that there was nothing to remove. Anything else, and it may still have the address.
        const said = `${r.stderr}\n${r.stdout}`.trim();
        gone = r.code === 0 && !(t.asks && /not found/i.test(said));
        if (!url && !gone && !/\bno\b.*\bserver\b|not found/i.test(said)) throw new Error(said);
      } else if (!url) gone = await inFile(t.file!(), undefined, w);
      if (!url) {
        done(true, gone ? "removed" : "wasn't connected");
        continue;
      }
      if (t.add) {
        const r = await w.run(t.cmd, t.add(url), t.asks?.add);
        if (t.asks && !t.asks.added.test(plain(r.stdout))) throw new Error(/✗ *(.+)/.exec(plain(r.stdout))?.[1] ?? r.stderr);
        if (r.code !== 0) throw new Error(r.stderr || r.stdout);
      } else await inFile(t.file!(), url, w);
      done(true, "connected");
    } catch (e) {
      const why = plain((e as Error).message).replaceAll(url ?? "\0", "<address>").trim().split("\n")[0]?.slice(0, 200);
      done(false, `couldn't ${url ? "connect" : "remove it"}${why ? ` (${why})` : ""}`);
    }
  }
  return lines;
}

const plain = (text: string) => stripVTControlCharacters(text);

/** Agents that can sign in get the address without the key, if the relay offers that (packages/relay, oauth.ts). */
export async function pageAddress(vendor: PageVendor, url: string, get: typeof fetch = fetch): Promise<string> {
  const m = /^(https?:\/\/[^/]+)\/mcp\/([^/]+)\/[^/]+$/.exec(url);
  if (!m || (vendor !== "claude" && vendor !== "chatgpt")) return url;
  const r = await get(`${m[1]}/.well-known/oauth-protected-resource/mcp/${m[2]}`, { signal: AbortSignal.timeout(5000) }).catch(() => null);
  return r?.ok ? `${m[1]}/mcp/${m[2]}` : url;
}

/** A phone that shows nothing gets tapped again: one tab is enough. */
const AGAIN_MS = 15_000;
const opened = new Map<PageVendor, number>();

/** Copies the address and opens the vendor's own page for it. Returns what didn't work, in plain words. */
export async function openPage(vendor: PageVendor, url: string, w: ReachWorld = realWorld): Promise<string | undefined> {
  checkAddress(url);
  if (Date.now() - (opened.get(vendor) ?? 0) < AGAIN_MS) return undefined;
  if (w.noDesktop()) return "Nobody can open a page on this computer: it has no desktop.";
  opened.set(vendor, Date.now());
  if (vendor === "claude") {
    // https://claude.com/docs/connectors/building/directory-vs-custom
    w.open(`https://claude.ai/customize/connectors?modal=add-custom-connector&connectorName=OpenComs&connectorUrl=${encodeURIComponent(url)}`);
    return undefined;
  }
  if (!(await w.copy(url))) return "This computer couldn't copy the address. Copy it on the phone instead.";
  const page = PAGES[vendor];
  if (page) w.open(page);
  return undefined;
}

/** It goes to other programs as an argument, so it must be what it says it is. */
function checkAddress(url: string) {
  if (!/^https?:\/\/[\w.:[\]-]+\/[\w./~-]+$/.test(url)) throw new Error("the relay sent something that isn't an address");
}

/** Adds our entry to a tool's settings file or takes it out, and leaves the rest as it is. Was it there? */
async function inFile(file: string, url: string | undefined, w: ReachWorld): Promise<boolean> {
  const text = await w.read(file);
  if (text === undefined && !url) return false;
  if (!url && !text!.includes(`"${NAME}"`)) return false;
  let all: Record<string, unknown>;
  try {
    all = JSON.parse(text?.trim() || "{}") as Record<string, unknown>;
  } catch {
    // With comments in it, writing it again would lose them.
    throw new Error(url ? `add "${NAME}" to ${file} yourself` : `take "${NAME}" out of ${file} yourself`);
  }
  const key = file.endsWith("mcp.json") ? "mcpServers" : "mcp";
  const servers = { ...(all[key] as Record<string, unknown> | undefined) };
  const had = NAME in servers;
  if (!url && !had) throw new Error(`take "${NAME}" out of ${file} yourself`);
  if (url) servers[NAME] = { url };
  else delete servers[NAME];
  w.write(file, JSON.stringify({ ...all, [key]: servers }, null, 2) + "\n");
  return had;
}

/** To the clipboard, through stdin: a command line can be read by other programs. */
async function copy(text: string): Promise<boolean> {
  const tools: [string, string[]][] = process.platform === "win32" ? [["clip", []]] : process.platform === "darwin" ? [["pbcopy", []]] : [["wl-copy", []], ["xclip", ["-selection", "clipboard"]]];
  for (const [cmd, args] of tools) {
    if (!(await onPath(cmd))) continue;
    const ok = await new Promise<boolean>((done) => {
      const child = start(cmd, args);
      // xclip stays behind to hand the text out, so its going away is what counts, not its output ending.
      child.on("error", () => done(false)).on("exit", (code) => done(code === 0));
      child.stdin.on("error", () => {}).end(text);
    });
    if (ok) return true;
  }
  return false;
}
