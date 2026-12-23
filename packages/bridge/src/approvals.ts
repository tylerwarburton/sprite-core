import { createHash, randomBytes, randomUUID } from "node:crypto";
import type { ActionRequest, ActionAnswer } from "./adapters/types.js";
import { parseApprovalsDo, type Approval, type ApprovalsState, type OpenClawApprovals } from "./openclaw-approvals.js";

/** Same limit as for OpenClaw's requests. */
const MAX_TEXT = 20_000;
/** The relay takes at most 256 KB, and encryption makes a message a third longer. */
const MAX_BYTES = 150_000;
const MAX_ITEMS = 8;
const KEEP_CLOSED_MS = 10 * 60_000;

export interface ApprovalDeskOptions {
  /** may this phone decide? (its pairing proof checked out) */
  allowed: () => boolean;
  /** OpenClaw's own requests, shown in the same list */
  openclaw?: OpenClawApprovals;
  /** how long an agent waits for an answer; none by then means no */
  waitMs?: number;
  log?: (m: string) => void;
}

/**
 * Everything on this computer that waits for the person's OK (SPEC.md §3,
 * `approvals.*`): what agents running here ask before they act, together with
 * OpenClaw's requests. Requests from here live in memory only, so a restart
 * means no.
 */
export class ApprovalDesk {
  readonly session: string;
  onChange: (s: ApprovalsState) => void = () => {};
  private items = new Map<string, Approval & { closedAt?: number; done: (a: ActionAnswer) => void }>();
  private log: (m: string) => void;

  constructor(private o: ApprovalDeskOptions) {
    this.log = o.log ?? (() => {});
    this.session = o.openclaw?.session ?? "a_" + randomBytes(12).toString("base64url");
    if (o.openclaw) o.openclaw.onChange = () => this.onChange(this.state());
  }

  start() {
    this.o.openclaw?.start();
  }

  stop() {
    this.o.openclaw?.stop();
    for (const id of [...this.items.keys()]) this.close(id, "cancelled");
  }

  /** Someone could still answer. */
  get busy() {
    return !!this.o.openclaw?.busy || [...this.items.values()].some((i) => i.state === "open");
  }

  state(): ApprovalsState {
    const claw = this.o.openclaw?.state();
    const own = !this.o.allowed() ? [] : [...this.items.values()]
      .filter((i) => !i.closedAt || Date.now() - i.closedAt < KEEP_CLOSED_MS)
      .map(({ closedAt: _, done: __, ...i }) => i);
    const all = [...own, ...(claw?.items ?? [])].sort((a, b) => Number(a.state !== "open") - Number(b.state !== "open") || a.expiresAt - b.expiresAt);
    let left = MAX_BYTES;
    const items = all.slice(0, MAX_ITEMS).filter((i, n) => (left -= Buffer.byteLength(JSON.stringify(i))) >= 0 || n === 0);
    return { session: this.session, access: claw?.access ?? "unavailable", ...(claw?.request ? { request: claw.request } : {}), items };
  }

  async do(body: unknown): Promise<ApprovalsState> {
    const d = parseApprovalsDo(body);
    const item = d?.id === undefined ? undefined : this.items.get(d.id);
    if (d && item) {
      if (d.session !== this.session || !this.o.allowed()) this.log("ignored an approvals request that wasn't valid");
      else if (item.state !== "open" || item.seen !== d.seen) this.log("ignored an answer to a request that isn't open");
      else if (d.action === "allow" && !item.canAllow) this.log("ignored an Allow for a request that can only be denied here");
      else this.close(item.id, d.action === "allow" ? "allowed" : "denied");
    } else await this.o.openclaw?.do(body);
    return this.state();
  }

  /** Ask the person, and wait for the answer. */
  ask(agent: { id: string; name: string }, r: ActionRequest, signal?: AbortSignal): Promise<ActionAnswer> {
    if (signal?.aborted) return Promise.resolve("cancelled");
    if (!this.o.allowed()) {
      this.log(`${agent.name} wanted to act, but no phone is set up to allow it`);
      return Promise.resolve("nobody");
    }
    return new Promise((done) => {
      const id = "c_" + randomUUID();
      const text = visible(r.text);
      const shown = { title: visible(r.title), summary: visible(r.summary), text: text.slice(0, MAX_TEXT), agentName: agent.name, expiresAt: Date.now() + (this.o.waitMs ?? 3_600_000) };
      const seen = createHash("sha256").update(JSON.stringify([id, shown])).digest("base64url").slice(0, 22);
      const timer = setTimeout(() => this.close(id, "expired"), shown.expiresAt - Date.now());
      const onAbort = () => this.close(id, "cancelled");
      signal?.addEventListener("abort", onAbort);
      this.items.set(id, {
        id, seen, agent: agent.id, ...shown, canAllow: text.length <= MAX_TEXT, state: "open",
        done: (a) => {
          clearTimeout(timer);
          signal?.removeEventListener("abort", onAbort);
          done(a);
        },
      });
      this.onChange(this.state());
    });
  }

  private close(id: string, state: Exclude<ActionAnswer, "nobody">) {
    const i = this.items.get(id);
    if (!i || i.state !== "open") return;
    Object.assign(i, { state, closedAt: Date.now() });
    this.log(`${i.agentName}: ${i.title}: ${state}`);
    i.done(state);
    for (const [k, x] of this.items) if (x.closedAt && Date.now() - x.closedAt > KEEP_CLOSED_MS) this.items.delete(k);
    this.onChange(this.state());
  }
}

/** Characters that hide or reorder text are written out, so what is read is what will happen. */
function visible(s: string): string {
  return s.replace(/\r\n/g, "\n").replace(/[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/gu, (c) => (c === "\n" || c === "\t" ? c : `\\u{${c.codePointAt(0)!.toString(16)}}`));
}
