import type { Adapter, AgentTurn } from "./types.js";
import { onPath, run } from "./spawn.js";
import type { CliOptions } from "./claude-code.js";

/**
 * OpenAI Codex CLI (`codex exec --json`), using the person's own ChatGPT login.
 * One Codex thread per OpenComs thread (`codex exec resume <id>`). Default
 * read-only sandbox.
 */
export class CodexAdapter implements Adapter {
  id = "codex";
  kind = "openai";
  name = "Codex";
  characterId = "codex";
  vendor = "chatgpt";
  auth = "subscription" as const;
  readonly sessions = new Map<string, string>();
  constructor(private o: CliOptions = {}) {}

  available() {
    return onPath(this.o.bin ?? "codex");
  }

  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" | "working"; note?: string }) => void) {
    onStatus({ state: "thinking" });
    const prev = this.sessions.get(turn.thread);
    const prompt = prev ? turn.text : `${turn.system}\n\n---\n\n${turn.text}`;
    const args = ["exec", "--json", "--skip-git-repo-check"];
    if (this.o.cwd) args.push("-C", this.o.cwd);
    if (prev) args.push("resume", prev);
    args.push(prompt);
    let last = "";
    let error = "";
    const r = await (this.o.runner ?? run)(this.o.bin ?? "codex", args, {
      cwd: this.o.cwd,
      timeoutMs: this.o.timeoutMs,
      signal: turn.signal,
      onLine: (line) => {
        let ev: any;
        try {
          ev = JSON.parse(line);
        } catch {
          return;
        }
        if (ev.type === "thread.started" && ev.thread_id) this.sessions.set(turn.thread, ev.thread_id);
        if (ev.type === "item.started" && ev.item?.type === "command_execution") onStatus({ state: "working", note: "running a command" });
        if (ev.type === "item.completed" && ev.item?.type === "agent_message" && ev.item.text) last = ev.item.text;
        if (ev.type === "turn.failed" || ev.type === "error") error = ev.error?.message ?? ev.message ?? "failed";
      },
    });
    if (!last) throw new Error(`Codex failed (exit ${r.code}): ${(error || r.stderr).slice(0, 300)}`);
    return last;
  }
}
