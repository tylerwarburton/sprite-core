import type { ChildProcessWithoutNullStreams } from "node:child_process";
import { describeAcp, type AcpCall } from "./acp-actions.js";
import { InOrder } from "./in-order.js";
import { byLine, start } from "./spawn.js";
import { saysNoPlan } from "../sign-ins.js";
import { planProgress, type Adapter, type AgentMode, type AgentTurn, type ChatMsg, type OnStatus } from "./types.js";

/** The process stopped or never got going, so nothing is known about the request. */
export class AcpLost extends Error {}

const START_MS = 30_000;
/** A process nobody talks to is closed, so its servers don't run all day and an update is picked up. */
const IDLE_MS = 10 * 60_000;
/** After it failed to start, how long to go without it before trying again. */
const RETRY_MS = 10 * 60_000;

/** How long it gets to stop by itself. */
const STOP_MS = 3000;
/** This often in a row without reaching its model, about 15 seconds, means that nothing is there. */
const STUCK = 4;

/** What the phone shows while the agent is busy with something. */
const DOING: Record<string, string> = { execute: "running a command", edit: "changing files", delete: "changing files", move: "changing files", fetch: "going online", search: "searching", read: "reading" };

/**
 * One running agent, talked to as an editor does: JSON lines over stdin and
 * stdout, by the Agent Client Protocol. https://agentclientprotocol.com
 */
class AcpProcess {
  dead = false;
  /** its settings changed after it started */
  old = false;
  /** sessions it has open, by the agent's own id */
  readonly open = new Map<string, Option[]>();
  /** messages being answered, by session */
  readonly running = new Map<string, Running>();
  readonly ready: Promise<void>;
  /** opening one conversation at a time */
  opening: Promise<unknown> = Promise.resolve();
  idle?: NodeJS.Timeout;
  private child: ChildProcessWithoutNullStreams;
  private waiting = new Map<number, { resolve: (r: any) => void; reject: (e: Error) => void }>();
  private n = 0;
  private err = "";

  constructor(private a: AcpAgent, private onRequest: (p: AcpProcess, m: any) => Promise<object | undefined>) {
    this.child = start(a.bin, a.args, { cwd: a.cwd, env: a.env });
    this.child.stdout.setEncoding("utf8").on("data", byLine((line) => this.read(line)));
    this.child.stderr.setEncoding("utf8").on("data", (d: string) => (this.err = (this.err + d).slice(-2000)));
    if (a.stuck)
      this.child.stderr.on("data", byLine((line) => {
        const why = a.stuck!(line);
        if (why) for (const r of [...this.running.values()]) r.stuck(why);
      }));
    this.child.stdin.on("error", () => {});
    this.child.on("error", (e) => this.lost(e.message));
    this.child.on("close", (code) => this.lost(`exit ${code}${this.err ? `: ${this.err.trim().slice(-300)}` : ""}`));
    const late = setTimeout(() => this.kill("no answer"), a.startMs ?? START_MS);
    const hello = { protocolVersion: 1, clientInfo: { name: "opencoms", version: "1" }, clientCapabilities: { _meta: { "github.com/copilot": { interactive: true, approveReadOnlyShellCommands: true } } } };
    this.ready = this.request("initialize", hello).then(() => {}).finally(() => clearTimeout(late));
    this.ready.catch(() => this.kill("didn't start"));
  }

  request(method: string, params: object): Promise<any> {
    if (this.dead) return Promise.reject(new AcpLost(`${this.a.name} stopped`));
    const id = ++this.n;
    return new Promise((resolve, reject) => {
      this.waiting.set(id, { resolve, reject });
      this.write({ id, method, params });
    });
  }

  notify(method: string, params: object) {
    this.write({ method, params });
  }

  kill(why = "closed") {
    this.child.kill("SIGTERM");
    // OpenCode 1.17 and 1.19 can get so busy looking for a model that isn't there that they never notice.
    const force = setTimeout(() => this.child.kill("SIGKILL"), STOP_MS).unref();
    this.child.once("exit", () => clearTimeout(force));
    this.lost(why);
  }

