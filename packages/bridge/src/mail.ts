import { existsSync, readFileSync } from "node:fs";
import { ulid } from "@opencoms/relay";
import { writeWhole } from "./config.js";

/**
 * What an agent leaves in the person's inbox. It writes a block in its reply,
 * so this works for every agent, also one without tools or commands:
 *
 *   <<<question in="5m" choices="Tea | Coffee">>>
 *   Tea or coffee?
 *   <<<end>>>
 *
 * The bridge takes the block out of the reply, keeps the time and sends it.
 */
export interface Mail {
  kind: "message" | "question";
  text: string;
  /** answers to tap; without them any answer is fine */
  options?: string[];
  /** why it can't wait (messages only) */
  urgent?: string;
  /** send it this much later */
  inMs?: number;
}

const OPEN = /<<<\s*(message|question)\b([^>\n]*)>>>/i;
/** The next block also ends one the agent forgot to close. */
const CLOSE = /<<<\s*(?:\/?\s*end|\/\s*(?:message|question))\s*>>>|(?=<<<\s*(?:message|question)\b[^>\n]*>>>)/i;
/** in one reply */
const MAX_MAIL = 5;
const MAX_LATER_MS = 30 * 24 * 3_600_000;
/** the relay keeps an answer for a day, too */
export const QUESTION_MS = 24 * 3_600_000;

const UNIT: Record<string, number> = { s: 1000, m: 60_000, h: 3_600_000, d: 86_400_000 };

/** "5m", "1h 30m", "2 hours". Undefined when it isn't a time. */
export function duration(s: string): number | undefined {
  const parts = [...s.toLowerCase().matchAll(/(\d+(?:\.\d+)?)\s*(s|m|h|d)[a-z]*/g)];
  if (!parts.length) return undefined;
  return Math.min(parts.reduce((sum, p) => sum + Number(p[1]) * UNIT[p[2]!]!, 0), MAX_LATER_MS);
}

