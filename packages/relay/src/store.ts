import { readFileSync, writeFileSync, renameSync, existsSync } from "node:fs";
import type { Envelope } from "./envelope.js";
import { randomToken } from "./crypto.js";

export type Side = "bridge" | "device";

export interface DeviceRecord { token: string; name: string; devicePub?: string; createdAt: number }
export interface PairRecord {
  id: string;
  createdAt: number;
  secure: boolean;
  bridgePub?: string;
  bridgeToken: string;
  /** one-time pairing code (cleared once claimed) */
  code?: string;
  codeExpiresAt?: number;
  devices: DeviceRecord[];
  mcpSecret: string;
  pushTokens: string[];
  /** reach-out budget for MCP-originated pushes */
  budget: { day: string; used: number; limit: number };
}

interface Snapshot { pairs: PairRecord[]; mail: Record<string, { bridge: Envelope[]; device: Envelope[] }> }

export const MAILBOX_LIMIT = 500;
export const MAIL_TTL_MS = 24 * 60 * 60 * 1000;
export const CODE_TTL_MS = 10 * 60 * 1000;

/** In-memory store with optional JSON-file persistence (self-host friendly). */
export class Store {
  pairs = new Map<string, PairRecord>();
  private mail = new Map<string, { bridge: Envelope[]; device: Envelope[] }>();
  private saveTimer: NodeJS.Timeout | null = null;

  constructor(private file?: string) {
    if (file && existsSync(file)) {
      const snap = JSON.parse(readFileSync(file, "utf8")) as Snapshot;
      for (const p of snap.pairs) this.pairs.set(p.id, p);
      for (const [k, v] of Object.entries(snap.mail ?? {})) this.mail.set(k, v);
    }
  }

  createPair(opts: { secure: boolean; bridgePub?: string; dailyBudget?: number }): PairRecord {
    const p: PairRecord = {
      id: "p_" + randomToken(9),
      createdAt: Date.now(),
      secure: opts.secure,
      bridgePub: opts.bridgePub,
      bridgeToken: "b_" + randomToken(),
      code: randomToken(9),
      codeExpiresAt: Date.now() + CODE_TTL_MS,
      devices: [],
      mcpSecret: randomToken(18),
      pushTokens: [],
      budget: { day: "", used: 0, limit: opts.dailyBudget ?? 10 },
    };
    this.pairs.set(p.id, p);
    this.mail.set(p.id, { bridge: [], device: [] });
    this.touch();
    return p;
  }

  newCode(pairId: string): PairRecord | undefined {
    const p = this.pairs.get(pairId);
    if (!p) return undefined;
    p.code = randomToken(9);
    p.codeExpiresAt = Date.now() + CODE_TTL_MS;
    this.touch();
    return p;
  }

  claim(pairId: string, code: string, device: { name: string; devicePub?: string }): DeviceRecord | "bad-pair" | "bad-code" {
    const p = this.pairs.get(pairId);
    if (!p) return "bad-pair";
    if (!p.code || p.code !== code || (p.codeExpiresAt ?? 0) < Date.now()) return "bad-code";
    const d: DeviceRecord = { token: "d_" + randomToken(), name: device.name, devicePub: device.devicePub, createdAt: Date.now() };
    p.devices.push(d);
    p.code = undefined;
    p.codeExpiresAt = undefined;
    this.touch();
    return d;
  }

  /** Resolve a bearer token to its pair and side. */
  auth(token: string | undefined): { pair: PairRecord; side: Side; device?: DeviceRecord } | null {
    if (!token) return null;
    for (const p of this.pairs.values()) {
      if (p.bridgeToken === token) return { pair: p, side: "bridge" };
      const d = p.devices.find((x) => x.token === token);
      if (d) return { pair: p, side: "device", device: d };
    }
    return null;
  }

  deletePair(pairId: string) {
    this.pairs.delete(pairId);
    this.mail.delete(pairId);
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