  private write(m: object) {
    if (this.child.stdin.writable) this.child.stdin.write(JSON.stringify({ jsonrpc: "2.0", ...m }) + "\n");
  }

  private lost(why: string) {
    if (this.dead) return;
    this.dead = true;
    clearTimeout(this.idle);
    const e = new AcpLost(`${this.a.name} stopped (${why})`);
    for (const w of this.waiting.values()) w.reject(e);
    this.waiting.clear();
    for (const r of [...this.running.values()]) r.reject(e);
  }

  private read(line: string) {
    let m: any;
    try {
      m = JSON.parse(line);
    } catch {
      return;
    }
    if (m.method && m.id !== undefined) void this.answer(m);
    else if (m.params?.update?.sessionUpdate === "config_option_update" && Array.isArray(m.params.update.configOptions)) {
      // The agent changed a setting by itself. Without this it would count as still set, and never be set again.
      if (this.open.has(m.params.sessionId)) this.open.set(m.params.sessionId, m.params.update.configOptions);
    } else if (m.method === "session/update") this.running.get(m.params?.sessionId)?.update(m.params.update ?? {});
    else if (!m.method) {
      const w = this.waiting.get(m.id);
      this.waiting.delete(m.id);
      if (m.error) w?.reject(new Error(reason([m.error.message, typeof m.error.data === "string" ? m.error.data : m.error.data?.message].filter(Boolean).join(": ")) || "failed"));
      else w?.resolve(m.result);
    }
  }

  private async answer(m: any) {
    const result = await this.onRequest(this, m).catch(() => undefined);
    this.write(result ? { id: m.id, result } : { id: m.id, error: { code: -32601, message: "not supported by OpenComs" } });
  }
}

/** Kimi puts "Authentication required" before whatever its server refuses, also when the sign-in is fine and the plan isn't. */
const reason = (said: string) => (saysNoPlan(said) ? said.replace(/^authentication required: */i, "") : said);

interface Option { id: string; currentValue?: unknown }

/** A message being answered. */
interface Running {
  update: (u: any) => void;
  reject: (e: Error) => void;
  /** it couldn't reach its model, and will try again */
  stuck: (why: string) => void;
  /** questions the person hasn't answered yet */
  asking: Set<AbortController>;
  /** what it said about each thing it does, by its id: a question may only name the id */
  calls: Map<string, AcpCall>;
  /** why the last thing it wanted didn't happen */
  no?: "denied" | "expired" | "nobody";
  stopped?: boolean;
}

export interface AcpAgent {
  name: string;
  bin: string;
  cwd?: string;
  timeoutMs?: number;
  startMs?: number;
  idleMs?: number;
  /** how long to go without it after it failed to start */
  retryMs?: number;
  args: string[];
  env?: Record<string, string>;
  /** its own setting for what it may do by itself, and the value for each mode */
  modeOption: { id: string; values: Partial<Record<AgentMode, string>> & { ask: string } };
  /** without that setting it wouldn't ask, so then it isn't used at all */
  mustSetMode?: true;
  /** a line of its log that says it can't reach its model: why, for the person. It would try again forever without saying so */
  stuck?: (line: string) => string | undefined;
  /** hand over the instructions. It reads them when a conversation is opened, new or old. Left out: they go in front of the first message */
  instruct?: (system: string) => void;
}

/** What only the adapter knows at the time of a message. */
type Hooks = Pick<Adapter, "askFirst" | "mode" | "onModeRefused" | "choice"> & { sessions: Map<string, string> };

/** The conversation so far, for an agent that starts without it. */
export const soFar = (history: ChatMsg[]) => {
  const recent = history.slice(-8).map((m) => `${m.role === "user" ? "User" : "You"}: ${m.content}`).join("\n");
  return recent ? `Conversation so far:\n${recent}\n\n` : "";
};