function parse(kind: string, attrs: string, text: string): Mail | null {
  if (!text.trim()) return null;
  const a = new Map([...attrs.matchAll(/(\w+)\s*=\s*["“”]([^"“”]*)["“”]/g)].map((m) => [m[1]!.toLowerCase(), m[2]!.trim()]));
  const question = kind.toLowerCase() === "question";
  const options = (a.get("choices") ?? "").split("|").map((x) => x.trim()).filter(Boolean).slice(0, 6);
  const inMs = duration(a.get("in") ?? "");
  return {
    kind: question ? "question" : "message",
    text: text.trim(),
    ...(question && options.length > 1 ? { options } : {}),
    ...(!question && a.get("urgent") ? { urgent: a.get("urgent")!.slice(0, 80) } : {}),
    ...(inMs ? { inMs } : {}),
  };
}

/** A reply without its blocks, and what was in them. */
export function takeMail(raw: string): { text: string; mail: Mail[] } {
  const s = new MailStream();
  const text = s.push(raw) + s.end();
  return { text: s.mail.length ? text.replace(/\n{3,}/g, "\n\n").trim() : text, mail: s.mail };
}

/** The same mail from the stream and the final reply counts once. */
export function mergeMail(...lists: Mail[][]): Mail[] {
  return [...new Map(lists.flat().map((m) => [JSON.stringify(m), m])).values()].slice(0, MAX_MAIL);
}

/** Takes the blocks out of text that is still being written, so none of it is shown or read aloud. */
export class MailStream {
  readonly mail: Mail[] = [];
  private buf = "";
  private inside?: { kind: string; attrs: string };

  push(delta: string): string {
    this.buf += delta;
    let out = "";
    for (;;) {
      if (this.inside) {
        const end = CLOSE.exec(this.buf);
        if (!end) return out;
        this.close(this.buf.slice(0, end.index));
        this.buf = this.buf.slice(end.index + end[0].length);
        continue;
      }
      const at = this.buf.indexOf("<<<");
      if (at < 0) {
        // The start of a marker may arrive in two pieces.
        const keep = /<{1,2}$/.exec(this.buf)?.[0].length ?? 0;
        out += this.buf.slice(0, this.buf.length - keep);
        this.buf = this.buf.slice(this.buf.length - keep);
        return out;
      }
      out += this.buf.slice(0, at);
      this.buf = this.buf.slice(at);
      const over = this.buf.search(/>>>|\n/);
      if (over < 0 && this.buf.length < 500) return out;
      const open = OPEN.exec(this.buf);
      if (open?.index === 0) {
        this.inside = { kind: open[1]!, attrs: open[2]! };
        this.buf = this.buf.slice(open[0].length);
      } else {
        out += this.buf.slice(0, 3);
        this.buf = this.buf.slice(3);
      }
    }
  }

  /** The text is complete. A block the agent forgot to close goes up to here. */
  end(): string {
    const rest = this.buf;
    this.buf = "";
    if (!this.inside) return rest;
    this.close(rest);
    return "";
  }

  private close(text: string) {
    const m = parse(this.inside!.kind, this.inside!.attrs, text);
    this.inside = undefined;
    if (m) this.mail.push(m);
  }
}

/** What the person hears when the agent wrote nothing else. */
export function mailNote(mail: Mail[]): string {
  const later = mail.every((m) => m.inMs);
  const what = mail.length > 1 ? "them" : "it";
  return later ? `Okay, I'll send ${what} to your inbox then.` : `Sent ${what} to your inbox.`;
}

/** Waiting for its time. */
interface Later { id: string; agent: string; thread: string; at: number; mail: Mail }
/** Sent, and the person hasn't answered. */
interface Asked { id: string; agent: string; thread: string; text: string; until: number }

/**
 * Mail that has to go out later, and questions that wait for an answer. Kept in
 * a file until then, because this program may restart or update in between.
 */
export class Outbox {
  private later: Later[] = [];
  private asked: Asked[] = [];
  private timer?: NodeJS.Timeout;
  private sending = false;
  private stopped = false;

  constructor(private o: {
    file?: string;
    send: (m: Mail, to: { agent: string; thread: string }) => Promise<void>;
    log?: (m: string) => void;
    /** longest wait before looking at the clock again: timers stand still while a computer sleeps */
    checkMs?: number;
  }) {}

  start() {
    if (this.o.file && existsSync(this.o.file)) {
      try {
        const s = JSON.parse(readFileSync(this.o.file, "utf8")) as { later?: Later[]; asked?: Asked[] };
        this.later = s.later ?? [];
        this.asked = s.asked ?? [];
      } catch (e) {
        this.o.log?.(`couldn't read ${this.o.file}: ${(e as Error).message}`);
      }
    }
    this.plan();
  }

  stop() {
    this.stopped = true;
    clearTimeout(this.timer);
    this.timer = undefined;
  }

  add(mail: Mail, agent: string, thread: string) {
    this.later.push({ id: ulid(), agent, thread, at: Date.now() + (mail.inMs ?? 0), mail });
    this.save();
    this.plan();
  }

  waitFor(q: Omit<Asked, "until">) {
    this.asked = [...this.asked.filter((x) => x.until > Date.now()), { ...q, until: Date.now() + QUESTION_MS }];
    this.save();
  }

  /** The question this answers, once. */
  answered(id: string): Asked | undefined {
    const q = this.asked.find((x) => x.id === id);
    if (q) {
      this.asked = this.asked.filter((x) => x !== q);
      this.save();
    }
    return q;
  }

  private plan() {
    clearTimeout(this.timer);
    if (!this.later.length || this.stopped) return;
    const wait = Math.min(...this.later.map((x) => x.at)) - Date.now();
    this.timer = setTimeout(() => void this.due(), Math.max(0, Math.min(wait, this.o.checkMs ?? 20_000)));
    this.timer.unref();
  }

  private async due() {
    if (this.sending) return;
    this.sending = true;
    for (const x of this.later.filter((l) => l.at <= Date.now())) {
      if (this.stopped) break;
      try {
        await this.o.send(x.mail, x);
        this.later = this.later.filter((l) => l !== x);
        this.save();
      } catch (e) {
        this.o.log?.(`couldn't send to the inbox, trying again in a minute: ${(e as Error).message}`);
        x.at = Date.now() + 60_000;
      }
    }
    this.sending = false;
    this.plan();
  }

  private save() {
    if (this.o.file) writeWhole(this.o.file, JSON.stringify({ later: this.later, asked: this.asked }));
  }
}

/** What every agent is told about the inbox. */
export const INBOX_PROMPT = `Besides your reply, you can put messages and questions in the user's OpenComs inbox, which also notifies them. Write each one in your reply as a block, exactly like this:
<<<message>>>
The backup is done.
<<<end>>>
<<<question choices="Tea | Coffee">>>
Tea or coffee?
<<<end>>>
OpenComs takes the blocks out of your reply and sends them. Without choices, any answer is fine. Their answer comes to you later as their next message, so don't wait for it. To send one later, add in="5m" (or "2h", "1d"): OpenComs keeps the time. Always do it this way: a timer, sleep or command of yours may never run, and a reminder, scheduled task or automation in another app doesn't reach this inbox, and tools named notify_me or ask_me are for your other chats, not this one. Add urgent="why, in a few words" to a message only for what they would want to be interrupted for right now. Keep a block, and your reply to such an answer, to a few short sentences: they may reach the user on the watch. Use a block when they ask you to message, remind or ask them something in their inbox or later, not to repeat your reply.`;
