import { randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import type { ChildProcessWithoutNullStreams } from "node:child_process";
import type { Adapter, AgentTurn } from "./types.js";
import { isPicture } from "../files.js";
import { withPaths } from "../rich.js";
import { ClaudeUsage } from "../usage.js";
import { onPath, start, type run } from "./spawn.js";

export interface CliOptions { cwd?: string; bin?: string; timeoutMs?: number; runner?: typeof run }

export interface ClaudeOptions {
  cwd?: string;
  /** where files from the phone are kept, so claude may read them without asking */
  filesDir?: string;
  bin?: string;
  /** longest one reply may take; a task can run for hours */
  timeoutMs?: number;
  /** give up when claude shows no sign of life for this long; its slowest single command may take 10 minutes */
  silentMs?: number;
  /** stop a conversation's process after this long without a message */
  idleMs?: number;
  /** most conversations kept running at once */
  maxLive?: number;
}

/** The longest a task may run. */
const TASK_MS = 6 * 3_600_000;

type OnStatus = (s: { state: "thinking" | "working"; note?: string }) => void;

class SessionLost extends Error {}

/** Pictures go in the message itself. Claude opens every other file where it is, so it gets the path. */
function userContent(turn: AgentTurn, note = "") {
  const files = turn.files ?? [];
  const pictures = files.filter((f) => isPicture(f) && f.size <= MAX_PICTURE);
  const text = note + withPaths(turn.text, files.filter((f) => !pictures.includes(f)));
  if (!pictures.length) return text;
  return [
    ...pictures.map((f) => ({ type: "image", source: { type: "base64", media_type: f.mime, data: readFileSync(f.path).toString("base64") } })),
    { type: "text", text: text || "See what I sent." },
  ];
}
/** larger ones are left for claude to open itself */
const MAX_PICTURE = 3 * 1024 * 1024;

/** One running `claude`, holding one conversation. */
class LiveSession {
  sessionId?: string;
  /** gets what claude says when no message is waiting for an answer */
  onUnasked: (text: string) => void = () => {};
  onLimit: (info: unknown) => void = () => {};
  dead = false;
  /** goes in front of the next message */
  note = "";
  /** claude has started on the message it was last given */
  began = false;
  lastUsed = Date.now();
  /** claude said something, whatever it is */
  private onLife: () => void = () => {};
  private child: ChildProcessWithoutNullStreams;
  private buf = "";
  private stderr = "";
  private turn: { uuid: string; turn: AgentTurn; onStatus: OnStatus; resolve: (t: string) => void; reject: (e: Error) => void } | null = null;

  constructor(bin: string, args: string[], cwd: string | undefined, public system: string) {
    this.child = start(bin, args, { cwd });
    this.child.stdout.setEncoding("utf8").on("data", (d: string) => {
      this.onLife();
      this.buf += d;
      let i;
      while ((i = this.buf.indexOf("\n")) >= 0) {
        const line = this.buf.slice(0, i);
        this.buf = this.buf.slice(i + 1);
        this.onLine(line);
      }
    });
    this.child.stderr.setEncoding("utf8").on("data", (d: string) => (this.stderr = (this.stderr + d).slice(-2000)));
    this.child.stdin.on("error", () => {}); // the close handler reports it
    this.child.on("error", (e) => this.end(e));
    this.child.on("close", (code) => this.end(new SessionLost(`Claude Code stopped (exit ${code}): ${this.stderr.trim().slice(-300)}`)));
  }

  get busy() {
    return !!this.turn;
  }

  ask(turn: AgentTurn, onStatus: OnStatus, timeoutMs: number, silentMs: number): Promise<string> {
    return new Promise<string>((resolve, reject) => {
      const uuid = randomUUID();
      const stop = (why: string) => {
        this.end(new Error(why));
        this.kill();
      };
      const span = (ms: number) => (ms < 120_000 ? `${Math.round(ms / 1000)}s` : `${Math.round(ms / 60_000)} minutes`);
      const timer = setTimeout(() => stop(`Claude Code took longer than ${span(timeoutMs)}`), timeoutMs);
      let quiet: NodeJS.Timeout | undefined;
      this.onLife = () => {
        clearTimeout(quiet);
        quiet = setTimeout(() => stop(`Claude Code went silent for ${span(silentMs)}`), silentMs);
      };
      this.onLife();
      const onAbort = () => stop("cancelled");
      const done = () => {
        clearTimeout(timer);
        clearTimeout(quiet);
        this.onLife = () => {};
        turn.signal?.removeEventListener("abort", onAbort);
        this.turn = null;
        this.lastUsed = Date.now();
      };
      this.began = false;
      this.turn = {
        uuid, turn, onStatus,
        resolve: (t) => (done(), resolve(t)),
        reject: (e) => (done(), reject(e)),
      };
      if (this.dead) return this.turn.reject(new SessionLost("Claude Code stopped"));
      if (turn.signal?.aborted) return onAbort();
      turn.signal?.addEventListener("abort", onAbort);
      this.child.stdin.write(JSON.stringify({ type: "user", uuid, message: { role: "user", content: userContent(turn, this.note) } }) + "\n");
      this.note = "";
    });
  }

  /** Closing stdin lets claude save the conversation and exit by itself. */
  close() {
    this.dead = true;
    this.child.stdin.end();
  }

  private kill() {
    this.dead = true;
    this.child.kill("SIGTERM");
  }

  private end(e: Error) {
    this.dead = true;
    this.turn?.reject(e);
  }

  private onLine(line: string) {
    let ev: any;
    try {
      ev = JSON.parse(line);
    } catch {
      return;
    }
    if (ev.session_id) this.sessionId = ev.session_id;
    if (ev.type === "rate_limit_event") return this.onLimit(ev.rate_limit_info);
    if (ev.parent_tool_use_id) return; // a subagent's own chatter
    const t = this.turn;
    // claude echoes our message when it starts on it. Anything before that
    // belongs to a turn it began itself, e.g. when a background job finished.
    if (t && ev.type === "user" && ev.uuid === t.uuid) this.began = true;
    if (ev.type === "stream_event" && t && this.began) {
      const e = ev.event;
      if (e?.type === "content_block_delta" && e.delta?.type === "text_delta") t.turn.onText?.(e.delta.text);
      if (e?.type === "content_block_start" && e.content_block?.type === "tool_use") t.onStatus({ state: "working" });
    }
    if (ev.type === "result") {
      const failed = ev.is_error || !ev.result;
      if (t && (this.began || failed)) {
        if (!failed) return t.resolve(ev.result);
        // Start fresh next time, so a new sign-in or a fixed setting is picked up.
        this.close();
        t.reject(new Error(`Claude Code failed: ${String(ev.result || ev.errors?.join("; ") || ev.subtype || this.stderr).slice(0, 300)}`));
      } else if (!failed) this.onUnasked(ev.result);
    }
  }
}

/**
 * Claude Code in headless mode (`claude -p`), using the person's own Claude
 * Code login (their Pro/Max plan). This is the path Anthropic allows: the
 * unmodified `claude` binary, signed in by the person through Anthropic's own
 * flow (`claude auth login`). OpenComs never touches Claude credentials.
 *
 * Each OpenComs thread is one Claude Code session. Its process stays open
 * between messages, so a follow-up doesn't wait for claude to start, and the
 * reply is streamed. All but the latest are closed after a quiet spell, and
 * their next message continues the same session with `--resume`.
 * Channels (push into a live session) is planned as the preferred path (spike V2).
 */
export class ClaudeCodeAdapter implements Adapter {
  id = "claude-code";
  kind = "claude";
  name = "Claude Code";
  characterId = "claude-code";
  vendor = "claude";
  auth = "subscription" as const;
  onMessage?: (m: { thread: string; text: string }) => void;
  readonly sessions = new Map<string, string>();
  private live = new Map<string, LiveSession>();
  /** the instructions each conversation has been given */
  private told = new Map<string, string>();
  /** started ahead of time, not yet used by a conversation */
  private spare?: LiveSession;
  private queue = new Map<string, Promise<unknown>>();
  private sweeper?: NodeJS.Timeout;
  private limits = new ClaudeUsage();
  readonly takes = ["image", "file"];
  get localFiles() {
    return { cwd: this.o.cwd ?? process.cwd() };
  }
  constructor(private o: ClaudeOptions = {}) {}

  available() {
    return onPath(this.o.bin ?? "claude");
  }

  /** Messages in one conversation are answered one at a time. */
  send(turn: AgentTurn, onStatus: OnStatus): Promise<string> {
    onStatus({ state: "thinking" });
    const before = this.queue.get(turn.thread) ?? Promise.resolve();
    const mine = before.catch(() => {}).then(() => this.answer(turn, onStatus));
    this.queue.set(turn.thread, mine);
    const forget = () => {
      if (this.queue.get(turn.thread) === mine) this.queue.delete(turn.thread);
    };
    mine.then(forget, forget);
    return mine;
  }

  /** Starting claude with a few MCP servers takes about 5 s on a Windows PC, so do it before the first message. */
  warm(system: string) {
    if (this.spare && !this.spare.dead && this.spare.system === system) return;
    this.spare?.close();
    this.spare = this.launch(system);
  }

  close() {
    clearInterval(this.sweeper);
    this.sweeper = undefined;
    this.spare?.close();
    this.spare = undefined;
    for (const s of this.live.values()) s.close();
    this.live.clear();
  }

  private async answer(turn: AgentTurn, onStatus: OnStatus): Promise<string> {
    const reused = this.live.get(turn.thread);
    const s = this.session(turn);
    try {
      return await s.ask(turn, onStatus, this.o.timeoutMs ?? TASK_MS, this.o.silentMs ?? 30 * 60_000);
    } catch (e) {
      // The kept-open process died before it saw this message: use a new one.
      if (s !== reused || s.began || !(e instanceof SessionLost)) throw e;
      return await this.session(turn).ask(turn, onStatus, this.o.timeoutMs ?? TASK_MS, this.o.silentMs ?? 30 * 60_000);
    } finally {
      const sid = this.live.get(turn.thread)?.sessionId ?? s.sessionId;
      if (sid) this.sessions.set(turn.thread, sid);
    }
  }

  private session(turn: AgentTurn): LiveSession {
    const { thread } = turn;
    const old = this.live.get(thread);
    if (old && !old.dead && old.system === turn.system) return old;
    old?.close();
    const sid = this.sessions.get(thread);
    let s = this.spare;
    if (!sid && s && !s.dead && s.system === turn.system) this.spare = undefined;
    else s = this.launch(turn.system, sid);
    // claude keeps the instructions a conversation began with, whatever a later start says.
    if (sid && this.told.get(thread) !== turn.system) s.note = `[OpenComs: these instructions replace the earlier ones]\n${turn.system}\n[End of instructions]\n\n`;
    this.told.set(thread, turn.system);
    s.onUnasked = (text) => this.onMessage?.({ thread, text });
    this.live.set(thread, s);
    this.tidy(thread);
    this.sweeper ??= setInterval(() => this.tidy(), 60_000).unref();
    return s;
  }

  private launch(system: string, sid?: string): LiveSession {
    const args = [
      "-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose",
      "--include-partial-messages", "--replay-user-messages", "--append-system-prompt", system,
    ];
    if (this.o.filesDir) args.push("--add-dir", this.o.filesDir);
    if (sid) args.push("--resume", sid);
    const s = new LiveSession(this.o.bin ?? "claude", args, this.o.cwd, system);
    s.onLimit = (info) => this.limits.add(info);
    return s;
  }

  async usage() {
    return this.limits.read();
  }

  /**
   * Close quiet conversations, and the quietest ones beyond the limit. The
   * latest one stays open however long it is quiet: people message now and
   * then, and each of those messages would otherwise wait for a slow start.
   */
  private tidy(keep?: string) {
    const quiet = [...this.live].filter(([thread, s]) => !s.busy && thread !== keep).sort((a, b) => a[1].lastUsed - b[1].lastUsed);
    const latest = [...this.live.values()].reduce((a, s) => Math.max(a, s.lastUsed), 0);
    let extra = this.live.size - (this.o.maxLive ?? 3);
    for (const [thread, s] of quiet) {
      const idle = s.lastUsed < latest && Date.now() - s.lastUsed > (this.o.idleMs ?? 30 * 60_000);
      if (!s.dead && !idle && extra <= 0) continue;
      s.close();
      this.live.delete(thread);
      extra--;
    }
  }
}
