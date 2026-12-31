/**
 * Protocol v0 envelope (SPEC.md §3).
 *
 * The relay's own copy of the types it needs. packages/protocol is the source of truth, so
 * change that first; packages/bridge/test/protocol-parity.test.ts checks what is sent against its schema.
 */
import { randomBytes } from "node:crypto";

export type From = "phone" | "watch" | "bridge" | "mcp" | "relay";
export const FROM_VALUES: readonly From[] = ["phone", "watch", "bridge", "mcp", "relay"];

export interface Envelope<B = unknown> {
  v: 0;
  id: string;
  ts: number;
  pair: string;
  from: From;
  type: string;
  agent?: string;
  thread?: string;
  /** the person should be told now: wakes a phone that isn't listening */
  wake?: true;
  body: B;
}

/** Encrypted body between a device and its bridge (shared key). */
export interface SharedEncBody {
  $enc: "x1";
  n: string;
  c: string;
  /** proof of the header's agent, thread and ts. Versions before it leave it out */
  h?: string;
}
/** Body sealed by the relay MCP endpoint to the device's public key. */
export interface SealedEncBody {
  $enc: "x1s";
  e: string;
  n: string;
  c: string;
}
export type EncBody = SharedEncBody | SealedEncBody;

export function isEncBody(b: unknown): b is EncBody {
  return !!b && typeof b === "object" && ((b as EncBody).$enc === "x1" || (b as EncBody).$enc === "x1s");
}

export const MAX_ENVELOPE_BYTES = 256 * 1024;

// ---- body shapes (cleartext) ----
export type AgentState = "received" | "thinking" | "working" | "done" | "error";
/** `ref` = id of the envelope this status refers to (the msg.user being handled). */
export interface StatusBody { state: AgentState; note?: string; ref?: string; progress?: { done: number; total: number }; canStop?: true }
export interface StopBody { ref: string }
/** kind: claude | openai | grok | openrouter | openclaw | mcp | mock. primary: the main one of several agents behind the same vendor. takes: attachment kinds it understands. */
export interface AgentInfo { id: string; name: string; kind: string; characterId: string; online: boolean; primary?: boolean; takes?: string[]; usesDevice?: true }
export interface AgentsListResultBody { agents: AgentInfo[] }
export interface AudioRef { mime: string; b64?: string; ref?: string }
export interface UserMsgBody { text?: string; audio?: AudioRef; attachments?: Attachment[]; shows?: string[]; replyTo?: string; device?: "watch" | "phone"; wishes?: string; can?: string[] }
export interface Segment { text: string; emotion?: string; audio?: AudioRef }
/** A file is named here and fetched by id with file.get. */
export interface Attachment { kind: "image" | "video" | "audio" | "file" | "link" | "card"; id?: string; name?: string; mime?: string; size?: number; title?: string; url?: string; [k: string]: unknown }
export interface AgentMsgBody { text: string; segments: Segment[]; attachments?: Attachment[]; summary: string; replyTo?: string; urgent?: string; via?: string }
export interface AskBody { questionId: string; text: string; options?: string[]; allowFreeText: boolean; expiresAt: number; default?: string; via?: string }
export interface AnswerBody { questionId: string; choice?: string; text?: string }

// ---- ULID (Crockford base32, 48-bit time + 80-bit randomness) ----
const B32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
export function ulid(now = Date.now()): string {
  let t = now;
  let time = "";
  for (let i = 0; i < 10; i++) {
    time = B32[t % 32] + time;
    t = Math.floor(t / 32);
  }
  const r = randomBytes(16);
  let rand = "";
  for (let i = 0; i < 16; i++) rand += B32[r[i]! % 32];
  return time + rand;
}

export function makeEnvelope<B>(e: Omit<Envelope<B>, "v" | "id" | "ts"> & Partial<Pick<Envelope<B>, "id" | "ts">>): Envelope<B> {
  const out: Envelope<B> = { v: 0, id: e.id ?? ulid(), ts: e.ts ?? Date.now(), pair: e.pair, from: e.from, type: e.type, body: e.body };
  if (e.agent !== undefined) out.agent = e.agent;
  if (e.thread !== undefined) out.thread = e.thread;
  if (e.wake) out.wake = true;
  return out;
}

/** Returns an error string, or null when the value is a well-formed envelope. */
export function validateEnvelope(x: unknown): string | null {
  if (!x || typeof x !== "object" || Array.isArray(x)) return "envelope must be an object";
  const e = x as Record<string, unknown>;
  if (e.v !== 0) return "v must be 0";
  if (typeof e.id !== "string" || e.id.length < 1 || e.id.length > 64) return "id must be a string (1-64 chars)";
  if (typeof e.ts !== "number" || !Number.isFinite(e.ts)) return "ts must be a number";
  if (typeof e.pair !== "string" || !e.pair) return "pair must be a string";
  if (typeof e.from !== "string" || !FROM_VALUES.includes(e.from as From)) return "from must be phone|watch|bridge|mcp|relay";
  if (typeof e.type !== "string" || !e.type) return "type must be a string";
  if (e.agent !== undefined && typeof e.agent !== "string") return "agent must be a string";
  if (e.thread !== undefined && typeof e.thread !== "string") return "thread must be a string";
  if (e.wake !== undefined && e.wake !== true) return "wake can only be true";
  if (!("body" in e)) return "body is required";
  if (Buffer.byteLength(JSON.stringify(x)) > MAX_ENVELOPE_BYTES) return "envelope exceeds 256 KB";
  return null;
}

export const isDeviceSide = (f: From) => f === "phone" || f === "watch";

/** Header fields bound into the AEAD as associated data. */
export function aadFor(e: Pick<Envelope, "v" | "id" | "pair" | "from" | "type">): Uint8Array {
  return new TextEncoder().encode(`${e.v}|${e.id}|${e.pair}|${e.from}|${e.type}`);
}

/** Short notification text: first sentence, max 120 chars. */
export function summarize(text: string, max = 120): string {
  const clean = text.replace(/\s+/g, " ").trim();
  const m = clean.match(/^.+?[.!?](?=\s|$)/);
  const first = m ? m[0] : clean;
  return first.length <= max ? first : first.slice(0, max - 1).trimEnd() + "…";
}
