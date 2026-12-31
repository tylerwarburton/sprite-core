import { makeEnvelope, ulid, type AgentInfo, type AnswerBody, type Envelope, type StatusBody, type UserMsgBody } from "@opencoms/relay";
import type { Adapter, ChatMsg } from "./adapters/types.js";
import { Begun } from "./begun.js";
import { Chats, wantsNewChat } from "./chats.js";
import { FileBox, MAX_ATTACHMENTS, type ChatFile, type FilePart } from "./files.js";
import { builtInNote, fromWatch, MAX_WISHES, WATCH_MARK, withWishes } from "./note.js";
import { OpeningStream, toRichMsg } from "./rich.js";
import { SentenceStream, toAgentMsg, type ReplyPart } from "./emotion.js";
import { mailNote, MailStream, mergeMail, Outbox, QUESTION_MS, takeMail, type Mail } from "./mail.js";
import { type BodyCrypto, RelayLink } from "./link.js";
import { proofMatches, type Claim } from "./pair-proof.js";
import type { ApprovalDesk } from "./approvals.js";
import type { ModelDesk } from "./models.js";
import type { SetupHost } from "./setup.js";
import { scrub } from "./log-file.js";
import { Hands, NEW_CHAT, readAnswer, type DeviceAction, type DeviceAnswer } from "./hands.js";

export interface BridgeOptions {
  relayUrl: string;
  /** see LinkOptions */
  move?: () => Promise<string | undefined>;
  pair: string;
  token: string;
  crypto: BodyCrypto;
  adapters: Adapter[];
  /** default agent when a msg.user has no `agent` */
  defaultAgent?: string;
  /** the person's own words on how an agent should answer. Without it, a restart forgets them until the next message */
  wishes?: { get: (agent: string) => string | undefined; set: (agent: string, words: string) => void };
  /** which agents may use the phone and watch, as last said by the phone. Without it, a restart forgets them until the next message */
  hands?: { get: (agent: string) => boolean; set: (agent: string, on: boolean) => void };
  /** how long the device gets to say what became of something */
  deviceWaitMs?: number;
  /** A phone paired. `verified` is true once it proved it read our QR. */
  onDeviceJoined?: (info: { deviceName: string; devicePub: string | null; verified: boolean }) => void;
  /** our own public key, part of the pairing proof */
  bridgePub?: string;
  /** the code being shown now; a phone must prove it read this one */
  claim?: Claim;
  /** lets a verified phone link and unlink AIs on this computer */
  setup?: SetupHost;
  /** lets a verified phone allow or deny what an agent wants to do */
  approvals?: ApprovalDesk;
  /** lets a verified phone choose each agent's model and thinking */
  models?: ModelDesk;
  /** how long a phone has to prove itself before we say so in the log */
  proofWaitMs?: number;
  /** `kept` is for the log file, when `m` holds something someone wrote */
  log?: (m: string, kept?: string) => void;
  historyTurns?: number;
  /** only waits for answers to its own questions, beside the bridge that runs the agents */
  answersOnly?: boolean;
  /** where files that go with messages are kept; without it, messages are text only */
  filesDir?: string;
  /** where inbox messages for later, and questions without an answer yet, are kept; without it, a restart forgets them */
  outboxFile?: string;
  /** where the ids of messages an agent was given are kept; without it, one that a restart cut short runs again */
  begunFile?: string;
  /** where it is kept which conversation each agent is in; without it, a restart goes back to the first one */
  chatsFile?: string;
  /** conversations from before an update */
  memory?: BridgeMemory;
}

/** What a restart would otherwise forget. Handed to the next version in memory, never written to disk. */
export interface BridgeMemory {
  history: [thread: string, turns: ChatMsg[]][];
  /** agent id -> its own session for each conversation */
  sessions: Record<string, [thread: string, session: string][]>;
}

/**
 * The bridge core: receives device envelopes from the relay, runs the right
 * agent adapter, and sends status + replies back (SPEC.md §3 rules).
 */
