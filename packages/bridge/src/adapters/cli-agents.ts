import { randomUUID } from "node:crypto";
import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { configDir } from "../config.js";
import { askGrokModels, copilotModels } from "../model-lists.js";
import { AcpTalker, soFar } from "./acp.js";
import type { Adapter, AgentConnection, AgentMode, AgentTurn } from "./types.js";
import { onPath, run } from "./spawn.js";
import { copilotAccount, grokAccount, GROK_ENV, GROK_NO_MCP } from "../usage.js";
import type { CliOptions } from "./claude-code.js";
import { type Change, changeCopilot, changeGrok } from "../connect.js";
import { copilotConnections, printed } from "../connections.js";
import { grokOffers, onlyLooks } from "./grok-offers.js";
import { grokVersion, listGrokServers, listGrokTools, needsServers, toolNote, NO_ACTING, NO_ACTING_NOTE, toolRules } from "./grok-tools.js";

/**
 * GitHub's answer when the account may not use Copilot CLI: no plan, the CLI
 * switched off, or an organization's rule. It doesn't say which. The person is
 * signed in, so signing in again doesn't help.
 */
export const COPILOT_BLOCKED = "GitHub doesn't let this account use Copilot CLI. Check the plan and Copilot CLI in your Copilot settings: https://github.com/settings/copilot";
/** The switch is off, but this grok could change things all the same. */
export const CANT_HOLD = "OpenComs can't keep this version of Grok from changing things on your computer yet. Update OpenComs, or allow it on Grok's page.";
const blocked = (output: string) => /denied by (copilot )?policy|not authorized to use this copilot feature/i.test(output);

/** Set to true it would allow everything in every mode, also where Copilot itself says it asks. Empty turns it off. */
const COPILOT_ENV = { COPILOT_ALLOW_ALL: "" };
/** `copilot -p` can't ask. What the person or GitHub's check would have to allow doesn't happen. */
const COPILOT_MODE: Record<AgentMode, string[]> = { ask: [], auto: ["--assisted-approval"], full: ["--allow-all"] };

