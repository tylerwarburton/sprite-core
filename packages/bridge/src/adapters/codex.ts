import { planProgress, type Adapter, type AgentMode, type AgentTurn, type OnStatus } from "./types.js";
import { answerInFull, ASK_APPS, asksForApps, describeCodex, NO_APPS, type FileChange } from "./codex-actions.js";
import { closestEffort, model, recommend } from "../models.js";
import { InOrder } from "./in-order.js";
import { isPicture, type ChatFile } from "../files.js";
import { withPaths } from "../rich.js";
import { type Change, headerOf } from "../connect.js";
import { codexConnections } from "../connections.js";
import { onPath, run } from "./spawn.js";
import type { CliOptions } from "./claude-code.js";
import { HANDS, HANDS_KEY, type HandsAddress } from "../hands.js";
import { CodexServer, ServerLost, type ServerEvent } from "./codex-server.js";

export interface CodexOptions extends CliOptions {
  /**
   * How long Codex thinks. By default briefly for a quick question, and as the
   * person's own Codex settings say for real work. "config" always uses their
   * setting; low, medium, high... always uses that. Thinking chosen on the
   * phone takes its place.
   */
  effort?: string;
  /** how long a conversation rests before a big one is summarized */
  restMs?: number;
}

/**
 * Codex is told to look things up and to use its skills whenever one fits, so
 * by itself it reads OpenAI's docs to answer "who are you?".
 */
const DIRECT = [
  "Answer right away from what you already know whenever you can: small talk, questions about you, general knowledge, follow-ups.",
  "Don't run commands, open skills or search the web for those, and don't announce what you are about to do.",
  "When the answer depends on this computer or on current information, or the person asks you to do something, use all your tools and do the whole job.",
].join(" ");

/** Codex's sign that a message is real work, which deserves the person's own setting. */
const WORK = "<<<work>>>";
const ASK_WORK = [
  "Each message starts with little time to think.",
  `When it asks for real work, such as writing or changing code or files, debugging, research or a job with several steps, don't begin: reply with ${WORK} and then one short sentence that says what you are going to do.`,
  "That reply is the one exception to the rules above about how to reply. The person hears the sentence while they wait.",
  "You are then told to go ahead, with full time to think.",
  `A quick look at something needs no ${WORK}.`,
].join(" ");
const GO = `Go ahead and do the whole job now. Don't reply ${WORK} again.`;

export const LATER = "The person can't answer in the middle of this. Go on with the most sensible choice and say which one you made, or if you can't go on without the answer, ask in your final reply.";

/** A rule on the computer forbids Codex to ask. It should say so, not leave the person waiting for a question. */
const CANT_ASK = "A Codex rule on this computer (requirements.toml) keeps you from asking the person for permission. When something you tried is refused, don't look for a way around it: say what was refused, and that this rule is why you couldn't ask.";

/** What the phone shows while Codex is busy with something. */
const DOING: Record<string, string> = {
  commandExecution: "running a command",
  fileChange: "changing files",
  webSearch: "searching the web",
  mcpToolCall: "using a tool",
};

/** The mode's sandbox, by Codex's name for it. */
const SANDBOX: Record<AgentMode, string> = { ask: "read-only", auto: "workspace-write", full: "danger-full-access" };

/** The person's own limits for work in a folder, as Codex's config has them. */
interface Workspace { writable_roots?: string[]; network_access?: boolean; exclude_tmpdir_env_var?: boolean; exclude_slash_tmp?: boolean }

/**
 * Codex's own choices for each mode. ask: it can look around, and the person
 * allows everything else. auto: it works in its folder, and OpenAI's automatic
 * review decides on anything beyond that. full: no limits. In every mode the
 * person decides when an app from their account would send or change something
 * (`askApps`). Where Codex may not ask (`cantAsk`), it keeps the mode's sandbox
 * and refuses by itself what would have needed a yes.
 */