export class Bridge {
  link: RelayLink;
  private tidying?: NodeJS.Timeout;
  private history = new Map<string, ChatMsg[]>();
  private answerWaiters = new Map<string, (a: AnswerBody) => void>();
  private log: (m: string, kept?: string) => void;
  private adapters: Adapter[];
  private claim?: Claim;
  private answering = 0;
  /** what agents are working on now, by the id of the message, so a `stop` can end it */
  private running = new Map<string, { ctl: AbortController; agent?: string }>();
  /** the messages being answered, newest last, and what the device they came from lets the agent do */
  private asked = new Map<string, { agent: string; thread: string; can: string[]; startOver?: true }>();
  private hands = new Hands((agent, a) => this.onDevice(agent, a));
  private mayUse = new Map<string, boolean>();
  /** what the device was asked to do, until it says what became of it */
  private doing = new Map<string, (a: DeviceAnswer) => void>();
  /** when the last message came in or its answer went out, ms */
  lastActive = Date.now();
  private phoneSeen = 0;
  private joining?: { name: string; timer: NodeJS.Timeout };
  private groupsChecked = 0;
  private files?: FileBox;
  private outbox: Outbox;
  private begun: Begun;
  private chats: Chats;
  /** what the phone last said it can show; the current app shows all of it */
  private shows = ["markdown", "image", "video", "audio", "file", "reply", "timer", "tel", "geo"];
  private wishes = new Map<string, string>();

  /** requests waiting for the person's OK, as last sent */
  private waiting = new Set<string>();

  constructor(private o: BridgeOptions) {
    this.log = o.log ?? (() => {});
    this.link = new RelayLink({ relayUrl: o.relayUrl, move: o.move, pair: o.pair, token: o.token, onEnvelope: (e) => this.handle(e), log: this.log });
    this.adapters = o.adapters;
    if (o.filesDir) this.files = new FileBox(o.filesDir, { request: (id, part) => this.send("file.get", { id, part }) });
    this.outbox = new Outbox({ file: o.outboxFile, send: (m, to) => this.sendMail(m, to), log: this.log });
    this.begun = new Begun(o.begunFile, this.log);
    this.chats = new Chats(o.chatsFile, this.log);
    this.claim = o.claim;
    if (Array.isArray(o.memory?.history)) this.history = new Map(o.memory.history);
    if (o.approvals) o.approvals.agents = () => this.adapters;
    if (o.models) {
      o.models.agents = () => this.adapters;
      o.models.onChange = (state) => void (o.crypto.secure && o.crypto.ready && this.send("models.state", state).catch(() => {}));
    }
    for (const a of o.adapters) this.listen(a);
    if (o.setup) o.setup.onChange = (state) => void this.send("setup.state", state).catch(() => {});
    if (o.approvals) o.approvals.onChange = (state) => {
      const open = state.items.filter((i) => i.state === "open").map((i) => i.id);
      // Only a request the person hasn't been told about wakes the phone.
      const wake = open.some((id) => !this.waiting.has(id)) || undefined;
      this.waiting = new Set(open);
      if (o.crypto.secure && o.crypto.ready) void this.send("approvals.state", state, { wake }).catch(() => {});
    };
  }

  /** Someone is waiting for an answer, on either side, or one waits for the connection. */
  get busy() {
    return this.answering > 0 || this.answerWaiters.size > 0 || this.link.holding || !!this.o.setup?.busy || !!this.o.approvals?.busy;
  }

  memory(): BridgeMemory {
    return { history: [...this.history], sessions: Object.fromEntries(this.adapters.filter((a) => a.sessions?.size).map((a) => [a.id, [...a.sessions!]])) };
  }

  /** Messages the agent sends without being asked. */
  private listen(a: Adapter) {
    const desk = this.o.approvals;
    if (desk) {
      a.askFirst = (r, signal) => desk.ask({ id: a.id, name: brandName(a) }, r, signal);
      a.mode = () => desk.mode(a);
      a.onModeRefused = (mode, why) => desk.refused(a, mode, why);
    }
    if (a.usesDevice) a.hands = () => (this.handsOn(a) ? this.hands.for(a.id) : undefined);
    const models = this.o.models;
    if (models) a.choice = () => models.choice(a);
    for (const [thread, id] of this.o.memory?.sessions?.[a.id] ?? []) if (!a.sessions?.has(thread)) a.sessions?.set(thread, id);
    a.onMessage = ({ thread, text }) => void this.unasked(a, thread, text).catch((e) => this.log(`${a.name}: couldn't send a message: ${(e as Error).message}`));
  }

  /** Something the agent says that isn't the reply to a message. */
  private async unasked(a: Adapter, thread: string, raw: string) {
    const { text, mail } = takeMail(raw);
    if (text.trim()) await this.send("msg.agent", this.reply(a, text), { agent: a.id, thread }, true);
    this.post(mail, a.id, thread);
  }

