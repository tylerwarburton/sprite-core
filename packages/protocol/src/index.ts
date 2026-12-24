import {
  MAX_ENVELOPE_BYTES,
  MAX_SUMMARY_CHARS,
  PROTOCOL_VERSION,
  type BodyByType,
  type Envelope,
  type MessageType,
  type MsgAgentBody,
  type Segment,
  type Sender,
} from "./types.ts";

export * from "./types.ts";

// ---------- ULID (Crockford base32, 48-bit time + 80-bit random) ----------
const B32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

export function ulid(now: number = Date.now(), rand: () => number = Math.random): string {
  let t = now;
  let time = "";
  for (let i = 0; i < 10; i++) {
    time = B32[t % 32] + time;
    t = Math.floor(t / 32);
  }
  let r = "";
  for (let i = 0; i < 16; i++) r += B32[Math.floor(rand() * 32)];
  return time + r;
}

export const ULID_RE = /^[0-9A-HJKMNP-TV-Z]{26}$/;

// ---------- envelope helpers ----------
export interface EnvelopeOpts {
  pair: string;
  from: Sender;
  agent?: string;
  thread?: string;
  wake?: true;
  id?: string;
  ts?: number;
}

export function makeEnvelope<T extends MessageType>(
  type: T,
  body: BodyByType[T],
  opts: EnvelopeOpts,
): Envelope<T> {
  const env: Envelope<T> = {
    v: PROTOCOL_VERSION,
    id: opts.id ?? ulid(),
    ts: opts.ts ?? Date.now(),
    pair: opts.pair,
    from: opts.from,
    type,
    body,
  };
  if (opts.agent !== undefined) env.agent = opts.agent;
  if (opts.thread !== undefined) env.thread = opts.thread;
  if (opts.wake) env.wake = true;
  return env;
}

export function encodeEnvelope(env: Envelope): string {
  const s = JSON.stringify(env);
  const bytes = new TextEncoder().encode(s).length;
  if (bytes > MAX_ENVELOPE_BYTES) {
    throw new Error(`envelope ${env.id} is ${bytes} bytes; limit ${MAX_ENVELOPE_BYTES}. Send large payloads by ref.`);
  }
  return s;
}

// ---------- emotion markers ----------
// Agents write <<<happy>>> or <<<happy-2>>> inline. The bridge turns that into
// segments; devices never see raw markers (SPEC §3 rules).
const MARKER_RE = /<<<([a-z][a-z0-9_]*)(?:-(\d+))?>>>/gi;

export function parseEmotionMarkers(text: string, defaultEmotion?: string): Segment[] {
  const segments: Segment[] = [];
  let current: string | undefined = defaultEmotion;
  let last = 0;
  const push = (chunk: string) => {
    const t = chunk.replace(/\s+/g, " ").trim();
    if (!t) return;
    const seg: Segment = { text: t };
    if (current) seg.emotion = current;
    segments.push(seg);
  };
  for (const m of text.matchAll(MARKER_RE)) {
    push(text.slice(last, m.index));
    current = m[1].toLowerCase();
    last = (m.index ?? 0) + m[0].length;
  }
  push(text.slice(last));
  return segments;
}

export function stripEmotionMarkers(text: string): string {
  return text.replace(MARKER_RE, " ").replace(/\s+/g, " ").trim();
}

export function summarize(text: string, max: number = MAX_SUMMARY_CHARS): string {
  const clean = stripEmotionMarkers(text);
  if (clean.length <= max) return clean;
  const cut = clean.slice(0, max - 1);
  const sp = cut.lastIndexOf(" ");
  return (sp > max * 0.6 ? cut.slice(0, sp) : cut) + "…";
}

/** Build a msg.agent body from raw agent text containing emotion markers. */
export function agentReply(raw: string, defaultEmotion = "talking"): MsgAgentBody {
  const segments = parseEmotionMarkers(raw, defaultEmotion);
  const text = stripEmotionMarkers(raw);
  return { text, segments, summary: summarize(text) };
}
