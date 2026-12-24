import { randomUUID } from "node:crypto";
import type { Adapter, AgentTurn } from "./types.js";
import { onPath, run } from "./spawn.js";
import { copilotAccount } from "../usage.js";
import type { CliOptions } from "./claude-code.js";

/**
 * GitHub's answer when the account may not use Copilot CLI: no plan, the CLI
 * switched off, or an organization's rule. It doesn't say which. The person is
 * signed in, so signing in again doesn't help.
 */
export const COPILOT_BLOCKED = "GitHub doesn't let this account use Copilot CLI. Check the plan and Copilot CLI in your Copilot settings: https://github.com/settings/copilot";
const blocked = (output: string) => /denied by (copilot )?policy|not authorized to use this copilot feature/i.test(output);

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
      throw new Error(`Copilot failed (exit ${r.code}): ${(r.stderr || out).slice(0, 300)}`);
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

  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void) {
    onStatus({ state: "thinking" });
    const recent = turn.history.slice(-8).map((m) => `${m.role === "user" ? "User" : "You"}: ${m.content}`).join("\n");
    const prompt = `${turn.system}\n\n${recent ? `Conversation so far:\n${recent}\n\n` : ""}User: ${turn.text}`;
    const args = ["-p", prompt];
    const model = this.o.model ?? process.env.GROK_BUILD_MODEL;
    if (model) args.push("-m", model);
    const r = await (this.o.runner ?? run)(this.o.bin ?? "grok", args, { cwd: this.o.cwd, timeoutMs: this.o.timeoutMs, signal: turn.signal });
    const out = r.stdout.trim();
    if (r.code !== 0 || !out) throw new Error(`Grok failed (exit ${r.code}): ${(r.stderr || out).slice(0, 300)}`);
    return out;
  }
}
