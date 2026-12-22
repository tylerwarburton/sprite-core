import { onPath, start } from "./adapters/spawn.js";

/**
 * How much of a plan is used, only as the vendor's own tool reports it
 * (SPEC.md §3, `usage`). What a vendor leaves out stays out: no estimates.
 *
 * - Claude: Claude Code says so while it answers (`rate_limit_event`).
 * - GitHub Copilot: its CLI answers `account.getQuota`, as GitHub's SDK asks it.
 * - ChatGPT and Grok: no way for another app to read it (checked Dec 22 2026).
 */
export interface UsageLimit { name: string; state?: "ok" | "near" | "reached"; usedPercent?: number; used?: number; total?: number; resetsAt?: number }
export interface VendorUsage { at: number; limits: UsageLimit[] }

const number = (x: unknown): number | undefined => (typeof x === "number" && Number.isFinite(x) ? x : undefined);
const percent = (x: number) => Math.round(Math.min(100, Math.max(0, x)) * 10) / 10;

const CLAUDE_LIMITS: Record<string, string> = {
  five_hour: "5-hour limit",
  seven_day: "Weekly limit",
  seven_day_opus: "Weekly Opus limit",
  seven_day_sonnet: "Weekly Sonnet limit",
};
const CLAUDE_STATES = { allowed: "ok", allowed_warning: "near", rejected: "reached" } as const;

/** Collects what Claude Code says about the plan's limits. It names one limit at a time. */
export class ClaudeUsage {
  private seen = new Map<string, UsageLimit>();
  private at = 0;

  /** `info` is a rate_limit_event's rate_limit_info */
  add(info: unknown, now = Date.now()) {
    const i = (info ?? {}) as Record<string, unknown>;
    const name = CLAUDE_LIMITS[String(i.rateLimitType)];
    if (!name) return;
    const used = number(i.utilization); // 0 to 1; often left out while usage is low
    const reset = number(i.resetsAt);
    const state = CLAUDE_STATES[i.status as keyof typeof CLAUDE_STATES];
    this.seen.set(name, {
      name,
      ...(state ? { state } : {}),
      ...(used !== undefined ? { usedPercent: percent(used * 100) } : {}),
      ...(reset ? { resetsAt: Math.round(reset < 1e12 ? reset * 1000 : reset) } : {}), // seconds in some versions
    });
    this.at = now;
  }

  /** A limit that has reset since then says nothing about now. */
  read(now = Date.now()): VendorUsage | undefined {
    const limits = [...this.seen.values()].filter((l) => !l.resetsAt || l.resetsAt > now);
    return limits.length ? { at: this.at, limits } : undefined;
  }
}

const COPILOT_QUOTAS: Record<string, string> = { premium_interactions: "Premium requests", chat: "Chat messages", completions: "Code completions" };

/** From `account.getQuota`. Unlimited allowances are left out: there is nothing to run out of. */
export function copilotLimits(quota: unknown): UsageLimit[] {
  const snaps = (quota as { quotaSnapshots?: Record<string, Record<string, unknown>> } | undefined)?.quotaSnapshots ?? {};
  return Object.entries(COPILOT_QUOTAS).flatMap(([key, name]) => {
    const q = snaps[key];
    const total = number(q?.entitlementRequests);
    if (!q || q.isUnlimitedEntitlement === true || total === undefined || total < 0) return [];
    const used = number(q.usedRequests);
    const left = number(q.remainingPercentage);
    const reset = typeof q.resetDate === "string" ? Date.parse(q.resetDate) : NaN;
    return [{
      name,
      ...(left !== undefined ? { usedPercent: percent(100 - left) } : {}),
      ...(used !== undefined && used >= 0 ? { used } : {}),
      total,
      ...(Number.isFinite(reset) ? { resetsAt: reset } : {}),
    }];
  });
}

export interface CopilotAccount { signedIn: boolean; usage?: VendorUsage }

let copilotCache: { at: number; value: Promise<CopilotAccount | undefined> } | undefined;

/** Signed in, and how much is used. Undefined when this CLI version can't say. A "signed in" answer is kept for a minute. */
export function copilotAccount(): Promise<CopilotAccount | undefined> {
  if (copilotCache && Date.now() - copilotCache.at < 60_000) return copilotCache.value;
  const mine = { at: Date.now(), value: askCopilot().catch(() => undefined) };
  copilotCache = mine;
  // "Signed out" can change any second: the person may be signing in right now.
  void mine.value.then((a) => {
    if (!a?.signedIn && copilotCache === mine) copilotCache = undefined;
  });
  return mine.value;
}

/** Talks to `copilot --headless --stdio` the way GitHub's own SDK does: JSON-RPC with Content-Length headers. */
export async function askCopilot(bin = "copilot", args: string[] = [], timeoutMs = 15_000): Promise<CopilotAccount | undefined> {
  if (!(await onPath(bin))) return undefined;
  const child = start(bin, [...args, "--headless", "--no-auto-update", "--log-level", "error", "--stdio"]);
  const waiting = new Map<number, { resolve: (v: any) => void; reject: (e: Error) => void }>();
  const stop = (why: string) => {
    for (const w of waiting.values()) w.reject(new Error(why));
    waiting.clear();
  };
  const timer = setTimeout(() => (stop("no answer"), child.kill()), timeoutMs);
  let buf = Buffer.alloc(0);
  child.stdout.on("data", (d: Buffer) => {
    buf = Buffer.concat([buf, d]);
    for (;;) {
      const head = buf.indexOf("\r\n\r\n");
      if (head < 0) return;
      const size = Number(/content-length:\s*(\d+)/i.exec(buf.subarray(0, head).toString())?.[1] ?? 0);
      if (buf.length < head + 4 + size) return;
      const text = buf.subarray(head + 4, head + 4 + size).toString();
      buf = buf.subarray(head + 4 + size);
      let m: any;
      try {
        m = JSON.parse(text);
      } catch {
        continue;
      }
      const w = m.method ? undefined : waiting.get(m.id);
      if (!w) continue;
      waiting.delete(m.id);
      if (m.error) w.reject(new Error(String(m.error.message)));
      else w.resolve(m.result);
    }
  });
  child.stderr.resume();
  child.stdin.on("error", () => {});
  child.on("error", (e) => stop(e.message));
  child.on("exit", () => stop("copilot stopped"));
  let next = 1;
  const call = (method: string) =>
    new Promise<any>((resolve, reject) => {
      const id = next++;
      waiting.set(id, { resolve, reject });
      const body = JSON.stringify({ jsonrpc: "2.0", id, method, params: {} });
      child.stdin.write(`Content-Length: ${Buffer.byteLength(body)}\r\n\r\n${body}`);
    });
  try {
    const auth = await call("auth.getStatus");
    if (typeof auth?.isAuthenticated !== "boolean") return undefined;
    if (!auth.isAuthenticated) return { signedIn: false };
    const limits = copilotLimits(await call("account.getQuota").catch(() => undefined));
    return { signedIn: true, ...(limits.length ? { usage: { at: Date.now(), limits } } : {}) };
  } finally {
    clearTimeout(timer);
    child.stdin.end();
    child.kill();
  }
}
