import { onPath, run, start } from "./adapters/spawn.js";

/**
 * How much of a plan is used, only as the vendor's own tool reports it
 * (SPEC.md §3, `usage`). What a vendor leaves out stays out: no estimates.
 *
 * - Claude: Claude Code says so while it answers (`rate_limit_event`).
 * - GitHub Copilot: its CLI answers `account.getQuota`, as GitHub's SDK asks it.
 * - Grok: `grok usage` prints it (seen with grok 2.0.25).
 * - ChatGPT: no way for another app to read it (checked Dec 22 2026).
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

/** Who a vendor's own tool is signed in as. The account name goes to the person's phone only, never into a log. */
export interface ToolAccount { signedIn: boolean; account?: string; plan?: string; usage?: VendorUsage }

/** Asking a tool takes seconds, so a "signed in" answer is kept for a minute. Undefined when the tool can't say. */
class Remembered {
  private kept?: { at: number; value: Promise<ToolAccount | undefined> };
  constructor(private ask: () => Promise<ToolAccount | undefined>) {}
  get(): Promise<ToolAccount | undefined> {
    if (this.kept && Date.now() - this.kept.at < 60_000) return this.kept.value;
    const mine = { at: Date.now(), value: this.ask().catch(() => undefined) };
    this.kept = mine;
    // "Signed out" can change any second: the person may be signing in right now.
    void mine.value.then((a) => {
      if (!a?.signedIn && this.kept === mine) this.kept = undefined;
    });
    return mine.value;
  }
  forget() {
    this.kept = undefined;
  }
}

const copilot = new Remembered(() => askCopilot());
const grok = new Remembered(() => askGrok());
export const copilotAccount = () => copilot.get();
export const grokAccount = () => grok.get();
/** After a sign-in or sign-out: ask again. */
export function forgetAccounts() {
  copilot.forget();
  grok.forget();
}

/** Talks to `copilot --headless --stdio` the way GitHub's own SDK does: JSON-RPC with Content-Length headers. */
async function withCopilot<T>(bin: string, timeoutMs: number, use: (call: (method: string) => Promise<any>) => Promise<T>): Promise<T | undefined> {
  if (!(await onPath(bin))) return undefined;
  const child = start(bin, ["--headless", "--no-auto-update", "--log-level", "error", "--stdio"]);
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
    return await use(call);
  } finally {
    clearTimeout(timer);
    child.stdin.end();
    child.kill();
  }
}

export const askCopilot = (bin = "copilot", timeoutMs = 15_000): Promise<ToolAccount | undefined> =>
  withCopilot(bin, timeoutMs, async (call) => {
    const auth = await call("auth.getStatus");
    if (typeof auth?.isAuthenticated !== "boolean") return undefined;
    if (!auth.isAuthenticated) return { signedIn: false };
    const limits = copilotLimits(await call("account.getQuota").catch(() => undefined));
    return { signedIn: true, ...text("account", auth.login, 200), ...(limits.length ? { usage: { at: Date.now(), limits } } : {}) };
  });

/** What GitHub's SDK calls `models.list`: the models this account's plan allows. */
export const askCopilotModels = (bin = "copilot", timeoutMs = 15_000) => withCopilot(bin, timeoutMs, async (call) => (await call("models.list"))?.models as unknown);

/** One short line, or nothing: these end up on the phone's screen. */
const text = (key: "account" | "plan", x: unknown, max: number) => (typeof x === "string" && x.trim() ? { [key]: x.trim().slice(0, max) } : {});

/**
 * Don't load the person's Claude Code instructions, skills and hooks into Grok for OpenComs' own calls: they make every
 * message slower and bigger. Their own Grok sessions keep them. https://docs.grok.com/build/settings/reference
 * MCP servers aren't among them: see adapters/grok-tools.ts for which of their tools work.
 */
export const GROK_ENV: Record<string, string> = Object.fromEntries(["SKILLS", "RULES", "AGENTS", "HOOKS"].map((x) => [`GROK_CLAUDE_${x}_ENABLED`, "false"]));

/** With no connected tool allowed, don't start the servers either. They take time and thousands of tokens. */
export const GROK_NO_MCP: Record<string, string> = { GROK_CLAUDE_MCPS_ENABLED: "false", GROK_CURSOR_MCPS_ENABLED: "false" };

/** grok 2: `whoami` and `about` answer in JSON, `usage` only in text. Undefined for grok 1, which has no `whoami`. */
export async function askGrok(bin = "grok", ask = run): Promise<ToolAccount | undefined> {
  if (ask === run && !(await onPath(bin))) return undefined;
  const say = (...args: string[]) => ask(bin, args, { timeoutMs: 20_000, env: GROK_ENV }).then((r) => r.stdout, () => "");
  const json = (out: string): Record<string, unknown> => {
    try {
      return JSON.parse(out) ?? {};
    } catch {
      return {};
    }
  };
  const [who, about, usage] = await Promise.all([say("whoami", "--format", "json"), say("about", "--format", "json"), say("usage")]);
  const { isAuthenticated, userInfo } = json(who) as { isAuthenticated?: unknown; userInfo?: { email?: unknown } };
  if (typeof isAuthenticated !== "boolean") return undefined;
  if (!isAuthenticated) return { signedIn: false };
  const a = json(about);
  const used = /^\s*Usage:\s*(\d+(?:\.\d+)?)\s*%/m.exec(usage)?.[1];
  const resets = resetTime(/^\s*Next reset:\s*(.+)$/m.exec(usage)?.[1]);
  return {
    signedIn: true,
    ...text("account", userInfo?.email ?? a.userEmail, 200),
    ...text("plan", a.subscriptionTier, 60),
    ...(used ? { usage: { at: Date.now(), limits: [{ name: "Included usage", usedPercent: percent(Number(used)), ...(resets ? { resetsAt: resets } : {}) }] } } : {}),
  };
}

/** "January 8, 04:58", in this computer's time: the next one from now. */
export function resetTime(s: string | undefined, now = Date.now()): number | undefined {
  const m = /^([A-Z][a-z]+) (\d{1,2}), (\d{1,2}:\d{2})\s*$/.exec(s ?? "");
  if (!m) return undefined;
  const year = new Date(now).getFullYear();
  return [year, year + 1].map((y) => Date.parse(`${m[1]} ${m[2]}, ${y} ${m[3]}`)).find((t) => t > now);
}
