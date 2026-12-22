import { makeEnvelope, ulid, type AgentInfo, type AnswerBody, type Envelope, type StatusBody, type UserMsgBody } from "@opencoms/relay";
import type { Adapter, ChatMsg } from "./adapters/types.js";
import { SentenceStream, toAgentMsg, WATCH_STYLE_PROMPT, type ReplyPart } from "./emotion.js";
import { BodyCrypto, RelayLink } from "./link.js";

export interface BridgeOptions {
  relayUrl: string;
  pair: string;
  token: string;
  crypto: BodyCrypto;
  adapters: Adapter[];
  /** default agent when a msg.user has no `agent` */
  defaultAgent?: string;
  /** per-character instructions appended to the watch style prompt */
  characterPrompt?: (characterId: string) => string | undefined;
  onDeviceJoined?: (info: { deviceName: string; devicePub: string | null }) => void;
  log?: (m: string) => void;
  historyTurns?: number;
}

/**
 * The bridge core: receives device envelopes from the relay, runs the right
 * agent adapter, and sends status + replies back (SPEC.md §3 rules).
 */
export class Bridge {
  link: RelayLink;
  private history = new Map<string, ChatMsg[]>();
  private answerWaiters = new Map<string, (a: AnswerBody) => void>();
  private log: (m: string) => void;

  constructor(private o: BridgeOptions) {
    this.log = o.log ?? (() => {});
    this.link = new RelayLink({ relayUrl: o.relayUrl, pair: o.pair, token: o.token, onEnvelope: (e) => this.handle(e), log: this.log });
    for (const a of o.adapters)
      a.onMessage = ({ thread, text }) => void this.send("msg.agent", toAgentMsg(text), { agent: a.id, thread }).catch((e) => this.log(`${a.name}: couldn't send a message: ${(e as Error).message}`));
  }

  start() {
    for (const a of this.o.adapters) a.warm?.(this.system(a));
    return this.link.connect();
  }
  stop() {
    this.link.close();
    for (const a of this.o.adapters) a.close?.();
  }

  private system(a: Adapter) {
    const extra = this.o.characterPrompt?.(a.characterId);
    return extra ? `${WATCH_STYLE_PROMPT}\n\n${extra}` : WATCH_STYLE_PROMPT;
  }

  agents(): AgentInfo[] {
    return this.o.adapters.map((a) => ({ id: a.id, name: a.name, kind: a.kind, characterId: a.characterId, online: true, ...(a.vendor ? { vendor: a.vendor } : {}), ...(a.auth ? { auth: a.auth } : {}) }));
  }

  async send<B>(type: string, body: B, extra: { agent?: string; thread?: string } = {}) {
    const env = makeEnvelope({ pair: this.o.pair, from: "bridge", type, body, ...extra });
    await this.link.send(this.o.crypto.seal(env));
    return env;
  }

  /** Agent/script-initiated message to the wrist (`opencoms say`). */
  say(text: string, agent = "echo", thread?: string) {
    return this.send("msg.agent", toAgentMsg(text), { agent, thread });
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

  async handle(raw: Envelope) {
    if (raw.type === "pair.done" && raw.from === "relay") {
      const b = raw.body as { deviceName: string; devicePub: string | null };
      if (b.devicePub) this.o.crypto.setPeer(b.devicePub);
      this.log(`device paired: ${b.deviceName}`);
      this.o.onDeviceJoined?.(b);
      return;
    }
    let env: Envelope;
    try {
      env = this.o.crypto.open(raw);
    } catch (e) {
      this.log(`dropped ${raw.type}: ${(e as Error).message}`);
      return;
    }
    switch (env.type) {
      case "agents.list":
        await this.send("agents.list.result", { agents: this.agents() });
        return;
      case "thread.new": {
        const agent = (env.body as { agent?: string })?.agent ?? env.agent;
        await this.send("thread.new.result", { thread: "t_" + ulid(), agent }, { agent });
        return;
      }
      case "answer": {
        const a = env.body as AnswerBody;
        this.answerWaiters.get(a.questionId)?.(a);
        this.answerWaiters.delete(a.questionId);
        return;
      }
      case "msg.user":
        return this.onUserMessage(env as Envelope<UserMsgBody>);
      default:
        this.log(`ignored ${env.type}`);
    }
  }

  private async onUserMessage(env: Envelope<UserMsgBody>) {
    const arrived = Date.now();
    const agentId = env.agent ?? this.o.defaultAgent ?? this.o.adapters[0]?.id;
    const thread = env.thread ?? `t_${agentId}`;
    const status = (s: StatusBody) => this.send("status", { ...s, ref: env.id }, { agent: agentId, thread }).catch(() => {});
    await status({ state: "received" }); // SPEC: within 1 s
    const adapter = this.o.adapters.find((a) => a.id === agentId);
    const text = env.body?.text?.trim();
    try {
      if (!adapter) throw new Error(`agent "${agentId}" isn't set up on this bridge`);
      if (!text) throw new Error("voice-only messages need on-watch transcription; no text received");
      const hist = this.history.get(thread) ?? [];
      const stream = new SentenceStream();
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
        firstText ||= Date.now();
        sendParts(stream.push(delta));
      };
      const reply = await adapter.send({ text, thread, history: hist.slice(), system: this.system(adapter), onText }, (s) => {
        // The agent went off to use a tool: what it said so far is complete.
        if (s.state === "working") sendParts(stream.flush());
        void status(s);
      });
      const finished = Date.now();
      // The last sentence only travels in the final message, which follows at once.
      await sending;
      const msg = toAgentMsg(reply, env.id);
      hist.push({ role: "user", content: text }, { role: "assistant", content: msg.text });
      this.history.set(thread, hist.slice(-(this.o.historyTurns ?? 20) * 2));
      await this.send("msg.agent", msg, { agent: agentId, thread });
      await status({ state: "done" });
      const secs = (ms: number) => `${(ms / 1000).toFixed(1)}s`;
      const steps = [
        `phone to computer ${secs(arrived - env.ts)} (by the phone's clock)`,
        ...(firstText ? [`first words ${secs(firstText - arrived)}`] : []),
        `finished ${secs(finished - arrived)}`,
        `sent ${secs(Date.now() - arrived)}`,
      ];
      this.log(`${adapter.name} replied in ${secs(finished - arrived)}: ${msg.summary}\n    timing: ${steps.join(", ")}${seq ? `, ${seq} early part${seq > 1 ? "s" : ""}` : ""}`);
    } catch (e) {
      const note = (e as Error).message;
      this.log(`${agentId} error: ${note}`);
      await status({ state: "error", note: note.slice(0, 200) });
      await this.send("msg.agent", toAgentMsg(`<<<sad>>>I couldn't do that. ${note.slice(0, 200)}`, env.id), { agent: agentId, thread });
    }
  }
}