  /** Into the person's inbox, now or later. */
  private post(mail: Mail[], agent: string, thread: string) {
    for (const m of mail) this.outbox.add(m, agent, thread);
  }

  private async sendMail(m: Mail, { agent, thread }: { agent: string; thread: string }) {
    const a = this.adapters.find((x) => x.id === agent);
    if (m.kind === "message") {
      const body = a ? this.reply(a, m.text) : toAgentMsg(m.text);
      await this.send("msg.agent", { ...body, ...(m.urgent ? { urgent: m.urgent } : {}) }, { agent, thread });
    } else {
      const id = "q_" + ulid();
      this.outbox.waitFor({ id, agent, thread, text: m.text });
      await this.send("ask", { questionId: id, text: m.text, options: m.options, allowFreeText: !m.options, expiresAt: Date.now() + QUESTION_MS }, { agent, thread });
    }
    this.log(`${a?.name ?? agent} sent a ${m.kind} to the inbox`);
  }

  /** The person answered a question the agent left in the inbox. The agent hears it as their next message. */
  private async onAnswer(q: { agent: string; thread: string; text: string }, said: string) {
    const a = this.adapters.find((x) => x.id === q.agent);
    if (!a) return this.log(`an answer came for ${q.agent}, which isn't linked any more`);
    const text = `[My answer to the question you put in my inbox: ${JSON.stringify(q.text)}]\n${said}`;
    const hist = this.history.get(q.thread) ?? [];
    try {
      const raw = await a.send({ text, thread: q.thread, history: hist.slice(), system: this.system(a, await this.model(a)) }, () => {});
      this.remember(q.thread, text, raw);
      await this.unasked(a, q.thread, raw);
      this.log(`${a.name} got an answer from the inbox`);
    } catch (e) {
      const note = scrub((e as Error).message).slice(0, 200);
      this.log(`${a.id} error: ${note}`);
      await this.send("msg.agent", toAgentMsg(`<<<sad>>>I got your answer, but couldn't go on. ${note}`), { agent: a.id, thread: q.thread }, true);
    }
  }

  private remember(thread: string, user: string, assistant: string, files?: ChatFile[]) {
    const hist = this.history.get(thread) ?? [];
    hist.push({ role: "user", content: user, ...(files?.length ? { files } : {}) }, { role: "assistant", content: assistant });
    this.history.set(thread, hist.slice(-(this.o.historyTurns ?? 20) * 2));
  }

  /** A new pairing code is on screen; the previous one no longer counts. */
  setClaim(claim: Claim | undefined) {
    this.claim = claim;
  }

  /** Swap agents while running. An agent that stays must be the same object, since it holds its conversations. */
  async setAdapters(next: Adapter[]) {
    this.swap(next);
    if (this.o.crypto.ready) await this.send("agents.list.result", { agents: this.agents() });
  }

  private swap(next: Adapter[]) {
    const old = this.adapters;
    this.adapters = next;
    for (const a of old) if (!next.includes(a)) a.close?.();
    for (const a of next) {
      if (old.includes(a)) continue;
      this.listen(a);
      this.o.models?.forget(a);
      a.warm?.(this.system(a));
    }
    this.o.models?.start();
  }

  /** Agents that come in groups (OpenClaw) can be added, removed or renamed there at any time. */
  private async recheckGroups() {
    if (Date.now() - this.groupsChecked < 30_000) return;
    this.groupsChecked = Date.now();
    const before = JSON.stringify(this.agents());
    for (const a of this.adapters.filter((x) => x.siblings)) {
      if (!(await a.available().catch(() => false)) || !this.adapters.includes(a)) continue;
      this.swap(this.adapters.filter((x) => !x.id.startsWith(`${a.id}:`)).flatMap((x) => (x === a ? [a, ...a.siblings!()] : [x])));
    }
    if (JSON.stringify(this.agents()) !== before) await this.send("agents.list.result", { agents: this.agents() });
  }

  /** Whose agents can be talked to right now. */
  vendors(): string[] {
    return this.adapters.flatMap((a) => a.vendor ?? []);
  }

  /** Which agent uses this vendor's plan right now. */
  agentOf(vendor: string): string | undefined {
    return this.adapters.find((a) => a.vendor === vendor && a.auth === "subscription")?.id;
  }

  /** How much of this AI's plan is used, if its tool reports it. */
  async usage(vendor: string) {
    return this.adapters.find((a) => a.vendor === vendor && a.usage)?.usage?.();
  }

