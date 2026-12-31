import { AGENT_MODES, type ActionRequest, type Adapter, type AgentTurn } from "./types.js";
import { dataUrl, pictures, textWithFiles } from "./content.js";
import { OpenAICompatAdapter, type OpenAICompatOptions } from "./openai-compat.js";
import { InOrder } from "./in-order.js";
import { changeHermes } from "../connect.js";
import { askLocal } from "../connections.js";
import { LATER } from "./codex.js";

type Event = Record<string, unknown> & { event?: string };
const str = (v: unknown) => (typeof v === "string" && v ? v : undefined);

/**
 * Hermes Agent through its runs API, the only one that can wait for an OK. An
 * older Hermes without it is talked to like before, and refuses by itself what
 * would need one.
 *
 * What needs an OK is decided by Hermes' own settings (`approvals` in its
 * config.yaml). Full auto says yes to each request here. There is no Auto:
 * Hermes' own check ("smart") is a setting for everything Hermes does, so it
 * isn't OpenComs' to change.
 */
export class HermesAdapter extends OpenAICompatAdapter {
  askFirst?: Adapter["askFirst"];
  mode?: Adapter["mode"];
  private inOrder = new InOrder();

  constructor(private h: OpenAICompatOptions) {
    super(h);
  }

  /** Its API doesn't say, so its own program does, when it runs here. */
  connections() {
    return askLocal("hermes", this.h.baseUrl);
  }

  changeConnection = changeHermes();

  offers() {
    return AGENT_MODES.filter((m) => m !== "auto");
  }

  // Hermes 0.16 keeps one list of open requests per conversation, so two runs in one must not overlap.
  override send(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void): Promise<string> {
    return this.inOrder.run(turn.thread, () => this.run(turn, onStatus));
  }

  private async run(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void): Promise<string> {
    onStatus({ state: "thinking" });
    const limit = AbortSignal.timeout(this.h.timeoutMs ?? 59 * 60_000);
    const signal = turn.signal ? AbortSignal.any([turn.signal, limit]) : limit;
    const started = await this.call("", this.body(turn), signal);
    if (started.status === 404 || started.status === 405) return super.send(turn, onStatus);
    const id = str((await this.json(started)).run_id);
    if (!id) throw new Error("Hermes didn't start");
    try {
      return await this.follow(`/${encodeURIComponent(id)}`, signal);
    } catch (e) {
      // Nobody is listening any more, so it must not go on working.
      await this.call(`/${encodeURIComponent(id)}/stop`, {}).catch(() => {});
      throw limit.aborted && !turn.signal?.aborted ? new Error("Hermes took too long, so I stopped waiting") : e;
    }
  }

  /** Earlier turns can only be text here, so earlier pictures go along with the new message. */
  private body(turn: AgentTurn) {
    const now = { role: "user" as const, content: turn.text, files: turn.files };
    const seen = pictures([...turn.history, now]);
    const text = (m: typeof now | AgentTurn["history"][number]) => textWithFiles(m, (f) => seen.has(f));
    const parts = [...seen].map((f) => ({ type: "image_url", image_url: { url: dataUrl(f) } }));
    return {
      input: [{ role: "user", content: parts.length ? [{ type: "text", text: text(now) }, ...parts] : text(now) }],
      conversation_history: turn.history.map((m) => ({ role: m.role, content: text(m) })),
      instructions: turn.system,
      session_id: `opencoms-${turn.thread}`,
      // Only one that was left behind can still be running, for example when this computer restarted.
      if_busy: "interrupt",
    };
  }

  private call(path: string, body?: unknown, signal: AbortSignal = AbortSignal.timeout(15_000)) {
    return (this.h.fetchImpl ?? fetch)(`${this.h.baseUrl.replace(/\/$/, "")}/runs${path}`, {
      method: body ? "POST" : "GET",
      headers: { ...(this.h.apiKey ? { authorization: `Bearer ${this.h.apiKey}` } : {}), ...(body ? { "content-type": "application/json" } : {}) },
      ...(body ? { body: JSON.stringify(body) } : {}),
      signal,
    });
  }