function access(mode: AgentMode, w: Workspace = {}, askApps = false, cantAsk = false) {
  const approvalPolicy = cantAsk ? "never" : "on-request";
  if (mode === "full") return { ...(askApps ? { approvalPolicy: "on-request", approvalsReviewer: "user" } : { approvalPolicy: "never" }), sandboxPolicy: { type: "dangerFullAccess" } };
  if (mode === "ask") return { approvalPolicy, approvalsReviewer: "user", sandboxPolicy: { type: "readOnly", networkAccess: false } };
  const sandboxPolicy = {
    type: "workspaceWrite", writableRoots: w.writable_roots ?? [], networkAccess: w.network_access ?? false,
    excludeTmpdirEnvVar: w.exclude_tmpdir_env_var ?? false, excludeSlashTmp: w.exclude_slash_tmp ?? false,
  };
  return { approvalPolicy, approvalsReviewer: "auto_review", sandboxPolicy };
}

/** After app-server failed to start, how long to use `codex exec` before trying it again. */
const EXEC_MS = 10 * 60_000;

/** Every open Codex thread keeps its own MCP servers running, so only the latest few stay open. */
const KEEP_OPEN = 3;

/**
 * Every message sends the whole conversation again, which costs time and plan
 * usage. Codex summarizes it only when it is nearly full, in the middle of a
 * reply. From this many tokens on it is asked to while nobody waits. Codex's
 * own instructions and tools alone can be 30,000.
 */
const BIG = 80_000;
/** A summary takes over a minute, so it waits until the person has really stopped, and longer after one that was cut short. */
const REST_MS = 5 * 60_000;
const REST_AGAIN = 12;

/** A conversation Codex is summarizing. */
interface Shrinking { turnId?: string; stop?: boolean; done: Promise<void>; over: () => void }

/** The person switched these tools on, so codex needs no OK for each. It reads the key from its environment. */
const handsArgs = (h: HandsAddress) => ["-c", `mcp_servers.${HANDS}.url="${h.url}"`, "-c", `mcp_servers.${HANDS}.bearer_token_env_var="${HANDS_KEY}"`, "-c", `mcp_servers.${HANDS}.default_tools_approval_mode="approve"`];

/** This codex wouldn't ask the person about apps. */
class CantAsk extends Error {}

/** A message being answered. */
interface Running {
  turn: AgentTurn;
  onStatus: OnStatus;
  turnId?: string;
  /** what it said last, and whether that was its answer */
  text: string;
  final: boolean;
  /** the start of what it is saying, kept back while it could still be the sign for real work */
  held?: string;
  /** real work: what Codex says along the way isn't sent, only its plan before and its answer after */
  work: boolean;
  mute?: boolean;
  /** some text already went to the person */
  spoke: boolean;
  error?: string;
  /** files it is about to change, by item */
  changes: Map<string, FileChange[]>;
  /** questions the person hasn't answered yet */
  asking: Map<number | string, AbortController>;
  /** started in Full auto */
  full: boolean;
  /** why it was stopped from here */
  stopped?: string;
  resolve: (t: string) => void;
  reject: (e: Error) => void;
}

/** Codex loads pictures itself, given the path, and makes large ones smaller. It opens every other file where it is. */
function split(turn: AgentTurn, shows = isPicture): { text: string; pictures: ChatFile[] } {
  const files = turn.files ?? [];
  const pictures = files.filter(shows);
  return { text: withPaths(turn.text, files.filter((f) => !pictures.includes(f))) || (pictures.length ? "See what I sent." : ""), pictures };
}

/**
 * OpenAI Codex CLI, using the person's own ChatGPT login. What it may do on
 * this computer is the mode chosen on the phone. Until one is chosen, a Codex
 * that the person set up to do everything without asking keeps doing so, and
 * any other asks. One Codex thread per OpenComs thread.
 *
 * `codex app-server` stays open between messages, so its MCP servers load once
 * and replies are streamed. If this codex can't do that, each message runs
 * `codex exec` instead.
 */
