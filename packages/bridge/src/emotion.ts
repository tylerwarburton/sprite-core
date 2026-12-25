import { summarize, type AgentMsgBody, type Segment } from "@opencoms/relay";

const MARKER = /<<<\s*([a-zA-Z][\w-]*?)(?:-(\d+))?\s*>>>/g;

/**
 * Turn agent text with <<<emotion>>> / <<<emotion-N>>> markers into segments
 * (SPEC.md §3). Devices never see raw markers.
 */
export function parseEmotions(raw: string): { text: string; segments: Segment[] } {
  const segments: Segment[] = [];
  let emotion: string | undefined;
  let last = 0;
  const push = (chunk: string) => {
    const t = chunk.replace(/\s+/g, " ").trim();
    if (t) segments.push(emotion ? { text: t, emotion } : { text: t });
  };
  for (const m of raw.matchAll(MARKER)) {
    push(raw.slice(last, m.index));
    emotion = m[1]!.toLowerCase().replace(/-/g, "_");
    last = m.index! + m[0].length;
  }
  push(raw.slice(last));
  const text = segments.map((s) => s.text).join(" ");
  return { text, segments: segments.length ? segments : [{ text: "" }] };
}

export function toAgentMsg(raw: string, replyTo?: string): AgentMsgBody {
  const { text, segments } = parseEmotions(raw);
  const body: AgentMsgBody = { text, segments, summary: summarize(text) };
  if (replyTo) body.replyTo = replyTo;
  return body;
}

/** For an agent on this computer: how something it leaves running can reach the user when nobody is talking. */
export function laterPrompt(agentId: string, platform = process.platform): string {
  const cmd = `${platform === "win32" ? "npx.cmd" : "npx"} opencoms say "text" --agent ${agentId}`;
  return `Something you leave running (a script, a timer, a long job) can message the user after your reply: have it run \`${cmd}\` when it finishes or needs them. Add \`--urgent "why, in a few words"\` only for what they would want to be interrupted for right now: it can ring their phone, at most 3 times a day.`;
}

export interface ReplyPart { text: string; emotion?: string }

/**
 * Cuts text that is still being written into whole sentences, so a device can
 * show and speak each one right away. Emotion markers carry over between
 * sentences and never leak, even when one arrives split across chunks.
 */
export class SentenceStream {
  private buf = "";
  private emotion?: string;

  push(delta: string): ReplyPart[] {
    this.buf += delta;
    // Sentence end = . ! ? (plus closing quotes) followed by a space, or a line break.
    let cut = 0;
    for (const m of this.buf.matchAll(/[.!?]+["'”’)\]]*(?=\s|<<<)|\n+/g)) {
      const end = m.index! + m[0].length;
      // "Dr. Smith", "e.g. this", "1. First": not the end of a sentence
      if (/(?:^|[\s(>])(?:Mr|Mrs|Ms|Dr|St|vs|etc|e\.g|i\.e|a\.m|p\.m|No|\d+|[A-Z])\.$/.test(this.buf.slice(0, end))) continue;
      cut = end;
    }
    return cut ? this.take(cut) : [];
  }

  /** Everything left, at the end of a block of text. */
  flush(): ReplyPart[] {
    return this.take(this.buf.length);
  }

  private take(n: number): ReplyPart[] {
    const { segments } = parseEmotions((this.emotion ? `<<<${this.emotion}>>>` : "") + this.buf.slice(0, n));
    const markers = [...this.buf.slice(0, n).matchAll(MARKER)];
    if (markers.length) this.emotion = markers.at(-1)![1]!.toLowerCase().replace(/-/g, "_");
    this.buf = this.buf.slice(n);
    return segments.filter((s) => s.text).map((s) => ({ text: s.text, ...(s.emotion ? { emotion: s.emotion } : {}) }));
  }
}

/**
 * Where the person is and what stays the same, for every agent. The bridge
 * can't tell the watch from the phone, so this holds for both and never changes
 * between messages: a change would make Claude Code start again.
 */
export const ON_THE_WATCH = [
  "You are talking with the user through OpenComs. Take it that they are on their smartwatch, away from a keyboard: they speak to you, hear the start of your reply read aloud, and see a few lines at a time. The rest of it is on their phone for later.",
  "This changes how you report, not what you can do. Use all your tools, write and run code, and do the whole task as thoroughly as you would at their desk.",
];

export const WATCH_STYLE_PROMPT = [
  ...ON_THE_WATCH,
  "Reply in 1 to 3 short spoken sentences, about 40 words at most, with the result first. No markdown, lists, tables or code blocks unless asked.",
  "If they have to decide or do something, end with that one thing, as a question they can answer in a few spoken words.",
  "Sum up long work: what you did, whether it worked, and what is left. Give the details when they ask.",
  "You may set your face by putting a marker before a sentence: <<<happy>>>, <<<sad>>>, <<<surprised>>>, <<<focused>>>, <<<thinking>>>.",
].join("\n");