  async start() {
    if (this.adapters.some((a) => a.usesDevice) && this.o.crypto.secure) await this.hands.start().catch((e) => this.log(`agents can't use the phone and watch: ${(e as Error).message}`));
    this.files?.tidy();
    // It can run for months, and what was sent is promised to go after a week.
    this.tidying = setInterval(() => this.files?.tidy(), 24 * 60 * 60_000).unref();
    if (!this.o.answersOnly) this.outbox.start();
    for (const a of this.adapters) a.warm?.(this.system(a));
    this.o.approvals?.start();
    this.o.models?.start();
    return this.link.connect();
  }
  stop() {
    this.link.close();
    this.hands.stop();
    this.outbox.stop();
    clearInterval(this.tidying);
    clearTimeout(this.joining?.timer);
    this.o.setup?.stop();
    this.o.approvals?.stop();
    for (const a of this.adapters) a.close?.();
  }

  /** Lists, tables and files need somewhere to keep them and a phone that shows them. */
  private get rich() {
    return !!this.files && this.shows.includes("markdown");
  }

  /** What an agent is told right now, before the person's own words. */
  private note(a: Adapter, model?: string) {
    // An agent with tools for these needs no buttons for them.
    const shows = this.handsOn(a) ? this.shows.filter((s) => s !== "timer" && s !== "geo") : this.shows;
    return builtInNote(a, this.rich ? shows : [], model);
  }

  private wishesFor(a: Adapter) {
    if (!this.wishes.has(a.id)) this.wishes.set(a.id, this.o.wishes?.get(a.id) ?? "");
    return this.wishes.get(a.id);
  }

  /** The person's own words, which come with each message. An older app doesn't send any. */
  private hearWishes(a: Adapter, words: unknown) {
    if (typeof words !== "string") return;
    const next = words.trim().slice(0, MAX_WISHES);
    if (next === this.wishesFor(a)) return;
    this.wishes.set(a.id, next);
    this.o.wishes?.set(a.id, next);
  }

  private handsOn(a: Adapter) {
    if (!this.mayUse.has(a.id)) this.mayUse.set(a.id, !!this.o.hands?.get(a.id));
    return this.mayUse.get(a.id)!;
  }

  /** What the agent may do on the device this message came from. Only a phone that proved itself can allow anything. */
  private hearCan(a: Adapter, can: unknown): string[] {
    const list = a.usesDevice && this.o.crypto.secure && Array.isArray(can) ? can.map(String) : [];
    if (list.length > 0 !== this.handsOn(a)) {
      this.mayUse.set(a.id, list.length > 0);
      this.o.hands?.set(a.id, list.length > 0);
    }
    return list;
  }

  /** An agent does something on the device it is being talked to from. */
  private async onDevice(agent: string, a: DeviceAction): Promise<DeviceAnswer> {
    const now = [...this.asked].filter(([, m]) => m.agent === agent).at(-1);
    if (!now) return { state: "nobody" };
    const [ref, { thread, can }] = now;
    if (!can.length) return { state: "off" };
    if (a.action === NEW_CHAT) {
      // Only once the reply is out: the phone draws its line under the last message.
      now[1].startOver = true;
      return { state: "done" };
    }
    if (!can.includes(a.action)) return { state: "cant" };
    const env = makeEnvelope({ pair: this.o.pair, from: "bridge", type: "device.do", body: { ref, ...a }, agent, thread });
    const answer = await new Promise<DeviceAnswer>((resolve) => {
      const timer = setTimeout(() => resolve({ state: "silent" }), this.o.deviceWaitMs ?? 20_000);
      this.doing.set(env.id, (x) => (clearTimeout(timer), resolve(x)));
      this.link.send(this.o.crypto.seal(env)).catch(() => {});
    });
    this.doing.delete(env.id);
    this.log(`${agent} used the device (${a.action}): ${answer.state}`);
    return answer;
  }

  private system(a: Adapter, model?: string) {
    return a.ownNote ? "" : withWishes(this.note(a, model), this.wishesFor(a));
  }

  /** The note must not hold up a message: an agent that can't say its model now goes without. */
  private model(a: Adapter) {
    return a.runs?.().catch(() => undefined);
  }

  private reply(a: Adapter, raw: string, replyTo?: string) {
    return this.rich ? toRichMsg(raw, { files: this.files!, local: a.localFiles, log: this.log }, replyTo) : toAgentMsg(raw, replyTo);
  }