export class CodexAdapter implements Adapter {
  id = "codex";
  kind = "openai";
  name = "Codex";
  characterId = "codex";
  vendor = "chatgpt";
  auth = "subscription" as const;
  onMessage?: (m: { thread: string; text: string }) => void;
  askFirst?: Adapter["askFirst"];
  mode?: Adapter["mode"];
  onModeRefused?: Adapter["onModeRefused"];
  choice?: Adapter["choice"];
  readonly takes = ["image", "file"];
  readonly usesDevice = true;
  hands?: Adapter["hands"];
  /** where the running server was told the tools for the phone and watch are */
  private handsUrl?: string;
  readonly sessions = new Map<string, string>();
  /** what the person's own Codex settings allow; read when codex starts */
  private own?: AgentMode;
  private workspace?: Workspace;
  private server?: CodexServer;
  private settings?: Promise<void>;
  /** this codex can ask the person about apps; if not, it runs without them */
  private askApps = true;
  /** a rule on this computer lets Codex work only without asking; read when codex starts */
  cantAsk = false;
  /** this codex's app-server didn't start: use `codex exec` until then, and always with a test runner */
  private execUntil = 0;
  /** Codex threads the running server has open */
  private loaded = new Set<string>();
  /** and those it is opening again right now */
  private resuming = new Map<string, Promise<void>>();
  /** the instructions each conversation has been given */
  private told = new Map<string, string>();
  /** Codex threads that were last told to use a model, or thinking, chosen on the phone */
  private tuned = { model: new Set<string>(), effort: new Set<string>() };
  /** a Codex thread started ahead of time, not yet used by a conversation */
  private spare?: { system: string; told: string; id: Promise<string> };
  /** by Codex thread */
  private running = new Map<string, Running>();
  private queue = new InOrder();
  /** by Codex thread */
  private size = new Map<string, number>();
  private resting = new Map<string, NodeJS.Timeout>();
  private shrinking = new Map<string, Shrinking>();
  /** Codex threads whose last summary was cut short */
  private cutShort = new Set<string>();
  /** summaries we no longer wait for */
  private dropped = new Set<string>();
  constructor(private o: CodexOptions = {}) {
    if (o.runner) this.execUntil = Infinity;
  }

  available() {
    return onPath(this.o.bin ?? "codex");
  }

  offers(): AgentMode[] {
    return ["ask", "auto", "full"];
  }

  ownMode() {
    return this.own;
  }

  /** Messages in one conversation are answered one at a time. */
  send(turn: AgentTurn, onStatus: OnStatus): Promise<string> {
    onStatus({ state: "thinking" });
    return this.queue.run(turn.thread, () => this.answer(turn, onStatus));
  }

  /** Start codex and a first conversation, so the first message doesn't wait for either. */
  warm(system: string) {
    if (Date.now() < this.execUntil || (this.spare?.told === this.instructions(system) && this.server && !this.server.dead)) return;
    const connected = this.connect();
    // After a bridge restart the person most likely goes on where they were.
    const last = [...this.sessions.values()].at(-1);
    if (last) return void connected.then((s) => this.resume(s, last)).catch(() => {}); // the first message finds out
    const id = connected.then((s) => this.begin(s, system));
    id.catch(() => {});
    this.spare = { system, told: this.instructions(system), id };
  }

  close() {
    for (const t of this.resting.values()) clearTimeout(t);
    this.resting.clear();
    this.server?.close();
    this.server = undefined;
    this.spare = undefined;
  }

  /** What waits for a first message was told how messages go, which depends on how long Codex may think. */
  choiceChanged() {
    if (this.spare) this.warm(this.spare.system);
  }

  async models() {
    if (Date.now() < this.execUntil) return [];
    const s = await this.connect();
    const [{ config }, { data }] = await Promise.all([s.request("config/read", { cwd: this.o.cwd, includeLayers: false }), s.request("model/list", {})]);
    const list = (data as any[]).filter((m) => !m.hidden);
    // OpenAI's middle size for everyday work.
    return recommend(list.flatMap((m) => model(m.model, m.displayName, m.description, m.supportedReasoningEfforts?.map((e: any) => e?.reasoningEffort), config.model ? m.model === config.model : !!m.isDefault)), /^gpt-[\d.]+-sol$/);
  }

  async connections() {
    // Without it OpenComs runs one `codex exec` for each message, which can't be asked.
    if (Date.now() < this.execUntil) return undefined;
    const s = await this.connect();
    const servers: unknown[] = [];
    let cursor: string | undefined;
    do {
      const r = await s.request("mcpServerStatus/list", { cursor });
      servers.push(...r.data.filter((x: any) => x?.name !== HANDS)); // ours, not a connection of theirs
      cursor = r.nextCursor ?? undefined;
    } while (cursor && servers.length < 200);
    const { config } = await s.request("config/read", { cwd: this.o.cwd, includeLayers: false });
    return codexConnections(servers, config);
  }

