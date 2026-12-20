import type { Adapter, AgentTurn } from "./types.js";
import { onPath, run, type RunResult } from "./spawn.js";

export interface CliOptions { cwd?: string; bin?: string; timeoutMs?: number; runner?: typeof run }

/**
 * Claude Code in headless mode (`claude -p`), using the person's own Claude
 * Code login (their Pro/Max plan). This is the path Anthropic allows: the
 * unmodified `claude` binary, signed in by the person through Anthropic's own
 * flow (`claude auth login`). OpenComs never touches Claude credentials. One Claude Code session per OpenComs thread (`--resume`).
 * Channels (push into a live session) is planned as the preferred path (spike V2).
 */
export class ClaudeCodeAdapter implements Adapter {
  id = "claude-code";
  kind = "claude";
  name = "Claude Code";
  characterId = "claude-code";
  vendor = "claude";
  auth = "subscription" as const;
  private sessions = new Map<string, string>();
  constructor(private o: CliOptions = {}) {}

  available() {
    return onPath(this.o.bin ?? "claude");
  }

  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" | "working"; note?: string }) => void) {
    onStatus({ state: "thinking" });
    const args = ["-p", turn.text, "--output-format", "json", "--append-system-prompt", turn.system];
    const sid = this.sessions.get(turn.thread);
    if (sid) args.push("--resume", sid);
    const r: RunResult = await (this.o.runner ?? run)(this.o.bin ?? "claude", args, { cwd: this.o.cwd, timeoutMs: this.o.timeoutMs, signal: turn.signal });
    let j: { result?: string; session_id?: string; is_error?: boolean } = {};
    try {
      j = JSON.parse(r.stdout.trim().split("\n").filter(Boolean).pop() ?? "{}");
    } catch {
      throw new Error(`Claude Code gave unreadable output (exit ${r.code}): ${(r.stderr || r.stdout).slice(0, 300)}`);
    }
    if (j.session_id) this.sessions.set(turn.thread, j.session_id);
    if (j.is_error || r.code !== 0 || !j.result) throw new Error(`Claude Code failed (exit ${r.code}): ${(j.result ?? r.stderr).slice(0, 300)}`);
    return j.result;
  }
}