  /** The files that came with a message, fetched from the phone. */
  private async fetchFiles(a: Adapter, body: UserMsgBody | undefined): Promise<ChatFile[]> {
    const list = Array.isArray(body?.attachments) ? body.attachments.slice(0, MAX_ATTACHMENTS) : [];
    if (!list.length) return [];
    if (!this.files || !a.takes?.length) throw new Error(`${a.name} can't take pictures or files here yet.`);
    const no = list.find((x) => !a.takes!.includes(x.kind));
    if (no) throw new Error(`${a.name} can't take ${no.name ?? "that"}.`);
    const got: ChatFile[] = [];
    for (const x of list) got.push(await this.files.receive(x));
    return got;
  }

  agents(): AgentInfo[] {
    return this.adapters.map((a) => ({ id: a.id, name: a.name, kind: a.kind, characterId: a.characterId, online: true, ...(a.vendor ? { vendor: a.vendor } : {}), ...(a.auth ? { auth: a.auth } : {}), ...(a.primary ? { primary: true } : {}), ...(this.files && a.takes?.length ? { takes: a.takes } : {}), ...(a.usesDevice && this.o.crypto.secure ? { usesDevice: true as const } : {}) }));
  }

  async send<B>(type: string, body: B, extra: { agent?: string; thread?: string; wake?: true } = {}, keep = false) {
    const env = makeEnvelope({ pair: this.o.pair, from: "bridge", type, body, ...extra });
    await this.link.send(this.o.crypto.seal(env), keep);
    return env;
  }

  /** Agent/script-initiated message to the wrist (`opencoms say`). */
  say(text: string, agent = "echo", o: { thread?: string; urgent?: string } = {}) {
    const urgent = o.urgent?.trim().slice(0, 80);
    return this.send("msg.agent", { ...toAgentMsg(text), ...(urgent ? { urgent } : {}) }, { agent, thread: o.thread });
  }

  /** Ask the person a question; resolves with the answer or null on timeout. */
  async ask(text: string, o: { options?: string[]; agent?: string; timeoutMs?: number } = {}): Promise<AnswerBody | null> {
    const questionId = "q_" + ulid();
    const timeoutMs = o.timeoutMs ?? 900_000;
    const p = new Promise<AnswerBody | null>((resolve) => {
      const t = setTimeout(() => {
        this.answerWaiters.delete(questionId);
        resolve(null);
      }, timeoutMs);
      this.answerWaiters.set(questionId, (a) => {
        clearTimeout(t);
        resolve(a);
      });
    });
    await this.send("ask", { questionId, text, options: o.options, allowFreeText: !o.options?.length, expiresAt: Date.now() + timeoutMs }, { agent: o.agent ?? "echo" });
    return p;
  }