  /** In the person's own config.toml, and also for what is running. */
  async changeConnection(c: Change) {
    const s = await this.connect();
    const path = `mcp_servers.${c.name}${c.action === "switch" ? ".enabled" : ""}`;
    const h = c.action === "add" ? headerOf(c) : undefined;
    const value = c.action === "add" ? { url: c.url, ...(h ? { http_headers: { [h[0]]: h[1] } } : {}) } : c.action === "switch" ? c.on : null;
    try {
      await s.request("config/value/write", { keyPath: path, value, mergeStrategy: "replace" });
      await s.request("config/mcpServer/reload", {});
    } catch {
      throw new Error("codex refused it");
    }
  }

  /** The thinking for every message alike. Undefined: little for a quick question, more for real work. */
  private get always(): string | undefined {
    const picked = this.choice?.().effort;
    if (!picked) return this.o.effort;
    return ["none", "minimal", "low"].includes(picked) ? picked : undefined;
  }

  private instructions(system: string) {
    return [system, DIRECT, ...(this.always ? [] : [ASK_WORK]), ...(this.cantAsk ? [CANT_ASK] : [])].join("\n\n");
  }

  /**
   * The thinking for real work: as chosen on the phone, or else the person's own
   * setting. It has to be named: Codex keeps the effort of the last message for
   * the next one.
   */
  private async ownEffort(s: CodexServer): Promise<string | undefined> {
    const c = this.choice?.() ?? {};
    if (c.effort) return c.effort;
    const { config, used } = await this.ownModel(s, c.model);
    const own = config.model_reasoning_effort;
    // Another model than the setting was made for may not know that level.
    if (own) return (c.model && closestEffort(own, used?.supportedReasoningEfforts?.map((e: any) => e.reasoningEffort))) || own;
    return used?.defaultReasoningEffort;
  }

  /** `chosen`, or the model of the person's own settings. */
  private async ownModel(s: CodexServer, chosen?: string) {
    const [{ config }, { data }] = await Promise.all([s.request("config/read", { cwd: this.o.cwd, includeLayers: false }), s.request("model/list", {})]);
    const id = chosen ?? config.model;
    return { config, used: (data as any[]).find((m) => (id ? m.model === id : m.isDefault)) };
  }

  /** The model to name with a message. After a choice was taken back that is the person's own, since Codex keeps the last one it was told. */
  private async modelFor(s: CodexServer, thread: string): Promise<string | undefined> {
    const picked = this.choice?.().model;
    if (picked) this.tuned.model.add(thread);
    if (picked || !this.tuned.model.has(thread)) return picked;
    const { config, used } = await this.ownModel(s);
    this.tuned.model.delete(thread);
    return config.model ?? used?.model;
  }

  private async answer(turn: AgentTurn, onStatus: OnStatus): Promise<string> {
    if (turn.signal?.aborted) throw new Error("cancelled");
    for (let again = false; Date.now() >= this.execUntil; again = true) {
      let s: CodexServer;
      try {
        s = await this.connect();
      } catch {
        this.execUntil = Date.now() + EXEC_MS;
        break;
      }
      let thread: string;
      try {
        thread = await this.open(s, turn);
        await this.stopShrinking(s, thread);
        await this.instruct(s, thread, turn);
      } catch (e) {
        // It died while it was idle, before it saw this message: once more with a new one.
        if (e instanceof ServerLost && !again) continue;
        throw new Error(`Codex failed: ${(e as Error).message.slice(0, 300)}`);
      }
      const { text, pictures } = split(turn);
      const always = this.always;
      if (this.choice?.().effort) this.tuned.effort.add(thread);
      if (always === "config") {
        // Nothing to name, unless the last message said something else.
        const own = this.tuned.effort.has(thread) ? await this.ownEffort(s).catch(() => undefined) : undefined;
        this.tuned.effort.delete(thread);
        return await this.ask(s, thread, turn, onStatus, text, own, pictures);
      }
      if (always) return await this.ask(s, thread, turn, onStatus, text, always, pictures);
      const quick = await this.ask(s, thread, turn, onStatus, text, "low", pictures);
      if (!quick.includes(WORK)) return quick;
      // Said at once, since the work can take minutes.
      const plan = quick.replaceAll(WORK, "").trim();
      if (plan) turn.onText?.(plan);
      onStatus({ state: "working", note: "working on it" });
      const own = await this.ownEffort(s).catch(() => undefined);
      return (await this.ask(s, thread, turn, onStatus, GO, own ?? "medium", [], true)).replaceAll(WORK, "").trim();
    }
    return this.exec(turn, onStatus);
  }

