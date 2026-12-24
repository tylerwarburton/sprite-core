import { randomUUID } from "node:crypto";
import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { configDir } from "../config.js";
import { askGrokModels, copilotModels } from "../model-lists.js";
import type { Adapter, AgentTurn } from "./types.js";
import { onPath, run } from "./spawn.js";
import { copilotAccount, grokAccount, GROK_ENV, GROK_NO_MCP } from "../usage.js";
import type { CliOptions } from "./claude-code.js";
import { grokVersion, listGrokTools, toolNote, toolRules } from "./grok-tools.js";

/**
 * GitHub's answer when the account may not use Copilot CLI: no plan, the CLI
 * switched off, or an organization's rule. It doesn't say which. The person is
 * signed in, so signing in again doesn't help.
 */
export const COPILOT_BLOCKED = "GitHub doesn't let this account use Copilot CLI. Check the plan and Copilot CLI in your Copilot settings: https://github.com/settings/copilot";
const blocked = (output: string) => /denied by (copilot )?policy|not authorized to use this copilot feature/i.test(output);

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
 * Tools that need approval are denied in non-interactive mode, so it chats and
 * reads but doesn't change files unless the person configures allow rules.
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
  constructor(private o: CliOptions & { instructionsDir?: string } = {}) {}

  private instructions(system: string): Record<string, string> {
    const dir = this.o.instructionsDir ?? join(configDir(), "copilot");
    if (this.told !== system) {
      // Copilot 1.0.129 ignores an AGENTS.md in such a folder, whatever its docs say. This file works.
      const files = join(dir, ".github", "instructions");
      mkdirSync(files, { recursive: true });
      writeFileSync(join(files, "opencoms.instructions.md"), `---\napplyTo: "**"\n---\n${system}\n`);
      this.told = system;
    }
    return { COPILOT_CUSTOM_INSTRUCTIONS_DIRS: [process.env.COPILOT_CUSTOM_INSTRUCTIONS_DIRS, dir].filter(Boolean).join(",") };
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

  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void) {
    onStatus({ state: "thinking" });
    let sid = this.sessions.get(turn.thread);
    const first = !sid;
    if (!sid) {
      sid = randomUUID();
      this.sessions.set(turn.thread, sid);
    }
    const c = this.choice?.() ?? {};
    const args = ["-p", turn.text, "-s", "--no-color", "--session-id", sid, ...(c.model ? ["--model", c.model] : []), ...(c.effort ? ["--reasoning-effort", c.effort] : [])];
    const r = await (this.o.runner ?? run)(this.o.bin ?? "copilot", args, { cwd: this.o.cwd, env: this.instructions(turn.system), timeoutMs: this.o.timeoutMs, signal: turn.signal });
    const out = r.stdout.trim();
    if (r.code !== 0 || !out) {
      if (first) this.sessions.delete(turn.thread);
      if (blocked(r.stderr + out)) throw new Error(COPILOT_BLOCKED);
      throw new Error(`Copilot failed (exit ${r.code}): ${cliReason(r.stderr || out).slice(0, 300)}`);
    }
    return out;
  }
}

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
  private said?: string;
  choice?: Adapter["choice"];
  constructor(private o: CliOptions & { model?: string; version?: () => Promise<string | undefined>; log?: (m: string) => void } = {}) {}

  available() {
    return onPath(this.o.bin ?? "grok");
  }

  async usage() {
    return (await grokAccount())?.usage;
  }

  models() {
    return askGrokModels(this.o.bin);
  }

  private async rules() {
    const allowed = this.allowedTools?.() ?? [];
    return toolRules(allowed, allowed.length ? await (this.o.version ?? (() => grokVersion(this.o.bin)))() : undefined);
  }

  listTools() {
    return listGrokTools((args) => (this.o.runner ?? run)(this.o.bin ?? "grok", args, { cwd: this.o.cwd, env: GROK_ENV, timeoutMs: 40_000 }), this.o.log ?? console.log);
  }

  async toolsBlocked() {
    return (await this.rules()).blocked;
  }

  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void) {
    onStatus({ state: "thinking" });
    const recent = turn.history.slice(-8).map((m) => `${m.role === "user" ? "User" : "You"}: ${m.content}`).join("\n");
    const prompt = `${recent ? `Conversation so far:\n${recent}\n\n` : ""}User: ${turn.text}`;
    const tools = await this.rules();
    if (tools.closed && tools.closed !== this.said) (this.o.log ?? console.log)((this.said = tools.closed));
    const args = ["-p", prompt, "--rules", `${turn.system}\n\n${toolNote(tools)}`, ...tools.args];
    const c = this.choice?.() ?? {};
    const model = c.model ?? this.o.model ?? process.env.GROK_BUILD_MODEL;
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
