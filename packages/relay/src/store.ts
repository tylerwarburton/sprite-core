import { readFileSync, writeFileSync, renameSync, existsSync } from "node:fs";
import type { Envelope } from "./envelope.js";
import { generateKeyPair, randomToken } from "./crypto.js";
import { hash, hold, lock, open, sameSecret, unlock, type Held, type Locked } from "./lock.js";
import type { Connect } from "./oauth.js";

export type Side = "bridge" | "device";

/** Only the hash of its token. Its name isn't kept at all. */
export interface DeviceRecord extends Held { devicePub?: string; createdAt: number }
/** What is stored about a pairing. Every secret in it is a hash, and what only its owner may read is locked (lock.ts). */
export interface PairRecord {
  id: string;
  createdAt: number;
  secure: boolean;
  bridgePub?: string;
  /** locks what is kept for this pairing */
  lockPub: string;
  /** signs what agents say about themselves (oauth.ts) */
  signKey: string;
  bridge: Held;
  /** one-time pairing code (cleared once claimed) */
  code?: Held;
  codeExpiresAt?: number;
  devices: DeviceRecord[];
  /** the key in the agents' address, and the same again for whoever may see the address */
  mcp: Held & { secret: Locked };
  pushTokens: string[];
  /** reach-out budget for MCP-originated pushes */
  budget: { day: string; used: number; limit: number };
  /** when the latest urgent messages went out */
  urgent?: number[];
  /** agents that signed in at the address without a key, and those that ask to */
  connect?: Connect;
  /** Hashes of the ids agents got before the locks, when another key signed them. Claude and ChatGPT keep theirs, also to sign in again. */
  oldClients?: string[];
  /** When this pairing goes unless someone comes back. One from before this existed gets it at the next visit. */
  unclaimedUntil?: number;
}

/** A pairing as it was kept before the locks: everything readable. */
export interface OldPairRecord extends Pick<PairRecord, "id" | "createdAt" | "secure" | "bridgePub" | "codeExpiresAt" | "pushTokens" | "budget" | "urgent" | "unclaimedUntil"> {
  bridgeToken: string;
  code?: string;
  devices: { token: string; devicePub?: string; createdAt: number }[];
  mcpSecret: string;
  connect?: { list?: { client?: string }[] };
}

/** See PairRecord.oldClients. */
export const oldClients = (o: OldPairRecord) => (o.connect?.list ?? []).flatMap((c) => c.client ?? []);

/** The same pairing, locked. Tokens, code and address go on working. Agents that signed in have to do it again: nothing here could open the lock for them. */
export function lockUp(o: OldPairRecord, now = Date.now()): PairRecord {
  const { priv, pub } = generateKeyPair();
  return {
    id: o.id, createdAt: o.createdAt, secure: o.secure, bridgePub: o.bridgePub,
    lockPub: pub, signKey: randomToken(),
    bridge: hold(o.bridgeToken, priv),
    code: o.code ? hold(o.code, priv) : undefined, codeExpiresAt: o.codeExpiresAt,
    devices: o.devices.map((d) => ({ ...hold(d.token, priv), devicePub: d.devicePub, createdAt: d.createdAt })),
    mcp: mcpHeld(o.id, pub, priv, o.mcpSecret),
    pushTokens: o.pushTokens, budget: o.budget, urgent: o.urgent, oldClients: oldClients(o),
    unclaimedUntil: o.unclaimedUntil === undefined ? undefined : Math.min(o.unclaimedUntil, now + IDLE_TTL_MS),
  };
}

const mcpHeld = (id: string, pub: string, priv: string, secret: string) => ({ ...hold(secret, priv), secret: lock(pub, id, secret) });

interface Snapshot { pairs: (PairRecord | OldPairRecord)[]; mail: Record<string, { bridge: Envelope[]; device: Envelope[] }> }

export const MAILBOX_LIMIT = 500;
/** What may wait for one side of a pairing at the hosted relay. The oldest goes first. */
export const MAILBOX_BYTES = 20 * 1024 * 1024;
export const MAIL_TTL_MS = 24 * 60 * 60 * 1000;
export const CODE_TTL_MS = 10 * 60 * 1000;
/** A pairing no computer ever connected to. */
export const UNUSED_TTL_MS = 24 * 60 * 60 * 1000;
/** A computer that still waits for its first phone, counted from when it was last here. */
export const WAITING_TTL_MS = 30 * 24 * 60 * 60 * 1000;
/** A linked phone and computer that both stay away. */
export const IDLE_TTL_MS = 90 * 24 * 60 * 60 * 1000;
/** New pairings from one address. */
export const NEW_PAIRS_PER_MINUTE = 10;
export const TOO_MANY_PAIRS = "too many new pairings from this network, try again in a minute";