  /** False means the envelope isn't for this one. */
  async handle(raw: Envelope): Promise<void | boolean> {
    if (this.o.answersOnly && raw.type !== "answer") return false;
    if (raw.type === "pair.done" && raw.from === "relay") {
      const b = raw.body as { deviceName: string; devicePub: string | null };
      if (!this.o.crypto.secure) {
        this.o.onDeviceJoined?.({ ...b, verified: false });
        return;
      }
      // Only the relay's word so far: wait for the phone's own proof (pair.accept).
      clearTimeout(this.joining?.timer);
      const timer = setTimeout(() => this.log(`${b.deviceName} scanned the code but didn't finish pairing. Update the OpenComs phone app, then scan a new code (type "qr").`), this.o.proofWaitMs ?? 20_000);
      timer.unref();
      this.joining = { name: b.deviceName, timer };
      return;
    }
    if (raw.type === "pair.accept") return this.onPairAccept(raw);
    let env: Envelope;
    try {
      env = this.o.crypto.open(raw);
    } catch (e) {
      this.log(`dropped ${raw.type}: ${(e as Error).message}`);
      return this.o.answersOnly ? false : undefined;
    }
    if (env.from !== "phone" && env.from !== "watch") return this.log(`dropped ${env.type} from ${env.from}`);
    this.sawPhone();
    switch (env.type) {
      case "setup.get":
      case "setup.do": {
        // The watch never runs setup, and neither does a phone we can't be sure of.
        if (!this.o.setup || env.from !== "phone" || !this.o.crypto.secure) return this.log(`ignored ${env.type}`);
        const state = env.type === "setup.do" ? await this.o.setup.do(env.id, env.body) : await this.o.setup.state();
        await this.send("setup.state", state);
        return;
      }
      case "approvals.get":
      case "approvals.do": {
        if (env.from !== "phone" || !this.o.crypto.secure) return this.log(`ignored ${env.type}`);
        const host = this.o.approvals;
        await this.send("approvals.state", !host ? { session: "none", access: "unavailable", items: [] } : env.type === "approvals.do" ? await host.do(env.body) : host.state());
        return;
      }
      case "models.get":
      case "models.set": {
        if (env.from !== "phone" || !this.o.crypto.secure) return this.log(`ignored ${env.type}`);
        const desk = this.o.models;
        await this.send("models.state", !desk ? { session: "none", agents: [] } : env.type === "models.set" ? await desk.set(env.body) : desk.state());
        return;
      }
      case "note.get": {
        if (env.from !== "phone" || !this.o.crypto.secure) return this.log(`ignored ${env.type}`);
        const agent = String((env.body as { agent?: unknown } | null)?.agent ?? "").slice(0, 128);
        const a = this.adapters.find((x) => x.id === agent);
        const note = a && !a.ownNote ? this.note(a, await this.model(a)) : undefined;
        await this.send("note.state", { agent, ...(note ? { note } : {}) });
        return;
      }
      case "file.get": {
        const p = (await this.files?.part(env.body as { id?: unknown; part?: unknown })) ?? { ...(env.body as FilePart), error: "That file is gone." };
        await this.send("file.part", p);
        return;
      }
      case "file.part":
        return this.files?.onPart(env.body as FilePart);
      case "agents.list":
        await this.send("agents.list.result", { agents: this.agents() });
        // Answer with what we know first; a second list follows only if something changed.
        void this.recheckGroups().catch((e) => this.log(`couldn't check for new agents: ${(e as Error).message}`));
        return;
      case "thread.new": {
        const agent = (env.body as { agent?: string })?.agent ?? env.agent;
        if (this.adapters.some((a) => a.id === agent)) await this.newChat(agent!);
        else await this.send("thread.new.result", { thread: "t_" + ulid(), agent }, { agent });
        return;
      }
      case "answer": {
        const a = env.body as AnswerBody;
        if (this.o.answersOnly && !this.answerWaiters.has(a.questionId)) return false;
        this.answerWaiters.get(a.questionId)?.(a);
        if (this.answerWaiters.delete(a.questionId)) return;
        const q = this.outbox.answered(a.questionId);
        const said = (a.choice ?? a.text ?? "").trim();
        if (!q || !said) return;
        this.answering++;
        try {
          return await this.onAnswer(q, said);
        } finally {
          this.answering--;
          this.lastActive = Date.now();
        }
      }
      case "stop": {
        if (env.from !== "phone" && env.from !== "watch") return this.log(`ignored ${env.type}`);
        this.running.get(String((env.body as { ref?: unknown } | null)?.ref))?.ctl.abort();
        return;
      }
      case "device.did": {
        if (!this.o.crypto.secure) return this.log(`ignored ${env.type}`);
        this.doing.get(String((env.body as { ref?: unknown } | null)?.ref))?.(readAnswer(env.body));
        return;
      }
      case "msg.user":
        this.answering++;
        try {
          const was = this.begun.begin(env.id);
          if (was === "new") await this.onUserMessage(env as Envelope<UserMsgBody>);
          else if (was === "cut short") await this.cutShort(env);
          this.begun.finish(env.id);
          return;
        } finally {
          this.answering--;
          this.lastActive = Date.now();
        }
      case "ping":
      case "pong":
        return;
      case "unsupported":
        return this.log(`the phone app is too old for ${(env.body as { type?: string })?.type ?? "a message"}. Update it.`);
      case "voice.get":
        // Speech keys live in the phone app now. An older app asks here, and stops when it hears this.
        this.log("the phone app is too old: it looks for a speech key on this computer. Update it.");
        await this.send("unsupported", { type: env.type, ref: env.id });
        return;
      default:
        // Say so, or the other side waits for an answer that never comes.
        this.log(`"${env.type}" needs a newer version of OpenComs on this computer`);
        await this.send("unsupported", { type: env.type.slice(0, 64), ref: env.id });
    }
  }

  /** One line when the phone shows up, so a quiet log means the phone really is quiet. */
  private sawPhone() {
    if (Date.now() - this.phoneSeen > 10 * 60_000) this.log("The phone app is connected to this computer.");
    this.phoneSeen = Date.now();
  }