  private async json(r: Response): Promise<Event> {
    if (r.ok) return (await r.json()) as Event;
    const detail = (await r.text().catch(() => "")).slice(0, 300);
    throw new Error(`Hermes returned ${r.status}${detail ? `: ${detail}` : ""}`);
  }

  /** Read what happens until it's done. */
  private async follow(run: string, signal: AbortSignal): Promise<string> {
    const r = await this.call(`${run}/events`, undefined, signal);
    if (!r.ok || !r.body) await this.json(r);
    const requests = new Requests(this, (body) => this.call(`${run}/approval`, body), signal);
    /** tools at work. With none, Hermes has stopped waiting for an answer */
    let busy = 0;
    try {
      for await (const e of events(r.body!)) {
        if (e.event === "tool.started") busy++;
        else if (e.event === "tool.completed") {
          busy = Math.max(0, busy - 1);
          if (!busy) requests.gone();
        } else if (e.event === "approval.request") requests.add(e);
        else if (e.event === "approval.settled") requests.settled(e);
        // A question in the middle of the work would hold up the reply, so it goes in the reply.
        else if (e.event === "clarify.request") void this.call(`${run}/clarify`, { ...name(e), answer: LATER }).catch(() => {});
        else if (e.event?.startsWith("run.")) {
          const done = outcome(e.event.slice(4), e);
          if (done) return [done, requests.left].filter(Boolean).join("\n\n");
        }
      }
    } finally {
      requests.drop();
    }
    // The connection broke. It may still have finished.
    const s = await this.json(await this.call(run));
    const done = outcome(str(s.status) ?? "", s);
    if (done) return done;
    throw new Error("The connection to Hermes broke off, so I stopped it");
  }
}

function outcome(state: string, e: Event): string | undefined {
  if (state === "completed") {
    const text = str(e.output);
    if (!text?.trim()) throw new Error("Hermes returned an empty reply");
    return text;
  }
  if (state === "failed") throw new Error(`Hermes failed: ${(str(e.error) ?? "it didn't say why").slice(0, 300)}`);
  if (state === "cancelled" || state === "interrupted") throw new Error("Hermes was stopped");
  return undefined;
}

/** How Hermes 1 calls a request. It takes an answer only with exactly these. */
const name = (e: Event) => ({ request_id: str(e.request_id) ?? str(e.prompt_id), execution_generation: e.execution_generation });

/**
 * The requests of one run. Hermes 1 names each of them, so each gets a card of
 * its own. Hermes 0 takes an answer without saying what it's for: it goes to
 * the oldest open request. So there everything open is shown and answered
 * together, and nothing is allowed unseen.
 */
class Requests {
  private cards = new Map<string, { of: Event[]; ctl: AbortController; timer?: NodeJS.Timeout }>();
  /** what it didn't do and the person doesn't know about */
  left?: string;

  constructor(private a: Pick<Adapter, "askFirst" | "mode">, private answer: (body: object) => Promise<Response>, private signal: AbortSignal) {}

  add(e: Event) {
    const id = name(e).request_id ?? "";
    const before = this.cards.get(id);
    this.close(id);
    void this.ask(id, id ? [e] : [...(before?.of ?? []), e]);
  }

  settled(e: Event) {
    const id = name(e).request_id;
    if (id) this.late(id);
  }

  /** No tool is at work any more. Hermes 0 doesn't say when it stops waiting, but then it has. */
  gone() {
    this.late("");
  }

  drop() {
    for (const id of [...this.cards.keys()]) this.close(id);
  }

  private late(id: string) {
    if (this.cards.has(id)) this.left = "Hermes stopped waiting for your OK, so it left that.";
    this.close(id);
  }

  private close(id: string) {
    const c = this.cards.get(id);
    clearTimeout(c?.timer);
    this.cards.delete(id);
    c?.ctl.abort();
  }