  private async connect(): Promise<CodexServer> {
    // It reads its settings only when it starts. What is running goes on as it is.
    if (this.server && this.hands?.()?.url !== this.handsUrl && !this.running.size) this.server.close();
    for (;;) {
      if (!this.server || this.server.dead) this.launch();
      const s = this.server!;
      const asks = this.askApps;
      try {
        await this.settings;
        return s;
      } catch (e) {
        // An older codex stops at a setting it doesn't know, or ignores it. Then it goes on without apps.
        if (!(e instanceof CantAsk) && !(asks && /apps\._default/.test((e as Error).message))) throw e;
        this.askApps = false;
        if (this.server === s) s.close();
      }
    }
  }

  private launch() {
    this.loaded.clear();
    this.resuming.clear();
    this.spare = undefined;
    const hands = this.hands?.();
    this.handsUrl = hands?.url;
    const s: CodexServer = new CodexServer(
      this.o.bin ?? "codex",
      this.o.cwd,
      (e) => this.server === s && this.onEvent(e),
      (e) => {
        if (this.server !== s && this.server) return;
        for (const r of [...this.running.values()]) r.reject(e);
        for (const t of [...this.shrinking.keys()]) this.shrunk(t);
      },
      (q) => this.onRequest(q),
      [...(this.askApps ? ASK_APPS : NO_APPS), ...(hands ? handsArgs(hands) : [])],
      hands && { [HANDS_KEY]: hands.key },
    );
    this.server = s;
    this.settings = s.ready.then(() => this.readSettings(s));
    this.settings.catch(() => {});
  }

  private async readSettings(s: CodexServer) {
    const config = (await s.request("config/read", { cwd: this.o.cwd, includeLayers: false }).catch((e) => {
      if (e instanceof ServerLost) throw e;
    }))?.config;
    // An older codex doesn't know this question. Then it's taken to be free to ask.
    const rules = (await s.request("configRequirements/read", undefined).catch((e) => {
      if (e instanceof ServerLost) throw e;
    }))?.requirements;
    const policies: unknown[] = rules?.allowedApprovalPolicies ?? [];
    this.cantAsk = policies.includes("never") && !policies.includes("on-request");
    // Without asking, Full auto would let apps act unasked.
    if (this.askApps && (this.cantAsk || !asksForApps(config))) throw new CantAsk();
    this.own = config?.sandbox_mode === "danger-full-access" && config.approval_policy === "never" ? "full" : undefined;
    this.workspace = config?.sandbox_workspace_write ?? undefined;
  }

  /** A new Codex thread. Each message says what it may do in it. */
  private async begin(s: CodexServer, system: string): Promise<string> {
    const r = await s.request("thread/start", { cwd: this.o.cwd, approvalPolicy: "never", developerInstructions: this.instructions(system) });
    this.opened(s, r.thread.id);
    return r.thread.id;
  }

  /** A first message can come while `warm` is still at it: both wait for the same one. */
  private resume(s: CodexServer, thread: string): Promise<void> {
    const under = this.resuming.get(thread);
    if (under) return under;
    const p = s.request("thread/resume", { threadId: thread, cwd: this.o.cwd, approvalPolicy: "never", excludeTurns: true })
      .then(() => this.opened(s, thread))
      .finally(() => {
        if (this.resuming.get(thread) === p) this.resuming.delete(thread);
      });
    this.resuming.set(thread, p);
    return p;
  }

  /** Remember an open thread, and let go of the one that was used longest ago. */
  private opened(s: CodexServer, thread: string) {
    this.loaded.delete(thread);
    this.loaded.add(thread);
    const idle = [...this.loaded].filter((t) => !this.running.has(t) && t !== thread);
    while (this.loaded.size > KEEP_OPEN && idle.length) {
      const old = idle.shift()!;
      this.loaded.delete(old);
      void s.request("thread/unsubscribe", { threadId: old }).catch(() => {});
    }
  }