  private onPairAccept(raw: Envelope) {
    const b = raw.body as { devicePub?: string; proof?: string } | null;
    const c = this.claim;
    const parts = { secret: c?.secret ?? "", pair: this.o.pair, bridgePub: this.o.bridgePub ?? "", devicePub: String(b?.devicePub ?? "") };
    if (!this.o.crypto.secure || raw.from !== "phone" || !c || !this.o.bridgePub || c.expiresAt < Date.now() || !proofMatches(parts, b?.proof)) {
      this.log("ignored a phone that couldn't show it scanned the current code. Type \"qr\" for a new one.");
      return;
    }
    this.claim = undefined;
    clearTimeout(this.joining?.timer);
    this.o.crypto.setPeer(parts.devicePub);
    this.o.onDeviceJoined?.({ deviceName: this.joining?.name ?? "phone", devicePub: parts.devicePub, verified: true });
    this.joining = undefined;
  }

  /** The restart may have come in the middle of anything, so it's the person who decides whether to do it again. */
  private async cutShort(env: Envelope) {
    this.log(`${env.agent ?? "an agent"}: a message from before the restart was not run again`);
    const to = { agent: env.agent, thread: env.thread };
    const note = "OpenComs restarted on your computer before I finished this. I didn't start it again. Send it again if you still want it.";
    await this.send("status", { state: "error", note, ref: env.id }, to).catch(() => {});
    await this.send("msg.agent", toAgentMsg(`<<<sad>>>${note}`, env.id), to, true);
  }

  /**
   * From the next message on, this agent knows nothing of what was said before
   * in OpenComs. What it is still doing goes on in the old conversation, and
   * its own memory outside the chat stays. The phone draws a line under the
   * last message when it hears of it.
   */
  async newChat(agent: string): Promise<string> {
    const thread = this.chats.start(agent);
    this.log(`${agent}: new chat`);
    await this.send("thread.new.result", { thread, agent }, { agent, thread }, true);
    return thread;
  }

  /** The person said it, so no agent has to understand it. */
  private async startOver(env: Envelope<UserMsgBody>, a: Adapter) {
    const goesOn = [...this.running.values()].some((r) => r.agent === a.id);
    const to = { agent: a.id, thread: this.chats.current(a.id) ?? env.thread ?? `t_${a.id}` };
    await this.send("status", { state: "received", ref: env.id }, to).catch(() => {});
    await this.send("msg.agent", toAgentMsg(`New chat started.${goesOn ? " I'll still finish what I'm working on." : ""}`, env.id), to, true);
    await this.newChat(a.id);
    await this.send("status", { state: "done", ref: env.id }, to).catch(() => {});
  }