/**
 * Tokens carry their pair id ("b_<pair>.<secret>") so a stateless front end
 * (the Cloudflare Worker) can route a socket to the right pair without a lookup.
 * Clients treat tokens as opaque.
 */
export const makeToken = (prefix: "b" | "d", pairId: string) => `${prefix}_${pairId}.${randomToken()}`;
export function pairIdFromToken(token: string | undefined | null): string | null {
  const m = token?.match(/^[bd]_(p_[A-Za-z0-9_-]+)\.[A-Za-z0-9_-]+$/);
  return m ? m[1]! : null;
}
export const newPairId = () => "p_" + randomToken(9);

/** A new pairing, and its secrets: this is the only time they can be read. */
export interface NewPair { pair: PairRecord; bridgeToken: string; code: string; mcpSecret: string }

export function newPairRecord(opts: { secure: boolean; bridgePub?: string; dailyBudget?: number; id?: string }): NewPair {
  const id = opts.id ?? newPairId();
  const [bridgeToken, code, mcpSecret] = [makeToken("b", id), randomToken(9), randomToken(18)];
  const { priv, pub } = generateKeyPair();
  const pair: PairRecord = {
    id,
    createdAt: Date.now(),
    secure: opts.secure,
    bridgePub: opts.bridgePub,
    lockPub: pub,
    signKey: randomToken(),
    bridge: hold(bridgeToken, priv),
    code: hold(code, priv),
    codeExpiresAt: Date.now() + CODE_TTL_MS,
    unclaimedUntil: Date.now() + UNUSED_TTL_MS,
    devices: [],
    mcp: mcpHeld(id, pub, priv, mcpSecret),
    pushTokens: [],
    budget: { day: "", used: 0, limit: opts.dailyBudget ?? 10 },
  };
  return { pair, bridgeToken, code, mcpSecret };
}

/** [key]: the pairing's private key, as authInPair gives it. */
export function refreshCode(p: PairRecord, key: string): string {
  const code = randomToken(9);
  p.code = hold(code, key);
  p.codeExpiresAt = Date.now() + CODE_TTL_MS;
  keepWaiting(p);
  return code;
}

/** Someone is here, so the pairing gets its full time again. True when the record changed: a few percent of the time are not worth a write. */
export function keepWaiting(p: PairRecord, now = Date.now(), ttl = p.devices.length ? IDLE_TTL_MS : WAITING_TTL_MS): boolean {
  const until = now + ttl;
  if (p.unclaimedUntil !== undefined && Math.abs(until - p.unclaimedUntil) < ttl / 30) return false;
  p.unclaimedUntil = until;
  return true;
}

/** Nobody has been back in time. */
export const isAbandoned = (p: PairRecord, now = Date.now()) => p.unclaimedUntil !== undefined && p.unclaimedUntil <= now;

/** Use the one-time code. Mutates the record on success. */
export function claimCode(p: PairRecord, code: string, device: { devicePub?: string } = {}): { token: string; device: DeviceRecord } | "bad-code" {
  const key = unlock(p.code, code);
  if (!key || (p.codeExpiresAt ?? 0) < Date.now()) return "bad-code";
  const token = makeToken("d", p.id);
  const d: DeviceRecord = { ...hold(token, key), devicePub: device.devicePub, createdAt: Date.now() };
  p.devices.push(d);
  p.code = undefined;
  p.codeExpiresAt = undefined;
  keepWaiting(p);
  return { token, device: d };
}

/**
 * A phone unlinked itself: forget its key, token and push address. The pairing stays, so the
 * computer can show a new code. True when no other phone is left.
 */
export function removeDevice(p: PairRecord, device: DeviceRecord, pushToken?: string): boolean {
  p.devices = p.devices.filter((d) => d !== device);
  const last = !p.devices.length;
  if (last) {
    // The next phone may be somebody else's.
    p.connect = undefined;
    p.oldClients = undefined;
    keepWaiting(p);
  }
  p.pushTokens = last ? [] : p.pushTokens.filter((t) => t !== pushToken);
  return last;
}

/** A new address for agents. The one before it stops working at once. */
export function renewMcpSecret(p: PairRecord, key: string) {
  p.mcp = mcpHeld(p.id, p.lockPub, key, randomToken(18));
}
export const mcpSecret = (p: PairRecord, key: string) => open<string>(key, p.id, p.mcp.secret);