const SAID_NO = { denied: "Okay, I left that.", expired: "Nobody answered in time, so I left that.", nobody: "I couldn't ask you for your OK, so I left that." };

/**
 * Talks to an agent's CLI through the Agent Client Protocol, so that it can
 * stop and ask the person before it acts. One session of the agent for each
 * conversation, and one process for all of them while they're in use.
 */
export class AcpTalker {
  private process?: AcpProcess;
  private offUntil = 0;
  private queue = new InOrder();
  /** the instructions each conversation has been given */
  private told = new Map<string, string>();
  /** why it can't be talked to this way, in its own words */
  why?: string;
  /** sessions that were given a model or thinking: they keep it */
  private tuned = new Map<string, { model?: string; effort?: string }>();

  constructor(private a: AcpAgent, private h: Hooks) {}

  /** Undefined: this CLI can't be talked to this way now, and nothing was sent to it. */
  send(turn: AgentTurn, system: string, onStatus: OnStatus): Promise<string | undefined> {
    // One after the other: a second message would replace the first.
    return this.queue.run(turn.thread, () => this.answer(turn, system, onStatus));
  }

  close() {
    this.process?.kill();
    this.process = undefined;
  }

  /** Its settings are only read at the start, so a new process answers the next message. What is running goes on. */
  renew() {
    if (this.process) this.process.old = true;
  }

  private async answer(turn: AgentTurn, system: string, onStatus: OnStatus): Promise<string | undefined> {
    if (turn.signal?.aborted) throw new Error("cancelled");
    if (Date.now() < this.offUntil) return;
    for (let again = false; ; again = true) {
      let p: AcpProcess;
      const mode = this.h.mode?.() ?? "ask";
      try {
        p = this.connect();
        await p.ready;
      } catch (e) {
        this.why = (e as Error).message;
        this.offUntil = Date.now() + (this.a.retryMs ?? RETRY_MS);
        return;
      }
      let session: { id: string; first: boolean } | undefined;
      try {
        const turnIn = p.opening.catch(() => {}).then(() => this.open(p, turn.thread, system, mode));
        p.opening = turnIn;
        session = await turnIn;
      } catch (e) {
        // It died while it was idle, before it saw this message: once more with a new one.
        if (e instanceof AcpLost && !again) continue;
        // Most likely not signed in, or not allowed. The other way says so in words made for people.
        this.why = (e as Error).message;
        if (!(e instanceof BadChoice)) return;
        throw new Error(`${this.a.name} failed: ${e.message.slice(0, 300)}`);
      } finally {
        this.rest(p);
      }
      const told = this.told.get(turn.thread) === system ? "" : `Instructions from the OpenComs app, which replace its earlier ones:\n${system}\n\n`;
      const past = session.first ? soFar(turn.history) : "";
      const text = `${told}${past}${told || past ? "User: " : ""}${turn.text}`;
      this.told.set(turn.thread, system);
      return this.ask(p, session.id, text, turn, onStatus);
    }
  }

  private connect(): AcpProcess {
    if (this.process?.old && !this.process.running.size) this.close();
    if (!this.process || this.process.dead) this.process = new AcpProcess(this.a, (p, m) => this.onRequest(p, m));
    clearTimeout(this.process.idle);
    return this.process;
  }

  /** Nothing to do: close it after a while. */
  private rest(p: AcpProcess) {
    clearTimeout(p.idle);
    if (!p.dead && !p.running.size) p.idle = setTimeout(() => p.kill(), this.a.idleMs ?? IDLE_MS).unref();
  }