  private async ask(id: string, of: Event[]) {
    const ctl = new AbortController();
    const [until, now] = [Number(of[0]!.deadline_at), Number(of[0]!.timestamp)];
    const timer = until > now ? setTimeout(() => this.late(id), Math.min((until - now) * 1000, 2 ** 31 - 1)) : undefined;
    this.cards.set(id, { of, ctl, timer });
    const said = this.a.mode?.() === "full" ? "allowed" : ((await this.a.askFirst?.(together(of.map(describe)), AbortSignal.any([ctl.signal, this.signal])).catch(() => "nobody" as const)) ?? "nobody");
    if (ctl.signal.aborted || this.signal.aborted) return;
    this.close(id);
    if (said === "nobody") this.left = "I couldn't ask you for your OK, so I left that.";
    for (const e of of) {
      const yes = { choice: "once", ...(Array.isArray(e.jobs) ? { include: e.jobs.map((j) => j?.index) } : {}) };
      const r = await this.answer({ ...(id ? name(e) : {}), ...(said === "allowed" ? yes : { choice: "deny" }) }).catch(() => undefined);
      if (r?.ok) continue;
      // It does nothing without an answer.
      if (said === "allowed") this.left = "Your OK didn't reach Hermes in time, so it left that.";
      return;
    }
  }
}

/** Fields that say nothing about what will happen. */
const KNOWN = new Set(["event", "run_id", "timestamp", "choices", "command", "description", "pattern_key", "pattern_keys", "allow_permanent", "smart_denied",
  "kind", "request_id", "prompt_id", "execution_generation", "created_at", "deadline_at", "timeout_s", "seq", "optional", "allow_session", "boundary"]);

export function describe(e: Event): ActionRequest {
  const command = str(e.command);
  // What Hermes says about every script tells nothing about this one. Hermes 1 marks a script only with that.
  const usual = !!str(e.description)?.startsWith("execute_code script execution.");
  const script = command && (e.pattern_key === "execute_code" || (usual && !e.pattern_key)) && /^execute_code <<'PY'\n([^]*)\nPY$/.exec(command)?.[1];
  const what = script || command;
  const why = script && usual ? undefined : str(e.description);
  const rest = Object.fromEntries(Object.entries(e).filter(([k, v]) => !KNOWN.has(k) && !(k === "runs_on" && v === "local") && !(k === "why" && /^Asked because approvals are set to Manual /.test(String(v))) && v !== null && v !== undefined && v !== ""));
  const more = Object.keys(rest).length ? JSON.stringify(rest, null, 2) : undefined;
  const title = script ? "Run a script" : e.pattern_key === "mcp_elicitation" || !what ? "Use a tool" : "Run a command";
  const summary = (script ? "Python" : (what ?? why ?? "Hermes didn't say what")).split("\n")[0]!.slice(0, 120);
  const warning = e.smart_denied ? "Hermes' own safety check said no to this." : undefined;
  return { title, summary, text: [warning, what ?? summary, why, more].filter(Boolean).join("\n\n") };
}

function together(all: ActionRequest[]): ActionRequest {
  if (all.length === 1) return all[0]!;
  return { title: `Do ${all.length} things`, summary: all.map((r) => r.summary).join(", ").slice(0, 120), text: all.map((r, i) => `${i + 1}. ${r.title}\n${r.text}`).join("\n\n") };
}

async function* events(body: ReadableStream<Uint8Array>): AsyncGenerator<Event> {
  const text = new TextDecoder();
  let buf = "";
  for await (const chunk of body) {
    buf += text.decode(chunk, { stream: true });
    const lines = buf.split(/\r?\n/);
    buf = lines.pop()!;
    // Hermes puts each event on one line.
    for (const line of lines) {
      if (!line.startsWith("data:")) continue;
      try {
        yield JSON.parse(line.slice(5)) as Event;
      } catch {
        // not one we know
      }
    }
  }
}