/** Which side of the pair a token belongs to, if any. `key` opens what is locked for this pairing: never keep it. */
export interface PairAuth { side: Side; device?: DeviceRecord; key: string }
export function authInPair(p: PairRecord, token: string | undefined | null): PairAuth | null {
  if (!token) return null;
  const h = hash(token);
  const device = p.devices.find((x) => sameSecret(x.hash, h));
  const key = unlock(device ?? p.bridge, token);
  return key ? { side: device ? "device" : "bridge", device, key } : null;
}

/** In-memory store with optional JSON-file persistence (self-host friendly). */
export class Store {
  pairs = new Map<string, PairRecord>();
  private mail = new Map<string, { bridge: Envelope[]; device: Envelope[] }>();
  private saveTimer: NodeJS.Timeout | null = null;

  constructor(private file?: string) {
    if (file && existsSync(file)) {
      const snap = JSON.parse(readFileSync(file, "utf8")) as Snapshot;
      for (const p of snap.pairs) this.pairs.set(p.id, "bridgeToken" in p ? lockUp(p) : p);
      for (const [k, v] of Object.entries(snap.mail ?? {})) this.mail.set(k, v);
    }
  }

  createPair(opts: { secure: boolean; bridgePub?: string; dailyBudget?: number; id?: string }): NewPair {
    const made = newPairRecord(opts);
    this.pairs.set(made.pair.id, made.pair);
    this.mail.set(made.pair.id, { bridge: [], device: [] });
    this.touch();
    return made;
  }

  /** Resolve a bearer token to its pair and side. */
  auth(token: string | undefined): ({ pair: PairRecord } & PairAuth) | null {
    if (!token) return null;
    const id = pairIdFromToken(token);
    const candidates = id ? [this.pairs.get(id)].filter((p): p is PairRecord => !!p) : this.pairs.values();
    for (const p of candidates) {
      const a = authInPair(p, token);
      if (a) return { pair: p, ...a };
    }
    return null;
  }

  deletePair(pairId: string) {
    this.pairs.delete(pairId);
    this.mail.delete(pairId);
    this.touch();
  }

  /** Forget the pairings nobody came back to. [online]: the computer or phone is connected now. */
  dropAbandoned(online: (pairId: string) => boolean, now = Date.now()): string[] {
    const gone: string[] = [];
    for (const p of this.pairs.values()) {
      if (online(p.id)) keepWaiting(p, now);
      else if (isAbandoned(p, now)) gone.push(p.id);
    }
    for (const id of gone) this.deletePair(id);
    return gone;
  }

  clear(pairId: string, side: Side) {
    this.box(pairId)[side] = [];
    this.touch();
  }

  enqueue(pairId: string, side: Side, env: Envelope) {
    const box = this.box(pairId);
    const q = box[side];
    if (q.some((e) => e.id === env.id)) return; // idempotent resend
    q.push(env);
    if (q.length > MAILBOX_LIMIT) q.splice(0, q.length - MAILBOX_LIMIT);
    this.touch();
  }

  pending(pairId: string, side: Side): Envelope[] {
    const q = this.box(pairId)[side];
    const cutoff = Date.now() - MAIL_TTL_MS;
    const fresh = q.filter((e) => e.ts >= cutoff);
    if (fresh.length !== q.length) {
      this.box(pairId)[side] = fresh;
      this.touch();
    }
    return fresh.slice();
  }

  ack(pairId: string, side: Side, ids: string[]) {
    const box = this.box(pairId);
    const set = new Set(ids);
    const before = box[side].length;
    box[side] = box[side].filter((e) => !set.has(e.id));
    if (box[side].length !== before) this.touch();
  }

  private box(pairId: string) {
    let b = this.mail.get(pairId);
    if (!b) {
      b = { bridge: [], device: [] };
      this.mail.set(pairId, b);
    }
    return b;
  }

  touch() {
    if (!this.file || this.saveTimer) return;
    this.saveTimer = setTimeout(() => {
      this.saveTimer = null;
      this.flush();
    }, 250);
  }

  flush() {
    if (!this.file) return;
    const snap: Snapshot = { pairs: [...this.pairs.values()], mail: Object.fromEntries(this.mail) };
    const tmp = this.file + ".tmp";
    writeFileSync(tmp, JSON.stringify(snap), { mode: 0o600 });
    renameSync(tmp, this.file);
  }

  close() {
    if (this.saveTimer) {
      clearTimeout(this.saveTimer);
      this.saveTimer = null;
    }
    this.flush();
  }
}
