import { findNewer, install, type Release } from "./release.js";
import type { FromLauncher } from "./launcher.js";
import { readKnown } from "./versions.js";

export interface UpdateState {
  state: "current" | "waiting" | "updating" | "failed";
  version?: string;
  note?: string;
}

export interface UpdaterOptions {
  version: string;
  /** an answer, a question or a setup job is under way */
  busy: () => boolean;
  /** when the last message came or went, ms */
  lastActive: () => number;
  /** hand over to `version`; this process ends */
  restart: (version: string, retry: boolean) => Promise<void>;
  failed?: FromLauncher["failed"];
  log?: (m: string) => void;
  /** a pause in the conversation this long is a good moment */
  quietMs?: number;
  everyMs?: number;
  pollMs?: number;
  // replaceable in tests
  find?: (current: string) => Promise<Release | null>;
  install?: (r: Release) => Promise<void>;
  /** why this version failed here before, if it did */
  badNote?: (version: string) => string | undefined;
}

const HOUR = 3_600_000;

/** Keeps this bridge up to date: looks now and then, installs beside the running version, and switches in a quiet moment. */
export class Updater {
  onChange: () => void = () => {};
  private s: UpdateState;
  private asked = false;
  private looking?: Promise<void>;
  private timers: NodeJS.Timeout[] = [];
  private poll?: NodeJS.Timeout;
  private leaving = false;

  constructor(private o: UpdaterOptions) {
    this.s = o.failed ? { state: "failed", ...o.failed } : { state: "current" };
  }

  state(): UpdateState {
    return this.s;
  }

  start(firstMs = 20_000) {
    // Spread out, so a release doesn't bring every computer to npm in the same minute.
    const every = (this.o.everyMs ?? 6 * HOUR) * (0.8 + Math.random() * 0.4);
    this.timers = [setTimeout(() => void this.check(), firstMs), setInterval(() => void this.check(), every)];
    for (const t of this.timers) t.unref();
  }

  stop() {
    this.timers.forEach(clearInterval);
    clearInterval(this.poll);
  }

  /** The person pressed Update on the phone: don't wait for a quiet moment, only for work to finish. */
  now() {
    this.asked = true;
    if (this.s.state === "waiting") return this.maybeGo();
    this.set({ state: "updating", version: this.s.version });
    void this.check();
  }

  check(): Promise<void> {
    return (this.looking ??= this.look().finally(() => (this.looking = undefined)));
  }

  private async look() {
    if (this.leaving || (this.s.state === "waiting" && !this.asked)) return;
    let r: Release | null = null;
    try {
      r = await (this.o.find ?? findNewer)(this.o.version);
      if (!r) return this.settle({ state: "current" });
      if (r.problem) return this.settle({ state: "failed", version: r.version, note: r.problem });
      // One that failed here before is tried again only when the person asks.
      const bad = (this.o.badNote ?? ((v) => readKnown().bad[v]))(r.version);
      if (bad !== undefined && !this.asked) return this.settle({ state: "failed", version: r.version, note: bad });
      await (this.o.install ?? install)(r);
    } catch (e) {
      const why = (e as Error).message;
      this.o.log?.(`Couldn't get an update: ${why}`);
      // Being offline is nothing to bother anyone with, unless they are waiting for it.
      if (r || this.asked) this.settle({ state: "failed", ...(r ? { version: r.version } : {}), note: `The download didn't work: ${why}`.slice(0, 200) });
      return;
    }
    this.set({ state: "waiting", version: r.version });
    this.poll ??= setInterval(() => this.maybeGo(), this.o.pollMs ?? 5_000).unref();
    this.maybeGo();
  }

  private maybeGo() {
    const { version } = this.s;
    if (this.leaving || this.s.state !== "waiting" || !version || this.o.busy()) return;
    if (!this.asked && Date.now() - this.o.lastActive() < (this.o.quietMs ?? 10 * 60_000)) return;
    this.leaving = true;
    this.stop();
    this.set({ state: "updating", version });
    void this.o.restart(version, this.asked);
  }

  private settle(s: UpdateState) {
    this.asked = false;
    this.set(s);
  }

  private set(s: UpdateState) {
    const same = JSON.stringify(s) === JSON.stringify(this.s);
    this.s = s;
    if (!same) this.onChange();
  }
}