/** The tool's own reason, without the startup lines some print before it. */
export function cliReason(output: string): string {
  const lines = output.replace(/\x1b\[[0-9;?]*[A-Za-z]/g, "").split(/\r?\n/).map((l) => l.trim());
  const at = lines.findLastIndex((l) => /^error: ./i.test(l));
  return (at < 0 ? lines : [lines[at]!.slice(6).trim(), ...lines.slice(at + 1)]).filter(Boolean).join("\n");
}

/**
 * GitHub Copilot CLI (`copilot -p`), signed in with the person's own GitHub
 * Copilot plan (`copilot login`). One Copilot session per OpenComs thread via
 * `--session-id <uuid>` (new UUID starts a session, same UUID resumes it).
 *
 * With a phone that can answer, OpenComs talks to it as an editor does
 * (`copilot --acp`): `-p` can't stop to ask, so there what needs an OK is
 * refused. If this copilot can't do that, each message runs `copilot -p`.
 *
 * It has no option for instructions. Its documented way to add some for one run
 * is a folder named in COPILOT_CUSTOM_INSTRUCTIONS_DIRS, so OpenComs keeps one
 * of its own. The person's instructions still count, and their files stay as
 * they are. Copilot reads the folder again for each message.
 */
export class CopilotAdapter implements Adapter {
  id = "copilot";
  kind = "copilot";
  name = "Copilot";
  characterId = "copilot";
  vendor = "copilot";
  auth = "subscription" as const;
  readonly sessions = new Map<string, string>();
  private told?: string;
  choice?: Adapter["choice"];
  askFirst?: Adapter["askFirst"];
  mode?: Adapter["mode"];
  onModeRefused?: Adapter["onModeRefused"];
  private talker?: AcpTalker;
  constructor(private o: CliOptions & { instructionsDir?: string; idleMs?: number } = {}) {}

  offers(): AgentMode[] {
    return ["ask", "auto", "full"];
  }

  /** Someone who set this up to run without questions keeps that until they choose. */
  ownMode() {
    return /^\s*(true|1|yes|on|y)\s*$/i.test(process.env.COPILOT_ALLOW_ALL ?? "") ? ("full" as const) : undefined;
  }

  close() {
    this.talker?.close();
  }

  /** Its own names for the modes are Manual, Assisted and Allow All. */
  private talk() {
    return (this.talker ??= new AcpTalker({
      name: this.name, bin: this.o.bin ?? "copilot", cwd: this.o.cwd, timeoutMs: this.o.timeoutMs, idleMs: this.o.idleMs,
      args: ["--acp"],
      env: { ...COPILOT_ENV, ...this.dirs() },
      modeOption: { id: "allow_all", values: { ask: "off", auto: "auto", full: "on" } },
      instruct: (system) => this.instruct(system),
    }, this));
  }

  private get dir() {
    return this.o.instructionsDir ?? join(configDir(), "copilot");
  }

  private dirs() {
    return { COPILOT_CUSTOM_INSTRUCTIONS_DIRS: [process.env.COPILOT_CUSTOM_INSTRUCTIONS_DIRS, this.dir].filter(Boolean).join(",") };
  }

  private instruct(system: string) {
    if (this.told === system) return;
    // Copilot 1.0.129 ignores an AGENTS.md in such a folder, whatever its docs say. This file works.
    const files = join(this.dir, ".github", "instructions");
    mkdirSync(files, { recursive: true });
    writeFileSync(join(files, "opencoms.instructions.md"), `---\napplyTo: "**"\n---\n${system}\n`);
    this.told = system;
  }

  available() {
    return onPath(this.o.bin ?? "copilot");
  }

  async usage() {
    return (await copilotAccount())?.usage;
  }

  models() {
    return copilotModels(this.o.bin);
  }

  async connections() {
    return copilotConnections(await printed(this.o.bin ?? "copilot", ["mcp", "list", "--json"], { runner: this.o.runner, cwd: this.o.cwd, env: COPILOT_ENV }));
  }

  async changeConnection(c: Change) {
    await changeCopilot({ bin: this.o.bin, runner: this.o.runner, cwd: this.o.cwd, env: COPILOT_ENV })(c);
    this.talker?.renew();
  }

  async send(turn: AgentTurn, onStatus: Parameters<Adapter["send"]>[1]): Promise<string> {
    onStatus({ state: "thinking" });
    // Without a phone to ask, or with a test runner, there is nothing to gain.
    if (this.askFirst && !this.o.runner) {
      const said = await this.talk().send(turn, turn.system, onStatus).catch((e: Error) => {
        throw blocked(e.message) ? new Error(COPILOT_BLOCKED) : e;
      });
      if (said !== undefined) return said;
    }
    this.instruct(turn.system);
    const mode = this.mode?.() ?? "ask";
    let sid = this.sessions.get(turn.thread);
    const first = !sid;
    if (!sid) {
      sid = randomUUID();
      this.sessions.set(turn.thread, sid);
    }
    const c = this.choice?.() ?? {};
    const args = ["-p", turn.text, "-s", "--no-color", "--session-id", sid, ...COPILOT_MODE[mode], ...(c.model ? ["--model", c.model] : []), ...(c.effort ? ["--reasoning-effort", c.effort] : [])];
    const r = await (this.o.runner ?? run)(this.o.bin ?? "copilot", args, { cwd: this.o.cwd, env: { ...COPILOT_ENV, ...this.dirs() }, timeoutMs: this.o.timeoutMs, signal: turn.signal });
    const out = r.stdout.trim();
    if (r.code !== 0 || !out) {
      if (first) this.sessions.delete(turn.thread);
      if (blocked(r.stderr + out)) throw new Error(COPILOT_BLOCKED);
      if (mode === "auto" && /unknown (option|argument)/i.test(r.stderr) && this.onModeRefused) {
        this.onModeRefused(mode); // an older one; from now on the mode is ask
        return this.send(turn, onStatus);
      }
      throw new Error(`Copilot failed (exit ${r.code}): ${cliReason(r.stderr || out).slice(0, 300)}`);
    }
    return out;
  }
}

const SERVERS_MS = 10 * 60_000;

/**
 * xAI Grok Build CLI (`grok -p`), signed in with the person's own Grok or
 * Cursor plan (`grok login`). Headless runs don't keep a session, so recent
 * turns go into the prompt. `--rules` adds to its own instructions.
 */
export class GrokBuildAdapter implements Adapter {
  id = "grok-build";
  kind = "grok";
  name = "Grok";
  characterId = "grok";
  vendor = "grok";
  auth = "subscription" as const;
  allowedTools?: () => string[];
  mayAct?: () => boolean;
  private said?: string;
  choice?: Adapter["choice"];
  constructor(private o: CliOptions & { model?: string; version?: () => Promise<string | undefined>; offers?: () => Promise<string[] | undefined>; log?: (m: string) => void } = {}) {}

  available() {
    return onPath(this.o.bin ?? "grok");
  }

  async usage() {
    return (await grokAccount())?.usage;
  }

  models() {
    return askGrokModels(this.o.bin);
  }

  /** Its own instructions don't name it. Without a choice, its settings decide, and it doesn't say. */
  async runs() {
    return this.choice?.().model ?? this.o.model ?? process.env.GROK_BUILD_MODEL;
  }

  private async rules() {
    const allowed = this.allowedTools?.() ?? [];
    if (!allowed.length) return toolRules([], undefined);
    const [version, servers] = await Promise.all([(this.o.version ?? (() => grokVersion(this.o.bin)))(), needsServers(allowed) ? this.servers() : []]);
    return toolRules(allowed, version, servers);
  }

  private ask = (args: string[], timeoutMs = 40_000) => (this.o.runner ?? run)(this.o.bin ?? "grok", args, { cwd: this.o.cwd, env: GROK_ENV, timeoutMs });
  private known?: { at: number; names: string[] };

  /** Asking takes about 0.3 s, so not before every message. */
  private async servers(): Promise<string[] | null> {
    if (this.known && Date.now() - this.known.at < SERVERS_MS) return this.known.names;
    const names = await listGrokServers((args) => this.ask(args, 10_000)).catch((e: Error) => {
      (this.o.log ?? console.log)(`Grok: couldn't list its servers: ${e.message}`);
      return null;
    });
    if (names) this.known = { at: Date.now(), names };
    return names;
  }

  private looked = new Map<string, Promise<boolean>>();

  /** With the switch off, is there really nothing left that could change something? Looked at once for each version. */
  private async held() {
    const { bin = "grok", runner = run, log = console.log } = this.o;
    const version = await (this.o.version ?? (() => grokVersion(bin)))();
    const key = version ?? "";
    let ok = this.looked.get(key);
    if (!ok) this.looked.set(key, (ok = onlyLooks(version, this.o.offers ?? (() => grokOffers(runner, bin, NO_ACTING)), log)));
    if (!(await ok)) this.looked.delete(key); // it may have been a bad moment
    return ok;
  }

  listTools() {
    this.known = undefined; // the person may just have renamed one
    this.found = undefined;
    return listGrokTools((args) => this.ask(args), this.o.log ?? console.log, (c) => (this.found = c));
  }

  private found?: AgentConnection[];

  /** Known from looking up its tools. */
  async connections() {
    if (!this.found) throw new Error("grok didn't list its servers");
    return this.found;
  }

  changeConnection(c: Change) {
    return changeGrok({ bin: this.o.bin, runner: this.o.runner, cwd: this.o.cwd, env: GROK_ENV })(c);
  }

  async toolsBlocked() {
    return (await this.rules()).blocked;
  }

  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void) {
    onStatus({ state: "thinking" });
    const prompt = `${soFar(turn.history)}User: ${turn.text}`;
    const tools = await this.rules();
    if (tools.closed && tools.closed !== this.said) (this.o.log ?? console.log)((this.said = tools.closed));
    const acts = !!this.mayAct?.();
    // The test message when linking comes from OpenComs itself, and then there is no switch yet.
    if (this.mayAct && !acts && !(await this.held())) throw new Error(CANT_HOLD);
    const rules = [turn.system, ...(acts ? [] : [NO_ACTING_NOTE]), toolNote(tools)].join("\n\n");
    const args = ["-p", prompt, "--rules", rules, ...(acts ? [] : NO_ACTING), ...tools.args];
    const c = this.choice?.() ?? {};
    const model = await this.runs();
    if (model) args.push("-m", model);
    if (c.effort) args.push("--reasoning-effort", c.effort);
    const r = await (this.o.runner ?? run)(this.o.bin ?? "grok", args, { cwd: this.o.cwd, env: tools.open.length ? GROK_ENV : { ...GROK_ENV, ...GROK_NO_MCP }, timeoutMs: this.o.timeoutMs, signal: turn.signal });
    const out = r.stdout.trim();
    if (r.code !== 0 || !out) {
      const why = cliReason(r.stderr || out).slice(0, 300);
      throw new Error(/usage limit/i.test(why) ? `Grok says: ${why}` : `Grok failed (exit ${r.code}): ${why}`);
    }
    return out;
  }
}