  /** The Codex thread for this conversation, ready for a message. */
  private async open(s: CodexServer, turn: AgentTurn): Promise<string> {
    let thread = this.sessions.get(turn.thread);
    if (!thread) {
      const told = this.instructions(turn.system);
      const spare = this.spare?.told === told ? this.spare : undefined;
      if (spare) this.spare = undefined;
      thread = await (spare?.id.catch(() => this.begin(s, turn.system)) ?? this.begin(s, turn.system));
      this.told.set(turn.thread, told);
      this.sessions.set(turn.thread, thread);
      return thread;
    }
    if (!this.loaded.has(thread)) {
      await this.resume(s, thread);
    }
    else this.opened(s, thread);
    return thread;
  }

  private async instruct(s: CodexServer, thread: string, turn: AgentTurn) {
    // Codex ignores new instructions for a thread that exists, so they are added to it as a developer message.
    const told = this.instructions(turn.system);
    if (this.told.get(turn.thread) !== told) {
      const text = `These instructions from OpenComs replace the earlier ones:\n${told}`;
      await s.request("thread/inject_items", { threadId: thread, items: [{ type: "message", role: "developer", content: [{ type: "input_text", text }] }] }).catch((e) => {
        if (e instanceof ServerLost) throw e;
      }); // an older codex goes on with the earlier ones
      this.told.set(turn.thread, told);
    }
  }

  /** The reply is out. When the conversation has grown big and rests for a while, have Codex summarize it. */
  private rest(s: CodexServer, thread: string) {
    clearTimeout(this.resting.get(thread));
    if ((this.size.get(thread) ?? 0) < BIG || s.dead) return;
    const go = () => {
      this.resting.delete(thread);
      if (this.running.has(thread) || this.shrinking.has(thread) || s.dead || !this.loaded.has(thread)) return;
      let over = () => {};
      const done = new Promise<void>((r) => (over = r));
      this.shrinking.set(thread, { done, over });
      s.request("thread/compact/start", { threadId: thread }).catch(() => this.shrunk(thread));
    };
    this.resting.set(thread, setTimeout(go, (this.o.restMs ?? REST_MS) * (this.cutShort.has(thread) ? REST_AGAIN : 1)).unref());
  }

  /** The person wrote again: they come first, and the summary is made another time. */
  private async stopShrinking(s: CodexServer, thread: string) {
    clearTimeout(this.resting.get(thread));
    this.resting.delete(thread);
    const w = this.shrinking.get(thread);
    if (!w) return;
    w.stop = true;
    this.cutShort.add(thread);
    if (w.turnId) this.interrupt(s, thread, w.turnId);
    const late = setTimeout(() => this.shrunk(thread), 3000);
    await w.done;
    clearTimeout(late);
  }

  private interrupt(s: CodexServer, threadId: string, turnId: string) {
    void s.request("turn/interrupt", { threadId, turnId }).catch(() => {});
  }

  private shrunk(thread: string) {
    const w = this.shrinking.get(thread);
    if (w?.turnId) this.dropped.add(w.turnId);
    this.shrinking.delete(thread);
    w?.over();
  }

  private onShrinking(w: Shrinking, method: string, p: any) {
    if (method === "turn/started") {
      w.turnId = p.turn?.id;
      if (w.stop && w.turnId && this.server) this.interrupt(this.server, p.threadId, w.turnId);
    } else if (method === "item/completed" && p.item?.type === "contextCompaction") {
      this.size.delete(p.threadId);
      this.cutShort.delete(p.threadId);
      // Instructions that were added along the way may be gone.
      for (const [conversation, id] of this.sessions) if (id === p.threadId) this.told.delete(conversation);
    } else if (method === "turn/completed") this.shrunk(p.threadId);
  }

