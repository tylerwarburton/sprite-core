import { randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import type { ChildProcessWithoutNullStreams } from "node:child_process";
import { isPicture } from "../files.js";
import { withPaths } from "../rich.js";
import { model } from "../models.js";
import { planProgress, type ActionAnswer, type ActionRequest, type Adapter, type AgentConnection, type AgentMode, type AgentTurn, type Choice, type ModelInfo, type OnStatus } from "./types.js";
import { ASK_CONNECTORS, describeAction, onlyReads } from "./claude-actions.js";
import { type Change, headerOf } from "../connect.js";
import { claudeConnections, printed } from "../connections.js";
import { ClaudeUsage } from "../usage.js";
import { HANDS, HANDS_KEY, type HandsAddress } from "../hands.js";
import { InOrder } from "./in-order.js";
import { byLine, onPath, start, type run } from "./spawn.js";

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

/** What the phone and watch show while Claude uses a tool. Said by the tool's name, never by what is in it. */
const DOING: Record<string, string> = {
  Bash: "running a command", PowerShell: "running a command",
  Edit: "changing files", Write: "changing files", NotebookEdit: "changing files",
  Read: "reading", Glob: "searching files", Grep: "searching files",
  WebSearch: "searching the web", WebFetch: "reading a web page",
  Task: "working with a helper", Agent: "working with a helper",
};
export function doing(tool?: string): string {
  // "mcp__claude_ai_Gmail__search_threads" is a tool of a server the person connected.
  const server = /^mcp__(.+?)__/.exec(tool ?? "")?.[1]?.replace(/^claude_ai_/, "").replaceAll("_", " ").trim();
  if (server) return `using ${server.slice(0, 30)}`;
  return DOING[tool ?? ""] ?? "using a tool";
}

/** What Claude hears when it may not go on. */
const NO: Record<Exclude<ActionAnswer, "allowed">, string> = {
  denied: "The person said no. Don't try another way to do the same thing. Go on without it, or tell them what you need.",
  expired: "The person didn't answer in time, so the answer is no. Go on without it, and say in your reply what is left to do.",
  cancelled: "This was cancelled.",
  nobody: "Nobody can allow this right now. Tell the person to scan the pairing code on this computer again with the OpenComs phone app.",
};

/** Claude Code's names for the modes. Its auto mode has Anthropic's safety check look at each risky step. */
const CLAUDE_MODE: Record<AgentMode, string> = { ask: "default", auto: "auto", full: "bypassPermissions" };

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
  /** what Claude is connected to changed after it started */
  old = false;
  /** gets what claude says when no message is waiting for an answer */
  onUnasked: (text: string) => void = () => {};
  onLimit: (info: unknown) => void = () => {};
  /** asks the person before claude acts; without it claude itself refuses whatever needs an OK */
  askFirst?: (r: ActionRequest, signal: AbortSignal) => Promise<ActionAnswer>;
  /** claude can't work in this mode here */
  onRefused: (mode: AgentMode) => void = () => {};
  /** the mode it was last told to work in; it starts in "full" or "ask" */
  private mode: AgentMode;
  private asked = new Map<string, AgentMode>();
  /** the model and thinking it was last told to use; it starts with the person's own settings */
  private tuned: Choice = {};
  /** waits for claude to list its connectors */
  private listing = new Map<string, (r: unknown) => void>();
  /** what claude is doing now, by the id it gave it */
  private doing = new Map<string, { tool: string; input: Record<string, unknown> }>();
  /** what its safety check stopped and the person was asked about, unless they allowed it */
  private stopped = new Set<string>();
  /** questions the person hasn't answered yet */
  private asking = new Map<string, AbortController>();
  dead = false;
  /** goes in front of the next message */
  note = "";
  /** claude has started on the message it was last given */
  began = false;
  lastUsed = Date.now();
  /** claude said something, whatever it is */
  private onLife: () => void = () => {};
  private child: ChildProcessWithoutNullStreams;
  private stderr = "";
  /** the steps of its plan for this message, and how far each is */
  private plan = new Map<string, unknown>();
  private turn: { uuid: string; turn: AgentTurn; onStatus: OnStatus; resolve: (t: string) => void; reject: (e: Error) => void } | null = null;

  constructor(bin: string, args: string[], cwd: string | undefined, public system: string, readonly full = false, readonly hands?: HandsAddress) {
    this.mode = full ? "full" : "ask";
    this.child = start(bin, args, { cwd, ...(hands ? { env: { [HANDS_KEY]: hands.key } } : {}) });
    const read = byLine((line) => this.onLine(line));
    this.child.stdout.setEncoding("utf8").on("data", (d: string) => {
      this.onLife();
      read(d);
    });
    this.child.stderr.setEncoding("utf8").on("data", (d: string) => (this.stderr = (this.stderr + d).slice(-2000)));
    this.child.stdin.on("error", () => {}); // the close handler reports it
    this.child.on("error", (e) => this.end(e));
    this.child.on("close", (code) => this.end(new SessionLost(`Claude Code stopped (exit ${code}): ${this.stderr.trim().slice(-300)}`)));
  }

  get busy() {
    return !!this.turn || this.asking.size > 0;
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
        // Waiting for the person isn't silence.
        quiet = setTimeout(() => (this.asking.size ? this.onLife() : stop(`Claude Code went silent for ${span(silentMs)}`)), silentMs);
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
      this.plan.clear();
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
    for (const c of this.asking.values()) c.abort();
    this.asking.clear();
    this.turn?.reject(e);
  }

  /** Claude wants to do something it may not do by itself. */
  private async permission(id: string, r: { tool_name: string; input?: Record<string, unknown>; description?: string; decision_reason_type?: string; decision_reason_rule_source?: string }) {
    const input = r.input ?? {};
    let answer: object;
    if (r.tool_name === "AskUserQuestion") answer = { behavior: "deny", message: "Ask this in your reply instead. The person will answer with their next message." };
    // Only our own rule may be answered here. A rule of the person's or of their company still asks them.
    else if (r.decision_reason_type === "rule" && r.decision_reason_rule_source === "flagSettings" && onlyReads(r.tool_name, await this.connectors())) answer = { behavior: "allow", updatedInput: input };
    else {
      const ctl = new AbortController();
      this.asking.set(id, ctl);
      const a = (await this.askFirst?.(describeAction(r.tool_name, input, r.description), ctl.signal).catch(() => "nobody" as const)) ?? "nobody";
      this.asking.delete(id);
      if (ctl.signal.aborted) return; // claude no longer waits for this
      this.onLife();
      answer = a === "allowed" ? { behavior: "allow", updatedInput: input } : { behavior: "deny", message: NO[a] };
    }
    this.respond({ subtype: "success", request_id: id, response: answer });
  }

  /** The connected servers with their tools, as claude has them now. Nothing if it doesn't say. */
  private connectors(): Promise<unknown> {
    if (this.dead || !this.child.stdin.writable) return Promise.resolve(undefined);
    const id = randomUUID();
    return new Promise((resolve) => {
      const done = (r?: unknown) => {
        clearTimeout(timer);
        this.listing.delete(id);
        resolve(r);
      };
      const timer = setTimeout(done, 5000);
      this.listing.set(id, done);
      this.child.stdin.write(JSON.stringify({ type: "control_request", request_id: id, request: { subtype: "mcp_status" } }) + "\n");
    });
  }

  /**
   * Claude's own safety check stopped something, and claude went on without
   * it. Ask the person. Their yes goes to claude as a message that names
   * exactly this action, which is how Claude Code wants a stopped action
   * allowed. The check still looks at it again and has the last word. Without
   * a yes nothing more happens.
   */
  private async blocked(id: string) {
    const act = this.doing.get(id);
    if (!act || !this.askFirst) return;
    const exact = JSON.stringify(act);
    if (this.stopped.has(exact)) return; // claude tried the same again
    this.stopped.add(exact);
    const ctl = new AbortController();
    this.asking.set(id, ctl);
    const a = await this.askFirst(describeAction(act.tool, act.input), ctl.signal).catch(() => "nobody" as const);
    this.asking.delete(id);
    if (a !== "allowed" || ctl.signal.aborted || this.dead || !this.child.stdin.writable) return;
    this.stopped.delete(exact);
    this.lastUsed = Date.now();
    // The action is one line of JSON, so nothing inside it can pass for the person's words.
    const content = `I saw the action that was blocked, and I allow it once, exactly as it is here and nothing else: ${exact}\nDo it now if it is still needed, then tell me how it went.`;
    this.child.stdin.write(JSON.stringify({ type: "user", uuid: randomUUID(), message: { role: "user", content } }) + "\n");
  }

  /**
   * Work in this mode from now on, even in the middle of a task. Only a claude
   * that was started for "full" can go there, so until its next message another
   * one lets its own safety check decide.
   */
  use(mode: AgentMode) {
    const m = mode === "full" && !this.full ? "auto" : mode;
    if (m === this.mode || this.dead || !this.child.stdin.writable) return;
    this.mode = m;
    const id = randomUUID();
    this.asked.set(id, m);
    this.child.stdin.write(JSON.stringify({ type: "control_request", request_id: id, request: { subtype: "set_permission_mode", mode: CLAUDE_MODE[m] } }) + "\n");
  }

  /** Use this model and thinking from now on, for this process only. Left out: the person's own settings again. */
  tune(c: Choice) {
    if (this.dead || !this.child.stdin.writable) return;
    const tell = (request: object) => this.child.stdin.write(JSON.stringify({ type: "control_request", request_id: randomUUID(), request }) + "\n");
    if (c.model !== this.tuned.model) tell({ subtype: "set_model", ...(c.model ? { model: c.model } : {}) });
    if (c.effort !== this.tuned.effort) tell({ subtype: "apply_flag_settings", settings: { effortLevel: c.effort ?? null } });
    this.tuned = c;
  }

  private refuse(m: AgentMode) {
    if (this.mode !== m) return;
    // claude never left the mode it was in, or can't do anything in this one.
    if (m !== "ask") this.use("ask");
    this.onRefused(m);
  }

  private respond(response: object) {
    if (!this.child.stdin.writable) return;
    this.child.stdin.write(JSON.stringify({ type: "control_response", response }) + "\n");
  }

  /** Claude keeps its plan with a tool: TodoWrite sends all of it each time, the newer Task tools one step at a time. */
  private planned(tool: string, input: any, id: string) {
    if (tool === "TodoWrite" && Array.isArray(input.todos)) this.plan = new Map(input.todos.map((t: any, i: number) => [String(i), t?.status]));
    else if (tool === "TaskCreate") this.plan.set(id, "pending");
    else if (tool === "TaskUpdate" && input.status) {
      // It names the step by a number that only the tool's answer tells, so any open one stands for it.
      const key = `#${input.taskId}`;
      const at = this.plan.has(key) ? key : [...this.plan].find(([k, s]) => !k.startsWith("#") && s === "pending")?.[0];
      if (!at) return;
      this.plan.delete(at);
      if (input.status !== "deleted") this.plan.set(key, input.status);
    } else return;
    this.turn?.onStatus({ state: "working", ...planProgress([...this.plan.values()]) });
  }

  private onLine(line: string) {
    let ev: any;
    try {
      ev = JSON.parse(line);
    } catch {
      return;
    }
    if (ev.session_id) this.sessionId = ev.session_id;
    if (ev.type === "control_request") {
      if (ev.request?.subtype === "can_use_tool") return void this.permission(ev.request_id, ev.request);
      return this.respond({ subtype: "error", request_id: ev.request_id, error: "not supported" });
    }
    if (ev.type === "control_response") {
      this.listing.get(ev.response?.request_id)?.(ev.response.response);
      const m = this.asked.get(ev.response?.request_id);
      this.asked.delete(ev.response?.request_id);
      if (m && ev.response.subtype === "error") this.refuse(m);
      return;
    }
    if (ev.type === "system" && ev.subtype === "permission_denied" && ev.decision_reason_code === "auto_mode_no_check_in_session") return this.refuse("auto");
    if (ev.type === "system" && ev.subtype === "permission_denied" && ev.decision_reason_type === "classifier") return void this.blocked(ev.tool_use_id);
    if ((ev.type === "assistant" || ev.type === "user") && Array.isArray(ev.message?.content))
      for (const c of ev.message.content) {
        if (c.type === "tool_use") {
          this.doing.set(c.id, { tool: c.name, input: c.input ?? {} });
          if (!ev.parent_tool_use_id) this.planned(c.name, c.input ?? {}, c.id);
        }
        if (c.type === "tool_result") this.doing.delete(c.tool_use_id);
      }
    if (ev.type === "control_cancel_request") return this.asking.get(ev.request_id)?.abort();
    if (ev.type === "rate_limit_event") return this.onLimit(ev.rate_limit_info);
    if (ev.parent_tool_use_id) return; // a subagent's own chatter
    const t = this.turn;
    // claude echoes our message when it starts on it. Anything before that
    // belongs to a turn it began itself, e.g. when a background job finished.
    if (t && ev.type === "user" && ev.uuid === t.uuid) this.began = true;
    if (ev.type === "user" && t && this.began && Array.isArray(ev.message?.content) && ev.message.content.some((c: any) => c.type === "tool_result")) t.onStatus({ state: "thinking" });
    if (ev.type === "stream_event" && t && this.began) {
      const e = ev.event;
      if (e?.type === "content_block_delta" && e.delta?.type === "text_delta") t.turn.onText?.(e.delta.text);
      if (e?.type === "content_block_start" && e.content_block?.type === "tool_use") t.onStatus({ state: "working", note: doing(e.content_block.name) });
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
  askFirst?: Adapter["askFirst"];
  mode?: Adapter["mode"];
  onModeRefused?: Adapter["onModeRefused"];
  choice?: Adapter["choice"];
  readonly usesDevice = true;
  hands?: Adapter["hands"];
  readonly sessions = new Map<string, string>();
  private live = new Map<string, LiveSession>();
  /** the instructions each conversation has been given */
  private told = new Map<string, string>();
  /** started ahead of time, not yet used by a conversation */
  private spare?: LiveSession;
  private queue = new InOrder();
  private sweeper?: NodeJS.Timeout;
  private limits = new ClaudeUsage();
  readonly takes = ["image", "file"];
  get localFiles() {
    return { cwd: this.o.cwd ?? process.cwd() };
  }
  constructor(private o: ClaudeOptions = {}) {}

  /** Claude Code refuses to run as root without checks. */
  offers(): AgentMode[] {
    return process.getuid?.() === 0 ? ["ask", "auto"] : ["ask", "auto", "full"];
  }

  modeChanged() {
    const mode = this.mode?.() ?? "ask";
    for (const s of this.live.values()) s.use(mode);
    if (!this.spare) return;
    if (this.spare.full === (mode === "full")) return this.spare.use(mode);
    this.spare.close();
    this.spare = this.launch(this.spare.system);
  }

  available() {
    return onPath(this.o.bin ?? "claude");
  }

  choiceChanged() {
    const c = this.choice?.() ?? {};
    for (const s of [...this.live.values(), ...(this.spare ? [this.spare] : [])]) s.tune(c);
  }

  models() {
    return askClaudeModels(this.o.bin, this.o.cwd);
  }

  connections() {
    return askClaudeConnections(this.o.bin, this.o.cwd);
  }

  /** Its switch counts for the folder it works in, as in its own /mcp. Quiet conversations start again with the next message, so they have it too. */
  async changeConnection(c: Change) {
    const o = { cwd: this.o.cwd };
    if (c.action === "switch") await askClaudeConnections(this.o.bin, this.o.cwd, undefined, c);
    else {
      const h = c.action === "add" ? headerOf(c) : undefined;
      const mcp = c.action === "add" ? { type: "http", url: c.url, ...(h ? { headers: { [h[0]]: h[1] } } : {}) } : undefined;
      // "-": it reads the rest from its input, so no other program sees a key.
      const args = mcp ? ["mcp", "add-json", "-s", "user", c.name, "-"] : ["mcp", "remove", c.name];
      await printed(this.o.bin ?? "claude", args, { ...o, input: mcp && JSON.stringify(mcp) }).catch(() => {
        throw new Error("claude refused it");
      });
    }
    for (const s of this.live.values()) s.old = true;
    if (!this.spare) return;
    this.spare.close();
    this.spare = this.launch(this.spare.system);
  }

  /** Messages in one conversation are answered one at a time. */
  send(turn: AgentTurn, onStatus: OnStatus): Promise<string> {
    onStatus({ state: "thinking" });
    return this.queue.run(turn.thread, () => this.answer(turn, onStatus));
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
    const mode = this.mode?.() ?? "ask";
    const fits = (s: LiveSession) => !s.dead && !(s.old && !s.busy) && s.system === turn.system && s.hands?.url === this.hands?.()?.url && s.full === (mode === "full");
    if (old && fits(old)) {
      old.use(mode);
      old.tune(this.choice?.() ?? {});
      return old;
    }
    old?.close();
    const sid = this.sessions.get(thread);
    let s = this.spare;
    if (!sid && s && fits(s)) {
      this.spare = undefined;
      s.use(mode);
      s.tune(this.choice?.() ?? {});
    }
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
    // The person is asked each time, whatever mode this computer normally uses. Rules they saved in Claude Code still count.
    // "auto" is set after the start, so a claude that doesn't know it still starts, and asks.
    const mode = this.mode?.() ?? "ask";
    const full = mode === "full";
    if (this.askFirst) args.push("--permission-mode", CLAUDE_MODE[full ? "full" : "ask"], "--permission-prompt-tool", "stdio", "--settings", ASK_CONNECTORS);
    const hands = this.hands?.();
    // The person switched these on, so claude needs no OK for each. It puts the key in by itself.
    if (hands) args.push("--mcp-config", JSON.stringify({ mcpServers: { [HANDS]: { type: "http", url: hands.url, headers: { Authorization: `Bearer \${${HANDS_KEY}}` } } } }), "--allowedTools", `mcp__${HANDS}__*`);
    if (sid) args.push("--resume", sid);
    const s = new LiveSession(this.o.bin ?? "claude", args, this.o.cwd, system, full, hands);
    s.use(mode);
    s.tune(this.choice?.() ?? {});
    s.onRefused = (m) => this.onModeRefused?.(m);
    s.askFirst = this.askFirst;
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

/**
 * The models this Claude account may use, as Claude Code's own model menu has
 * them. A claude of its own answers, so no conversation is touched, and
 * without the person's MCP servers, which only make it slower to start.
 */
export function askClaudeModels(bin = "claude", cwd?: string, timeoutMs = 30_000): Promise<ModelInfo[]> {
  return new Promise((resolve, reject) => {
    const child = start(bin, ["-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--strict-mcp-config"], { cwd });
    const got: Record<string, any> = {};
    const end = (e?: Error) => {
      clearTimeout(timer);
      child.stdin.end();
      child.kill();
      const list: any[] | undefined = got.list?.models;
      if (!Array.isArray(list)) return reject(e ?? new Error("Claude Code didn't list its models"));
      const usual = list.find((m) => m.value === "default");
      const now = got.now?.applied?.model ?? usual?.resolvedModel;
      const rest = list.filter((m) => m !== usual);
      // Several names can stand for the model in use; one of them is enough.
      const at = rest.findIndex((m) => now && (m.resolvedModel === now || m.value === now));
      resolve(rest.flatMap((m, i) => model(m.value, m.displayName, aboutClaude(m.description), m.supportedEffortLevels, i === at)).map((m) => (m.id === "sonnet" ? { ...m, recommended: true as const } : m)));
    };
    const timer = setTimeout(() => end(new Error("no answer")), timeoutMs);
    child.stdout.setEncoding("utf8").on("data", byLine((line) => {
      if (!line.includes("control_response")) return;
      try {
        const r = JSON.parse(line).response;
        got[r.request_id] = r.response ?? {};
      } catch {
        return;
      }
      if (got.list && got.now) end();
    }));
    child.stderr.resume();
    child.stdin.on("error", () => {});
    child.on("error", end);
    child.on("close", () => end());
    for (const [id, subtype] of [["list", "initialize"], ["now", "get_settings"]]) child.stdin.write(JSON.stringify({ type: "control_request", request_id: id, request: { subtype } }) + "\n");
  });
}

/**
 * What this Claude Code is connected to, with the person's own settings. A claude of its own answers, so no conversation
 * is touched and no message is sent. Its servers need a moment to start, so it's asked again until none is on its way.
 */
export function askClaudeConnections(bin = "claude", cwd?: string, waitMs = 30_000, first?: { name: string; on: boolean }): Promise<AgentConnection[]> {
  return new Promise((resolve, reject) => {
    const child = start(bin, ["-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--settings", '{"disableAllHooks":true}'], { cwd });
    const until = Date.now() + waitMs;
    let status: any;
    let settings: unknown;
    let again: NodeJS.Timeout | undefined;
    const end = () => {
      clearTimeout(timer);
      clearTimeout(again);
      child.stdin.end();
      child.kill();
      if (status && settings) resolve(claudeConnections(status, settings));
      else reject(new Error("Claude Code didn't list its connections"));
    };
    const timer = setTimeout(end, waitMs + 5000);
    const ask = (subtype: string) => child.stdin.write(JSON.stringify({ type: "control_request", request_id: subtype, request: { subtype } }) + "\n");
    child.stdout.setEncoding("utf8").on("data", byLine((line) => {
      if (!line.includes("control_response")) return;
      let r: any;
      try {
        r = JSON.parse(line).response;
      } catch {
        return;
      }
      if (r?.request_id === "get_settings") settings = r.response ?? {};
      else if (r?.request_id === "mcp_status") {
        if (!Array.isArray(r.response?.mcpServers)) return end();
        status = r.response;
      } else return;
      if (!status || !settings) return;
      if (Date.now() < until && status.mcpServers.some((s: any) => s?.status === "pending")) again = setTimeout(ask, 500, "mcp_status");
      else end();
    }));
    child.stderr.resume();
    child.stdin.on("error", () => {});
    child.on("error", end);
    child.on("close", end);
    if (first) child.stdin.write(JSON.stringify({ type: "control_request", request_id: "mcp_toggle", request: { subtype: "mcp_toggle", serverName: first.name, enabled: first.on } }) + "\n");
    ask("get_settings");
    ask("mcp_status");
  });
}

/** Without the price per token, which a plan doesn't pay. */
const aboutClaude = (s: unknown) => (typeof s === "string" ? s.split(" · ").filter((p) => !p.includes("$")).join(" · ") : undefined);
