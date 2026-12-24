import { randomUUID } from "node:crypto";
import type { Adapter, AgentTurn } from "./types.js";
import { onPath, run } from "./spawn.js";
import { copilotAccount, grokAccount, GROK_ENV } from "../usage.js";
import type { CliOptions } from "./claude-code.js";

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
 */
export class CopilotAdapter implements Adapter {
  id = "copilot";
  kind = "copilot";
  name = "Copilot";
  characterId = "copilot";
  vendor = "copilot";
  auth = "subscription" as const;
  readonly sessions = new Map<string, string>();
  constructor(private o: CliOptions = {}) {}

  available() {
    return onPath(this.o.bin ?? "copilot");
  }

  async usage() {
    return (await copilotAccount())?.usage;
  }

  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void) {
    onStatus({ state: "thinking" });
    let sid = this.sessions.get(turn.thread);
    const first = !sid;
    if (!sid) {
      sid = randomUUID();
      this.sessions.set(turn.thread, sid);
    }
    const prompt = first ? `${turn.system}\n\n---\n\n${turn.text}` : turn.text;
    const r = await (this.o.runner ?? run)(this.o.bin ?? "copilot", ["-p", prompt, "-s", "--no-color", "--session-id", sid], { cwd: this.o.cwd, timeoutMs: this.o.timeoutMs, signal: turn.signal });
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
 * turns go into the prompt.
 */
export class GrokBuildAdapter implements Adapter {
  id = "grok-build";
  kind = "grok";
  name = "Grok";
  characterId = "grok";
  vendor = "grok";
  auth = "subscription" as const;
  constructor(private o: CliOptions & { model?: string } = {}) {}

  available() {
    return onPath(this.o.bin ?? "grok");
  }

  async usage() {
    return (await grokAccount())?.usage;
  }

  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void) {
    onStatus({ state: "thinking" });
    const recent = turn.history.slice(-8).map((m) => `${m.role === "user" ? "User" : "You"}: ${m.content}`).join("\n");
    const prompt = `${turn.system}\n\n${recent ? `Conversation so far:\n${recent}\n\n` : ""}User: ${turn.text}`;
    const args = ["-p", prompt];
    const model = this.o.model ?? process.env.GROK_BUILD_MODEL;
    if (model) args.push("-m", model);
    const r = await (this.o.runner ?? run)(this.o.bin ?? "grok", args, { cwd: this.o.cwd, env: GROK_ENV, timeoutMs: this.o.timeoutMs, signal: turn.signal });
    const out = r.stdout.trim();
    if (r.code !== 0 || !out) {
      const why = cliReason(r.stderr || out).slice(0, 300);
      throw new Error(/usage limit/i.test(why) ? `Grok says: ${why}` : `Grok failed (exit ${r.code}): ${why}`);
    }
    return out;
  }
}
