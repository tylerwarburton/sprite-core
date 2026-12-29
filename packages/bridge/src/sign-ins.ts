import { existsSync, readFileSync } from "node:fs";
import { writeWhole } from "./config.js";
import type { AccountStatus } from "./accounts/index.js";

const DAY = 24 * 60 * 60_000;
const SOON = 7 * DAY;
const LAST = DAY;
/** A tool that couldn't reach its vendor for a moment may say nobody is signed in, so it has to say so twice. */
export const SURE_MS = 5 * 60_000;

/**
 * What the vendors' tools print when the sign-in is over. The phone has the same words (Problems.kt).
 * A limit that is used up or a network that is down isn't among them.
 */
const SIGNED_OUT =
  /not (?:logged|signed) in|link expired|unauthori[sz]ed|unauthenticated|authentication[ _](?:error|failed|required)|failed to authenticate|run \/login|log ?in again|sign in again|login (?:has )?(?:expired|reached its time limit)|(?:token|session|credentials?) (?:has |have |is |was )?(?:expired|revoked|invalid)|(?:invalid|incorrect|expired|missing) (?:x-)?(?:api[ -]key|bearer|token|credentials)|no authentication information|\breturned 401\b/i;
/** The sign-in works, but the plan behind it doesn't include this agent. Some tools call that an authentication error, and signing in again doesn't help. */
const NO_PLAN =
  /\b(?:subscription|plan|membership) (?:does(?:n't| not) (?:have access|include|cover|support)|(?:is not|isn't) (?:eligible|supported))|(?:no|requires?|needs?) (?:a |an )?(?:active |paid )+(?:subscription|plan|membership)\b/i;
export const saysNoPlan = (note: string) => NO_PLAN.test(note);
export const saysSignedOut = (note: string) => SIGNED_OUT.test(note) && !saysNoPlan(note);

export interface SignIn { state: "ok" | "ending" | "ended"; endsAt?: number }
interface Known extends SignIn {
  /** the agent that used it, which is the one to speak up */
  agent?: string;
  /** the vendor refused it, whatever its tool says */
  refused?: true;
  /** the end that sign-in had */
  was?: number;
  /** when it was first seen to be over */
  since?: number;
  /** what the person already heard: "soon", "last" or "ended" */
  told?: string;
}
export interface Alert { vendor: string; agent?: string; kind: "soon" | "last" | "ended"; endsAt?: number }

/**
 * Whether each sign-in that was in use still holds, kept over restarts so the person hears of a change once.
 * It holds no account names and nothing of the sign-in itself.
 */
export class SignIns {
  private known: Record<string, Known> = {};

  constructor(private file?: string, private now = Date.now) {
    if (!file || !existsSync(file)) return;
    try {
      this.known = JSON.parse(readFileSync(file, "utf8")) ?? {};
    } catch {
      // Unreadable: the next look fills it again.
    }
  }

  /** What a look at the vendor's tool means. Undefined for one that was never in use. */
  see(vendor: string, s: AccountStatus, choice?: "on" | "off", agent?: string): SignIn | undefined {
    const k = this.known[vendor];
    if (choice === "off" || s.installed === false) return void this.put(vendor, undefined);
    // Its tool noticed by itself, or this is a newer sign-in: what the tool says counts again.
    if (k?.refused && (s.signedOut || (s.endsAt && s.endsAt !== k.was))) delete k.refused;
    const out = k?.refused || s.signedOut || (vendor === "chatgpt" && !s.linked);
    if (out) {
      if (!k) return undefined;
      this.put(vendor, { ...k, state: "ended", endsAt: undefined, since: k.since ?? this.now() });
    } else if (s.linked || (s.signedIn && choice === "on")) {
      const { endsAt } = s;
      // A new sign-in has a new end, and is worth telling about anew.
      const told = k?.state !== "ended" && k?.endsAt === endsAt ? k?.told : undefined;
      this.put(vendor, { agent: agent ?? k?.agent, state: endsAt && endsAt - this.now() < SOON ? "ending" : "ok", endsAt, told });
    }
    return this.of(vendor);
  }

  of(vendor: string): SignIn | undefined {
    const k = this.known[vendor];
    return k && { state: k.state, ...(k.endsAt ? { endsAt: k.endsAt } : {}) };
  }

  agent(vendor: string) {
    return this.known[vendor]?.agent;
  }

  refused(vendor: string) {
    return !!this.known[vendor]?.refused;
  }

  /** The vendor turned it away. `told`: the person just heard so, as the answer to a message. */
  refuse(vendor: string, agent?: string, told = false) {
    const k = this.known[vendor];
    this.put(vendor, { ...k, agent: agent ?? k?.agent, state: "ended", endsAt: undefined, refused: true, was: k?.endsAt ?? k?.was, since: k?.since ?? this.now(), told: told ? "ended" : k?.state === "ended" ? k.told : undefined });
  }

  /** It answered, so it's fine again. True when that is news. */
  works(vendor: string): boolean {
    const k = this.known[vendor];
    if (!k?.refused) return false;
    this.put(vendor, { agent: k.agent, state: "ok" });
    return true;
  }

  /** What the person should hear now and hasn't. */
  due(): Alert[] {
    return Object.entries(this.known).flatMap(([vendor, k]): Alert[] => {
      const kind = this.kind(k);
      if (!kind || k.told === kind || (kind === "soon" && k.told === "last")) return [];
      return [{ vendor, agent: k.agent, kind, endsAt: k.endsAt }];
    });
  }

  /** One seems to be over, but it takes another look to be sure. */
  get unsure() {
    return Object.values(this.known).some((k) => k.state === "ended" && !k.told && !this.kind(k));
  }

  private kind(k: Known): Alert["kind"] | undefined {
    if (k.state === "ended") return this.now() - (k.since ?? 0) >= SURE_MS ? "ended" : undefined;
    if (k.state !== "ending" || !k.endsAt) return undefined;
    return k.endsAt - this.now() < LAST ? "last" : "soon";
  }

  told(a: Alert) {
    const k = this.known[a.vendor];
    if (k) this.put(a.vendor, { ...k, told: a.kind });
  }

  private put(vendor: string, k: Known | undefined) {
    const before = JSON.stringify(this.known[vendor]);
    if (k) this.known[vendor] = k;
    else delete this.known[vendor];
    if (this.file && JSON.stringify(k) !== before) writeWhole(this.file, JSON.stringify(this.known, null, 2));
  }
}

/** Said by the agent it's about, on the phone and the watch, so short and without signs. */
export function alertText(a: Alert, name: string, computer: string): string {
  const how = "Open OpenComs on your phone and tap Sign in.";
  if (a.kind === "ended") return `${name} is signed out on ${computer} and can't answer until you sign in again. ${how}`;
  const day = new Date(a.endsAt!).toLocaleDateString("en-US", { month: "long", day: "numeric" });
  return a.kind === "last" ? `${name}'s sign-in on ${computer} can end any moment now. ${how}` : `${name}'s sign-in on ${computer} ends around ${day}. Sign in again before then and nothing stops. ${how}`;
}