  /** The agent's session for this conversation, working as chosen on the phone. */
  private async open(p: AcpProcess, thread: string, system: string, mode: AgentMode): Promise<{ id: string; first: boolean }> {
    const want = this.h.choice?.() ?? {};
    let id = this.h.sessions.get(thread);
    const was = id ? this.tuned.get(id) : undefined;
    // A session keeps the model it was told. Only a new one goes by the person's own settings again.
    if (id && ((was?.model && !want.model) || (was?.effort && !want.effort))) id = undefined;
    let first = false;
    const where = { cwd: this.a.cwd ?? process.cwd(), mcpServers: [] };
    if (id && !p.open.has(id)) {
      this.a.instruct?.(system);
      const old = id;
      const r = await p.request("session/load", { ...where, sessionId: old }).catch((e) => {
        if (e instanceof AcpLost) throw e;
      });
      if (r) p.open.set(old, r.configOptions ?? []);
      else id = undefined; // it's gone: start over with what was said last
      if (r && this.a.instruct) this.told.set(thread, system);
    }
    if (!id) {
      this.a.instruct?.(system);
      const r = await p.request("session/new", where);
      id = String(r.sessionId);
      first = true;
      p.open.set(id, r.configOptions ?? []);
      this.h.sessions.set(thread, id);
      if (this.a.instruct) this.told.set(thread, system);
      else this.told.delete(thread);
    }
    await this.work(p, id, mode);
    if (want.model) await this.set(p, id, "model", want.model).catch(bad);
    if (want.effort) await this.set(p, id, "reasoning_effort", want.effort).catch(bad);
    if (want.model || want.effort) this.tuned.set(id, { ...want });
    return { id, first };
  }

  /** Set the mode, and make sure that it is. */
  private async work(p: AcpProcess, id: string, mode: AgentMode) {
    const o = this.a.modeOption;
    const now = () => p.open.get(id)?.find((x) => x.id === o.id)?.currentValue;
    let why: string | undefined;
    const go = async (m: AgentMode) => {
      if (now() === undefined) return m === "ask" && !this.a.mustSetMode; // an older one, which always asks
      const value = o.values[m];
      if (value === undefined) return false;
      await this.set(p, id, o.id, value).catch((e) => {
        if (e instanceof AcpLost) throw e;
        why ??= (e as Error).message;
      });
      return now() === value;
    };
    if (await go(mode)) return;
    // Its version or a company's rules. Ask instead, never do more than was chosen.
    if (mode !== "ask") this.h.onModeRefused?.(mode, why);
    if (mode === "ask" || !(await go("ask"))) throw new BadChoice("it can't be set to ask first");
  }

  private async set(p: AcpProcess, id: string, option: string, value: string) {
    const known = p.open.get(id)?.find((x) => x.id === option);
    if (known?.currentValue === value || (!known && option === "reasoning_effort")) return; // not every model has it
    const r = await p.request("session/set_config_option", { sessionId: id, configId: option, value });
    if (Array.isArray(r?.configOptions)) p.open.set(id, r.configOptions);
  }