  private async ask(s: CodexServer, thread: string, turn: AgentTurn, onStatus: OnStatus, text: string, effort?: string, pictures: ChatFile[] = [], work = false): Promise<string> {
    const model = await this.modelFor(s, thread).catch(() => undefined);
    if (turn.signal?.aborted) throw new Error("cancelled");
    return new Promise<string>((resolve, reject) => {
      // Stopping before Codex named its turn waits for that name, which can come in two ways at once.
      let told = false;
      const interrupt = () => {
        if (!r.turnId || told) return;
        told = true;
        this.interrupt(s, thread, r.turnId);
      };
      const stop = (why: string) => {
        if (r.stopped) return;
        r.stopped = why;
        // The next message waits until Codex has really stopped, but not forever.
        interrupt();
        setTimeout(() => r.reject(new Error(why)), 3000).unref();
      };
      const ms = this.o.timeoutMs ?? 3_600_000;
      // Waiting for the person doesn't count.
      const late = () => (r.asking.size ? void (timer = setTimeout(late, ms)) : stop(`Codex took longer than ${Math.round(ms / 1000)}s`));
      let timer = setTimeout(late, ms);
      const onAbort = () => stop("cancelled");
      const done = () => {
        clearTimeout(timer);
        for (const c of r.asking.values()) c.abort();
        turn.signal?.removeEventListener("abort", onAbort);
        if (this.running.get(thread) === r) this.running.delete(thread);
        this.rest(s, thread);
      };
      const r: Running = {
        turn, onStatus, work, text: "", final: false, spoke: false, full: false, changes: new Map(), asking: new Map(),
        resolve: (t) => (done(), resolve(t)),
        reject: (e) => (done(), reject(e)),
      };
      this.running.set(thread, r);
      turn.signal?.addEventListener("abort", onAbort);
      const begin = (mode?: AgentMode): Promise<any> => {
        r.full = mode === "full";
        return s.request("turn/start", { threadId: thread, input: [{ type: "text", text, text_elements: [] }, ...pictures.map((f) => ({ type: "localImage", path: f.path }))], ...(model ? { model } : {}), ...(effort ? { effort } : {}), ...(mode ? access(mode, this.workspace, this.askApps, this.cantAsk) : {}) }).catch((e: Error) => {
          // An older codex, or a company's rules. Ask instead, never do more than was chosen.
          if (!mode || mode === "ask" || e instanceof ServerLost || !/approv|sandbox|permission|unknown variant/i.test(e.message)) throw e;
          this.onModeRefused?.(mode);
          return begin("ask");
        });
      };
      begin(this.mode?.()).then(
        (x) => {
          r.turnId ??= x?.turn?.id;
          if (r.stopped) interrupt();
        },
        (e: Error) => r.reject(e instanceof ServerLost ? e : new Error(`Codex failed: ${e.message.slice(0, 300)}`)),
      );
    });
  }

  /** Codex wants to do something it may not do by itself. */
  private async onRequest({ id, method, params: p }: { id: number | string; method: string; params: any }): Promise<object | undefined> {
    // A question in the middle of the work would hold up the reply, so it goes in the reply.
    if (method === "item/tool/requestUserInput") {
      return { answers: Object.fromEntries((p?.questions ?? []).map((q: { id: string }) => [q.id, { answers: [LATER] }])) };
    }
    const r = this.running.get(p?.threadId);
    const it = r && describeCodex(method, p, r.changes.get(p.itemId));
    if (!r || !it || !this.askFirst || r.stopped) return;
    const known = r.full && this.mode?.() === "full" ? answerInFull(method, p) : undefined;
    if (known) return known === "yes" ? it.yes : undefined;
    const ctl = new AbortController();
    r.asking.set(id, ctl);
    const a = await this.askFirst(it.ask, ctl.signal).catch(() => "nobody" as const);
    r.asking.delete(id);
    return a === "allowed" ? it.yes : undefined;
  }

