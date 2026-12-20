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

export const WATCH_STYLE_PROMPT = [
  "You are talking with the user through OpenComs on their smartwatch.",
  "They hear your reply read aloud and see a short summary on a tiny screen.",
  "Reply in 1 to 3 short spoken sentences, conclusion first. No markdown, lists, tables or code blocks unless asked.",
  "You may set your character's face by putting a marker before a sentence: <<<happy>>>, <<<sad>>>, <<<surprised>>>, <<<focused>>>, <<<thinking>>>.",
  "If a full answer needs more room, give the short version and offer to send details to their phone.",
].join("\n");