  private ask(p: AcpProcess, id: string, text: string, turn: AgentTurn, onStatus: OnStatus): Promise<string> {
    return new Promise<string>((resolve, reject) => {
      let said = ""; // since it last did something
      let last = "";
      let spoke = false;
      let failures = 0;
      let error: string | undefined; // that ended the answer
      let trouble: string | undefined; // while it can't reach its model
      const next = () => {
        if (said.trim()) last = said.trim();
        said = "";
      };
      const r: Running = {
        asking: new Set(),
        calls: new Map(),
        stuck: (why) => {
          trouble = why;
          if (++failures >= STUCK) stop(why);
        },
        update: (u) => {
          failures = 0;
          trouble = undefined;
          if ((u.sessionUpdate === "tool_call" || u.sessionUpdate === "tool_call_update") && u.toolCallId) r.calls.set(u.toolCallId, { ...r.calls.get(u.toolCallId), ...u });
          if (u.sessionUpdate === "agent_message_chunk" && typeof u.content?.text === "string") {
            // Copilot's own notes to its screen, e.g. the name of a file it wrote.
            if (!u.messageId && /^Info: /.test(u.content.text)) return;
            // Copilot 1.0.129 hands over its errors as if it had said them, and ends as after an answer.
            if (!u.messageId && /^Error: /.test(u.content.text)) {
              error = u.content.text.slice(7).trim();
              return;
            }
            error = undefined; // it went on
            if (!said && spoke) turn.onText?.("\n");
            said += u.content.text;
            spoke = true;
            turn.onText?.(u.content.text);
          } else if (u.sessionUpdate === "plan") onStatus({ state: "working", ...planProgress((u.entries ?? []).map((x: any) => x?.status)) });
          else if (u.sessionUpdate === "tool_call") {
            next();
            error = undefined;
            delete r.no;
            onStatus({ state: "working", note: DOING[u.kind] ?? "using a tool" });
          } else if (u.sessionUpdate === "tool_call_update" && (u.status === "completed" || u.status === "failed")) onStatus({ state: "thinking" });
        },
        reject: (e) => (done(), reject(e)),
      };
      const stop = (why: string) => {
        if (r.stopped) return;
        r.stopped = true;
        for (const c of r.asking) c.abort();
        p.notify("session/cancel", { sessionId: id });
        // The next message waits until it has really stopped, but not forever.
        const force = setTimeout(() => p.kill("didn't stop"), 3000).unref();
        ended.then(() => clearTimeout(force));
        void ended.then(() => r.reject(new Error(trouble ?? why)));
      };
      const ms = this.a.timeoutMs ?? 3_600_000;
      // Waiting for the person doesn't count.
      const late = () => (r.asking.size ? void (timer = setTimeout(late, ms)) : stop(`${this.a.name} took longer than ${Math.round(ms / 1000)}s`));
      let timer = setTimeout(late, ms);
      const onAbort = () => stop("cancelled");
      const done = () => {
        clearTimeout(timer);
        for (const c of r.asking) c.abort();
        turn.signal?.removeEventListener("abort", onAbort);
        if (p.running.get(id) === r) p.running.delete(id);
        this.rest(p);
      };
      p.running.set(id, r);
      clearTimeout(p.idle);
      turn.signal?.addEventListener("abort", onAbort);
      const prompt = p.request("session/prompt", { sessionId: id, prompt: [{ type: "text", text }] });
      const ended = prompt.then(() => {}, () => {});
      if (turn.signal?.aborted) onAbort();
      prompt.then(
        () => {
          if (r.stopped) return;
          if (error) return r.reject(new Error(`${this.a.name} failed: ${error.slice(0, 300)}`));
          const silent = !said.trim();
          next();
          // Some stop right after a no, without a word.
          const reply = r.no && silent ? [last, SAID_NO[r.no]].filter(Boolean).join("\n") : last;
          if (!reply) return r.reject(new Error(`${this.a.name} gave no answer`));
          done();
          resolve(reply);
        },
        (e: Error) => !r.stopped && r.reject(e instanceof AcpLost ? e : new Error(`${this.a.name} failed: ${e.message.slice(0, 300)}`)),
      );
    });
  }

  /** The agent wants to do something it may not do by itself. */
  private async onRequest(p: AcpProcess, m: any): Promise<object | undefined> {
    if (m.method !== "session/request_permission") return;
    const no = { outcome: { outcome: "cancelled" } };
    const reject = m.params?.options?.find((o: any) => o.kind === "reject_once")?.optionId;
    const refuse = reject ? { outcome: { outcome: "selected", optionId: reject } } : no;
    const r = p.running.get(m.params?.sessionId);
    const it = r && describeAcp(m.params, r.calls.get(m.params.toolCall?.toolCallId));
    if (!r || r.stopped) return no;
    if (!it || !this.h.askFirst) {
      r.no = "nobody";
      return refuse;
    }
    const ctl = new AbortController();
    r.asking.add(ctl);
    const a = await this.h.askFirst(it.ask, ctl.signal).catch(() => "nobody" as const);
    r.asking.delete(ctl);
    if (r.stopped || a === "cancelled") return no;
    if (a === "allowed") return { outcome: { outcome: "selected", optionId: it.yes } };
    r.no = a;
    return refuse;
  }
}

class BadChoice extends Error {}
const bad = (e: Error) => {
  throw e instanceof AcpLost ? e : new BadChoice(e.message);
};