  private onEvent({ method, params: p }: ServerEvent) {
    const w = this.shrinking.get(p?.threadId);
    if (w) return this.onShrinking(w, method, p);
    if (this.dropped.has(p?.turnId ?? p?.turn?.id)) return;
    if (method === "thread/tokenUsage/updated") return void this.size.set(p.threadId, p.tokenUsage?.last?.totalTokens ?? 0);
    const r = p?.threadId && this.running.get(p.threadId);
    if (method === "serverRequest/resolved") return r?.asking.get(p.requestId)?.abort();
    if (method === "turn/started" && r) r.turnId ??= p.turn?.id;
    const turnId = p?.turnId ?? p?.turn?.id;
    if (!r || (r.turnId && turnId && turnId !== r.turnId)) return this.unasked(method, p);
    if (method === "turn/plan/updated") return r.onStatus({ state: "working", ...planProgress((p.plan ?? []).map((x: any) => x?.status)) });
    const item = p.item;
    if (method === "item/agentMessage/delta") {
      if (r.mute) return;
      if (r.held === undefined) return this.say(r, p.delta);
      r.held += p.delta;
      if (!WORK.startsWith(r.held.trim().slice(0, WORK.length))) this.release(r);
    } else if (method === "item/started") {
      if (item?.type === "fileChange") r.changes.set(item.id, item.changes ?? []);
      // A new message is a new paragraph, not more of the last sentence.
      if (item?.type === "agentMessage") {
        r.mute = r.work && item.phase === "commentary";
        if (r.mute) return;
        if (r.spoke) r.turn.onText?.("\n");
        r.held = "";
      } else if (DOING[item?.type]) r.onStatus({ state: "working", note: item.type === "mcpToolCall" && item.server ? `using ${String(item.server).slice(0, 30)}` : DOING[item.type] });
    } else if (method === "item/completed") {
      if (item?.type === "agentMessage" && !item.text?.includes(WORK)) this.release(r);
      if (item?.type === "agentMessage" && item.text && (!r.final || item.phase === "final_answer")) {
        r.text = item.text;
        r.final = item.phase === "final_answer";
      } else if (DOING[item?.type]) r.onStatus({ state: "thinking" });
    } else if (method === "error") r.error = p.error?.message;
    else if (method === "turn/completed") {
      if (r.stopped) return r.reject(new Error(r.stopped));
      const error = p.turn?.error?.message ?? r.error;
      if (p.turn?.status === "completed" && r.text) return r.resolve(r.text);
      r.reject(new Error(`Codex failed: ${String(error ?? p.turn?.status ?? "no answer").slice(0, 300)}`));
      // A new sign-in or a fixed setting is only read at the start.
      if (!this.running.size) this.close();
    }
  }

  private say(r: Running, text: string) {
    r.spoke = true;
    r.turn.onText?.(text);
  }

  private release(r: Running) {
    if (r.held) this.say(r, r.held);
    r.held = undefined;
  }

  /** Codex went on by itself, e.g. when something it was waiting for finished. */
  private unasked(method: string, p: any) {
    if (method !== "item/completed" || p.item?.type !== "agentMessage" || p.item.phase !== "final_answer" || !p.item.text) return;
    const thread = [...this.sessions].find(([, id]) => id === p.threadId)?.[0];
    if (thread) this.onMessage?.({ thread, text: p.item.text });
  }

  /** One message with `codex exec --json`, which starts codex anew each time. It thinks as long as the person's settings say. */
  private async exec(turn: AgentTurn, onStatus: OnStatus): Promise<string> {
    const prev = this.sessions.get(turn.thread);
    const args = ["exec", "--json", "--skip-git-repo-check", "-c", `developer_instructions=${JSON.stringify(`${turn.system}\n\n${DIRECT}`)}`];
    const c = this.choice?.() ?? {};
    const effort = c.effort ?? (this.o.effort === "config" ? undefined : this.o.effort);
    if (c.model) args.push("-c", `model="${c.model}"`);
    if (effort) args.push("-c", `model_reasoning_effort="${effort}"`);
    // It can't ask this way, so what would need an OK doesn't happen.
    const mode = this.mode?.();
    if (mode) args.push("-c", `sandbox_mode="${SANDBOX[mode]}"`, "-c", 'approval_policy="never"', ...NO_APPS);
    if (this.o.cwd) args.push("-C", this.o.cwd);
    if (prev) args.push("resume", prev);
    // `--image` takes a comma for the start of another path.
    const { text, pictures } = split(turn, (f) => isPicture(f) && !f.path.includes(","));
    args.push(...pictures.map((f) => `--image=${f.path}`), "--", text);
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
        if (ev.type === "item.completed" && ev.item?.type === "command_execution") onStatus({ state: "thinking" });
        if (ev.type === "item.completed" && ev.item?.type === "agent_message" && ev.item.text) last = ev.item.text;
        if (ev.type === "turn.failed" || ev.type === "error") error = ev.error?.message ?? ev.message ?? "failed";
      },
    });
    if (!last) throw new Error(`Codex failed (exit ${r.code}): ${(error || r.stderr).slice(0, 300)}`);
    // A conversation from before the fallback still knows the sign.
    if (last.trim() === WORK && turn.text !== GO) return this.exec({ ...turn, text: GO, files: undefined }, onStatus);
    return last;
  }
}