  private async onUserMessage(env: Envelope<UserMsgBody>) {
    const arrived = Date.now();
    const preferred = this.adapters.find((a) => a.id === this.o.defaultAgent) ?? this.adapters.find((a) => a.kind !== "mock") ?? this.adapters[0];
    const agentId = env.agent ?? preferred?.id;
    const adapter = this.adapters.find((a) => a.id === agentId);
    const text = env.body?.text?.trim() ?? "";
    if (adapter && !env.body?.attachments?.length && wantsNewChat(text)) return this.startOver(env, adapter);
    const thread = this.chats.current(agentId) ?? env.thread ?? `t_${agentId}`;
    const ctl = new AbortController();
    const stopped = new Promise<never>((_, no) => ctl.signal.addEventListener("abort", () => no(new Error("stopped"))));
    stopped.catch(() => {}); // it may come while nobody waits for it
    this.running.set(env.id, { ctl, agent: agentId });
    let progress: StatusBody["progress"];
    const status = (s: StatusBody) => {
      progress = s.progress ?? progress;
      const going = s.state !== "done" && s.state !== "error";
      return this.send("status", { ...s, ref: env.id, ...(going ? { canStop: true as const, ...(progress ? { progress } : {}) } : {}) }, { agent: agentId, thread }).catch(() => {});
    };
    await status({ state: "received" }); // SPEC: within 1 s
    this.shows = Array.isArray(env.body?.shows) ? env.body.shows.map(String) : [];
    try {
      if (!adapter) throw new Error(`agent "${agentId}" isn't set up on this bridge`);
      const files = await this.fetchFiles(adapter, env.body);
      if (!text && !files.length) throw new Error("voice-only messages need on-watch transcription; no text received");
      this.hearWishes(adapter, env.body?.wishes);
      this.asked.set(env.id, { agent: adapter.id, thread, can: this.hearCan(adapter, env.body?.can) });
      // At the end, so a command like /compact still comes first. The chat keeps the bare words.
      const marked = text && fromWatch(env.body) && !adapter.ownNote && adapter.kind !== "mock" ? `${text}\n\n${WATCH_MARK}` : text;
      const hist = this.history.get(thread) ?? [];
      const inbox = new MailStream();
      const stream = this.rich ? new OpeningStream() : new SentenceStream();
      let seq = 0;
      let firstText = 0;
      // One after the other, so parts arrive in order and never after the final reply.
      let sending: Promise<unknown> = Promise.resolve();
      const sendParts = (parts: ReplyPart[]) => {
        for (const p of parts) {
          const body = { replyTo: env.id, seq: seq++, ...p };
          sending = sending.then(() => this.send("msg.agent.part", body, { agent: agentId, thread })).catch(() => {});
        }
      };
      const onText = (delta: string) => {
        if (ctl.signal.aborted) return;
        firstText ||= Date.now();
        const shown = inbox.push(delta);
        if (shown) sendParts(stream.push(shown));
      };
      // An agent may need a moment to let go; the person sees at once that it was stopped.
      const reply = await Promise.race([stopped, adapter.send({ signal: ctl.signal, text: marked, ...(files.length ? { files } : {}), thread, history: hist.slice(), system: this.system(adapter, await this.model(adapter)), onText }, (s) => {
        if (ctl.signal.aborted) return;
        // The agent went off to use a tool: what it said so far is complete.
        if (s.state === "working") {
          const shown = inbox.end();
          if (shown) sendParts(stream.push(shown));
          sendParts(stream.flush());
        }
        // Behind the words that came before it, or the watch would show them last.
        sending = sending.then(() => status(s));
      })]);
      this.running.delete(env.id);
      const startOver = this.asked.get(env.id)?.startOver;
      this.asked.delete(env.id);
      const finished = Date.now();
      // The last sentence only travels in the final message, which follows at once.
      await sending;
      // Some agents hand over only what they wrote last, so a block from before a tool is only in the stream.
      const last = takeMail(reply);
      const mail = mergeMail(inbox.mail, last.mail);
      const msg = this.reply(adapter, mail.length && !last.text ? mailNote(mail) : last.text, env.id);
      const said = msg.text || msg.summary;
      this.remember(thread, text, last.mail.length ? reply : said, files);
      await this.send("msg.agent", msg, { agent: agentId, thread }, true);
      if (startOver) await this.newChat(adapter.id);
      await status({ state: "done" });
      this.post(mail, adapter.id, thread);
      this.o.setup?.answered(adapter.vendor);
      const secs = (ms: number) => `${(ms / 1000).toFixed(1)}s`;
      const steps = [
        `phone to computer ${secs(arrived - env.ts)} (by the phone's clock)`,
        ...(firstText ? [`first words ${secs(firstText - arrived)}`] : []),
        `finished ${secs(finished - arrived)}`,
        `sent ${secs(Date.now() - arrived)}`,
      ];
      const timing = `\n    timing: ${steps.join(", ")}${seq ? `, ${seq} early part${seq > 1 ? "s" : ""}` : ""}`;
      const took = `${adapter.name} replied in ${secs(finished - arrived)}`;
      this.log(`${took}: ${msg.summary}${timing}`, `${took}, ${said.length} characters${timing}`);
    } catch (e) {
      if (ctl.signal.aborted) {
        this.log(`${agentId}: stopped by the person`);
        this.remember(thread, text, STOPPED);
        await this.send("msg.agent", toAgentMsg(STOPPED, env.id), { agent: agentId, thread });
        await status({ state: "done" });
        return;
      }
      // An agent's program may quote a server's address and key.
      const note = scrub((e as Error).message);
      this.log(`${agentId} error: ${note}`);
      if (adapter?.auth === "subscription") this.o.setup?.failed(adapter.vendor, adapter.id, note);
      await status({ state: "error", note: note.slice(0, 200) });
      await this.send("msg.agent", toAgentMsg(`<<<sad>>>I couldn't do that. ${note.slice(0, 200)}`, env.id), { agent: agentId, thread }, true);
    } finally {
      this.running.delete(env.id);
      this.asked.delete(env.id);
    }
  }
}

const STOPPED = "Stopped.";

/** The person knows it as Claude, not by the name of the tool that runs it. */
const brandName = (a: Adapter) => (a.id === "claude-code" ? "Claude" : a.name);
