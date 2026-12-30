import { randomBytes } from "node:crypto";
import { spawn } from "node:child_process";
import { existsSync } from "node:fs";
import { homedir, hostname } from "node:os";
import { join } from "node:path";
import { ACCOUNTS, type Account, type AccountStatus, type Step } from "./accounts/index.js";
import { signInWithChatGpt, unlinkChatGpt } from "./accounts/chatgpt-auth.js";
import { MICROSOFT } from "./accounts/microsoft-auth.js";
import { forgetAccounts, type VendorUsage } from "./usage.js";
import type { UpdateState } from "./update/updater.js";
import { LOCAL_AGENTS } from "./accounts/local.js";
import type { Place } from "./accounts/place.js";
import { COPILOT_BLOCKED } from "./adapters/cli-agents.js";
import { noDesktop, onPath, resolveLaunch, run } from "./adapters/spawn.js";
import { alertText, saysNoPlan, saysSignedOut, SignIns, SURE_MS, type SignIn } from "./sign-ins.js";
import { PAGE_VENDORS, type PageVendor } from "./reach.js";

/**
 * Setup run from the phone (SPEC.md §3, `setup.*`).
 *
 * A request is one of a few actions plus one of a fixed list of vendors. Every command
 * that can run is in accounts/index.ts; nothing from a message ever reaches a
 * command line.
 */
export const SETUP_VENDORS = ["claude", "chatgpt", "grok", "copilot", "opencode", "kimi", "microsoft365", "copilot-studio", "gemini", ...LOCAL_AGENTS] as const;
export type SetupVendor = (typeof SETUP_VENDORS)[number];

export type SetupStep = "checking" | "confirm_install" | "installing" | "sign_in" | "testing" | "done" | "failed" | "cancelled";
export interface SetupJob { vendor: SetupVendor; step: SetupStep; installs?: string; note?: string; url?: string; code?: string }
export interface SetupVendorInfo { id: SetupVendor; state: "linked" | "off" | "not_installed" | "unknown"; detail?: string; account?: string; plan?: string; canSwitch?: true; anyPlan?: true; signIn?: SignIn; usage?: VendorUsage; runs?: Place }
export interface SetupUpdater { state(): UpdateState; now(): void }
/** Starting with the computer. */
export interface SetupStartup { isOn(): Promise<boolean>; set(on: boolean): Promise<void> }
/** Staying awake while plugged in. */
export interface SetupAwake { isOn(): boolean; set(on: boolean): Promise<void> }
/** The person's other chats on this computer (reach.ts). */
export interface SetupReach {
  /** the connected tools, by name; undefined when it's off */
  agents(): string[] | undefined;
  /** every one that is on this computer, by the same names */
  tools(): Promise<{ vendor: SetupVendor; name: string }[]>;
  /** what didn't work, in plain words. [only]: just this agent's */
  set(on: boolean, only?: SetupVendor): Promise<string | undefined>;
  page(vendor: PageVendor): Promise<string | undefined>;
}

export interface SetupState {
  session: string;
  control: "ok" | "rescan";
  bridgeVersion?: string;
  computer?: string;
  vendors: SetupVendorInfo[];
  job?: SetupJob;
  jobs?: SetupJob[];
  update?: UpdateState;
  startup?: { on: boolean; note?: string };
  awake?: { on: boolean; note?: string };
  reach?: { on: boolean; agents?: string[]; tools?: { vendor: SetupVendor; on: boolean }[]; note?: string };
  looking?: true;
  screen?: string;
}

export interface SetupDo { session: string; action: "link" | "unlink" | "cancel" | "update" | "startup" | "awake" | "look" | "reach" | "page"; vendor?: SetupVendor; install?: boolean; switch?: true; again?: true; anyPlan?: true; on?: boolean }

const DO_KEYS = ["session", "action", "vendor", "install", "switch", "again", "anyPlan", "on"];

/** Strict on purpose: an unknown action, vendor or field means the request is dropped. */
export function parseSetupDo(body: unknown): SetupDo | null {
  if (!body || typeof body !== "object" || Array.isArray(body)) return null;
  const b = body as Record<string, unknown>;
  if (Object.keys(b).some((k) => !DO_KEYS.includes(k))) return null;
  if (typeof b.session !== "string") return null;
  if (b.action !== "link" && b.action !== "unlink" && b.action !== "cancel" && b.action !== "update" && b.action !== "startup" && b.action !== "awake" && b.action !== "look" && b.action !== "reach" && b.action !== "page") return null;
  if (b.again !== undefined && (b.again !== true || b.action !== "link" || b.switch !== undefined)) return null;
  if (b.anyPlan !== undefined && (b.anyPlan !== true || b.action !== "link" || b.switch !== undefined || b.again !== undefined)) return null;
  if (b.action === "startup" || b.action === "awake" || b.action === "reach") return typeof b.on === "boolean" && (b.vendor === undefined || (b.action === "reach" && SETUP_VENDORS.includes(b.vendor as SetupVendor))) && b.install === undefined && b.switch === undefined ? (b as unknown as SetupDo) : null;
  if (b.on !== undefined) return null;
  if (b.action === "update" || b.action === "look") return b.vendor === undefined && b.install === undefined && b.switch === undefined ? (b as unknown as SetupDo) : null;
  if (b.action === "page") return PAGE_VENDORS.includes(b.vendor as PageVendor) && b.install === undefined && b.switch === undefined ? (b as unknown as SetupDo) : null;
  if (b.vendor !== undefined && !SETUP_VENDORS.includes(b.vendor as SetupVendor)) return null;
  if (b.action !== "cancel" && b.vendor === undefined) return null;
  if (b.install !== undefined && typeof b.install !== "boolean") return null;
  if (b.switch !== undefined && (b.switch !== true || b.action !== "link")) return null;
  return b as unknown as SetupDo;
}

/** Runs one fixed step, handing over its output as it comes. */
export type RunStep = (s: Step, o: { signal: AbortSignal; onOutput: (text: string) => void; timeoutMs: number }) => Promise<{ code: number; output: string }>;

export interface SetupHostOptions {
  /** may this phone run setup? (its pairing proof checked out) */
  allowed: () => boolean;
  /** what the person chose before: "on" = linked and tested, "off" = don't use */
  choices: () => Record<string, "on" | "off">;
  choose: (vendor: SetupVendor, v: "on" | "off") => void;
  /** find agents again and swap them in */
  refresh: () => Promise<void>;
  /** the vendors of the agents that can be talked to right now */
  using?: () => string[];
  /** send one short message through the vendor's agent; an error message, or null when it answered */
  test: (vendor: SetupVendor, signal: AbortSignal) => Promise<string | null>;
  /** how much of the plan is used, when the vendor reports it */
  usage?: (vendor: SetupVendor) => Promise<VendorUsage | undefined>;
  version?: string;
  /** left out when this copy can't update itself */
  updater?: SetupUpdater;
  /** left out when this copy can't be started by the computer */
  startup?: SetupStartup;
  /** left out when this computer can't be kept awake */
  awake?: SetupAwake;
  /** left out when this copy can't connect other chats */
  reach?: SetupReach;
  computer?: string;
  /** a page that shows this computer's screen, as the person set it here */
  screen?: () => string | undefined;
  /** which sign-ins were in use, and what the person heard about them */
  signIns?: SignIns;
  /** the agent that uses this vendor's sign-in now */
  agentOf?: (vendor: SetupVendor) => string | undefined;
  /** ask the vendor itself, which also keeps an idle sign-in fresh: false when it's refused, undefined when that can't be said */
  renew?: (vendor: SetupVendor) => Promise<boolean | undefined>;
  /** the phone and the watch show it as a message from this agent */
  tell?: (text: string, agent: string) => Promise<unknown>;
  /** connected to the phone's relay, so the internet works here */
  online?: () => boolean;
  /** nobody can see a browser here: a Linux computer without a desktop */
  noDesktop?: () => boolean;
  log?: (m: string) => void;
  // replaceable in tests
  accounts?: Account[];
  runStep?: RunStep;
  installed?: (bin: string) => Promise<boolean>;
  findTools?: () => Promise<void>;
  chatGptSignIn?: (signal: AbortSignal) => Promise<unknown>;
  chatGptUnlink?: () => void;
  microsoft?: typeof MICROSOFT;
}

const MINUTES = 60_000;
class Stop extends Error {
  constructor(public step: SetupStep, public extra: Partial<SetupJob> = {}) {
    super(step);
  }
}
const failed = (note: string) => new Stop("failed", { note: note.slice(0, 200) });

export class SetupHost {
  /** New every start, and every request must repeat it, so an old request can't be replayed. */
  readonly session = "s_" + randomBytes(12).toString("base64url");
  onChange: (s: SetupState) => void = () => {};
  private used = new Set<string>();
  /** each vendor's link, under way or how it ended. The one that changed last comes last */
  private jobs = new Map<SetupVendor, SetupJob>();
  private running = new Map<SetupVendor, AbortController>();
  /** one after the other: two of npm's at once can break each other */
  private installing: Promise<unknown> = Promise.resolve();
  /** one after the other, so the list of agents found last is also the one used */
  private refreshing: Promise<unknown> = Promise.resolve();
  private vendors: SetupVendorInfo[] = [];
  private startup?: { on: boolean; note?: string };
  /** why staying awake didn't work */
  private awakeNote?: string;
  private reachNote?: string;
  /** what the phone chose, while that is being done: for one agent, or under "all" */
  private reachTo = new Map<SetupVendor | "all", boolean>();
  private reachTools: { vendor: SetupVendor; name: string }[] = [];
  /** one after the other: each runs the tools' own commands */
  private reaching: Promise<void> = Promise.resolve();
  private looks = 0;
  /** the phone asked to look again, and that isn't done yet */
  private looking = false;
  private toolsAt = 0;
  /** what was missing or too many when the agents were last found again, so one that can't start isn't tried forever */
  private triedFor = "";
  private accounts: Account[];
  private log: (m: string) => void;
  private signIns: SignIns;
  private timers: NodeJS.Timeout[] = [];
  private sooner?: NodeJS.Timeout;
  private renewedAt = 0;

  constructor(private o: SetupHostOptions) {
    this.signIns = o.signIns ?? new SignIns();
    this.accounts = o.accounts ?? ACCOUNTS;
    this.log = o.log ?? (() => {});
  }

  /** Current state. Asking each vendor's CLI takes seconds, so after the first time that happens behind the answer. */
  async state(): Promise<SetupState> {
    if (!this.o.allowed()) return this.snapshot();
    if (!this.vendors.length) await this.look();
    else if (!this.busy) void this.lookAgain();
    return this.snapshot();
  }

  private async lookAgain() {
    const seen = () => JSON.stringify([this.vendors, this.startup, this.reachTools]);
    const before = seen();
    await this.findTools(5 * MINUTES);
    await this.look().catch(() => {});
    await this.useWhatIsHere().catch((e) => this.log(`couldn't change the agents: ${(e as Error).message}`));
    if (seen() !== before) this.onChange(this.snapshot());
  }

  /** Look at the sign-ins every 6 hours, so the person hears of one that ended before they need it. A message that fails says so at once. */
  watchSignIns(first = 2 * MINUTES, every = 6 * 60 * MINUTES) {
    const check = () => void this.checkSignIns().catch((e) => this.log(`couldn't check the sign-ins: ${(e as Error).message}`));
    this.timers = [setTimeout(check, first).unref(), setInterval(check, every).unref()];
  }

  async checkSignIns() {
    if (!this.o.allowed()) return;
    // The next regular look is hours away.
    if (this.busy || this.o.online?.() === false) return this.checkIn(10 * MINUTES);
    if (Date.now() - this.renewedAt > 23 * 60 * MINUTES) {
      this.renewedAt = Date.now();
      for (const v of this.vendors.filter((x) => x.state === "linked" || this.signIns.refused(x.id))) {
        const ok = await this.o.renew?.(v.id).catch(() => undefined);
        if (ok === false) this.signIns.refuse(v.id);
        if (ok) this.signIns.works(v.id);
      }
    }
    forgetAccounts();
    await this.lookAgain();
    if (this.signIns.unsure) this.checkIn(SURE_MS + 1000);
    for (const a of this.signIns.due()) {
      if (this.busy) return this.checkIn(10 * MINUTES); // signing in right now
      const { name, agents } = this.account(a.vendor as SetupVendor);
      this.log(a.kind === "ended" ? `${name} is signed out` : `${name}'s sign-in ends soon`);
      await this.o.tell?.(alertText(a, name, this.computer), a.agent ?? agents[0]!);
      this.signIns.told(a);
    }
  }

  private checkIn(ms: number) {
    clearTimeout(this.sooner);
    this.sooner = setTimeout(() => void this.checkSignIns().catch(() => {}), ms).unref();
  }

  /** A message to this vendor's agent failed, and the person sees why. */
  failed(vendor: string | undefined, agent: string, note: string) {
    if (!this.watched(vendor) || !saysSignedOut(note)) return;
    this.signIns.refuse(vendor, agent, true);
    void this.lookAgain();
  }

  /** It answered a message, whatever was said about its sign-in before. */
  answered(vendor: string | undefined) {
    if (this.watched(vendor) && this.signIns.works(vendor)) void this.lookAgain();
  }

  private watched(vendor: string | undefined): vendor is SetupVendor {
    return SETUP_VENDORS.includes(vendor as SetupVendor) && !this.account(vendor as SetupVendor).local;
  }

  /** The person asked, so nothing remembered counts, and the phone hears when it's done. */
  private async lookNow() {
    this.looking = true;
    forgetAccounts();
    this.triedFor = "";
    this.toolsAt = 0;
    try {
      await this.lookAgain();
    } finally {
      this.looking = false;
      this.onChange(this.snapshot());
    }
  }

  /** An installer changes where programs are found only for windows opened later, and this one keeps running. */
  private async findTools(every: number) {
    if (Date.now() - this.toolsAt < every) return;
    this.toolsAt = Date.now();
    await (this.o.findTools ?? addInstallDirs)().catch(() => {});
  }

  /** An agent signed in or out on the computer itself comes or goes without the phone linking it. */
  private async useWhatIsHere() {
    if (!this.o.using || this.busy) return;
    const using = new Set(this.o.using());
    const wrong = this.vendors
      // A local agent that only isn't running stays: its conversations go on when it's back.
      .filter((v) => (v.state === "linked" ? !using.has(v.id) : gone(v) && using.has(v.id) && !this.account(v.id).local))
      .map((v) => v.id)
      .join();
    if (wrong && wrong !== this.triedFor) await this.refresh();
    this.triedFor = wrong;
  }

  /** Handle one setup.do. `id` is the envelope id, which is authenticated and used once. */
  async do(id: string, body: unknown): Promise<SetupState> {
    const r = parseSetupDo(body);
    if (!r) this.log("refused a setup request this version doesn't know");
    if (!r || !this.o.allowed() || r.session !== this.session || this.used.has(id)) return this.state();
    this.used.add(id);
    if (r.action === "update") {
      this.log("the phone asked for an update");
      this.o.updater?.now();
      return this.snapshot();
    }
    if (r.action === "startup") {
      await this.setStartup(r.on!);
      return this.snapshot();
    }
    if (r.action === "awake") {
      await this.setAwake(r.on!);
      return this.snapshot();
    }
    if ((r.action === "reach" || r.action === "page") && this.o.reach) {
      const reach = this.o.reach;
      const page = r.vendor as PageVendor;
      const which = r.vendor ?? "all";
      if (r.action === "reach" && r.vendor && !this.reachTools.some((t) => t.vendor === r.vendor)) return this.snapshot();
      this.log(r.action === "page" ? `the phone opened the page of ${this.account(page).name} here` : `the phone turned messages from ${r.vendor ? `other chats with ${this.account(r.vendor).name}` : "other chats"} here ${r.on ? "on" : "off"}`);
      if (r.action === "reach") this.reachTo.set(which, r.on!);
      this.reachNote = undefined;
      // Behind the answer: asking every tool takes longer than the phone waits.
      this.reaching = this.reaching
        .then(() => (r.action === "page" ? reach.page(page) : reach.set(r.on!, r.vendor)))
        .catch((e) => (e as Error).message)
        .then((note) => {
          this.reachNote = note?.slice(0, 200);
          if (r.action === "reach" && this.reachTo.get(which) === r.on) this.reachTo.delete(which);
          this.onChange(this.snapshot());
        });
      return this.snapshot();
    }
    if (r.action === "reach" || r.action === "page") return this.snapshot();
    if (r.action === "look") {
      if (!this.looking && !this.busy) void this.lookNow();
      return this.snapshot();
    }
    if (r.action === "cancel") {
      const which = r.vendor ?? this.job?.vendor;
      const ctl = which && this.running.get(which);
      if (ctl) ctl.abort();
      else if (which) this.jobs.delete(which);
      return this.snapshot();
    }
    const vendor = r.vendor!;
    if (this.running.has(vendor)) return this.snapshot();
    if (r.action === "unlink") {
      await this.unlink(vendor);
      await this.look();
      return this.snapshot();
    }
    const ctl = new AbortController();
    this.running.set(vendor, ctl);
    this.step({ vendor, step: "checking" });
    void this.link(vendor, r.install === true, r.switch === true, r.again === true, r.anyPlan === true, ctl.signal)
      .then(
        () => ({ vendor, step: "done" }) as SetupJob,
        (e) => {
          if (ctl.signal.aborted) return { vendor, step: "cancelled" } as SetupJob;
          const s = e instanceof Stop ? e : failed((e as Error).message);
          return { vendor, step: s.step, ...s.extra } as SetupJob;
        },
      )
      .then(async (end) => {
        this.running.delete(vendor);
        this.keep(end);
        await this.look().catch(() => {});
        if (this.running.has(vendor)) return; // started again meanwhile
        this.step(end);
      });
    return this.snapshot();
  }

  private async setStartup(on: boolean) {
    const s = this.o.startup;
    if (!s) return;
    let note: string | undefined;
    try {
      await s.set(on);
      this.log(`the phone turned starting with the computer ${on ? "on" : "off"}`);
    } catch (e) {
      note = (e as Error).message.slice(0, 200);
      this.log(`starting with the computer couldn't be turned ${on ? "on" : "off"}: ${note}`);
    }
    this.startup = { on: await s.isOn().catch(() => !on), ...(note ? { note } : {}) };
  }

  private async setAwake(on: boolean) {
    const a = this.o.awake;
    if (!a) return;
    this.awakeNote = undefined;
    try {
      await a.set(on);
      this.log(`the phone turned staying awake ${on ? "on" : "off"}`);
    } catch (e) {
      this.awakeNote = (e as Error).message.slice(0, 200);
      this.log(`staying awake couldn't be turned ${on ? "on" : "off"}: ${this.awakeNote}`);
    }
  }

  /** a job from the phone is under way */
  get busy() {
    return this.running.size > 0;
  }

  /** Tell the phone that something besides a job changed. */
  announce() {
    this.onChange(this.snapshot());
  }

  stop() {
    this.onChange = () => {};
    this.timers.forEach(clearTimeout);
    clearTimeout(this.sooner);
    for (const ctl of this.running.values()) ctl.abort();
  }

  private get computer() {
    return (this.o.computer ?? hostname()).slice(0, 80);
  }

  private snapshot(): SetupState {
    const ok = this.o.allowed();
    const screen = ok ? this.o.screen?.() : undefined;
    return {
      session: this.session,
      control: ok ? "ok" : "rescan",
      ...(this.o.version ? { bridgeVersion: this.o.version } : {}),
      computer: this.computer,
      ...(screen ? { screen } : {}),
      vendors: ok ? this.vendors : [],
      ...(ok && this.job ? { job: this.job } : {}),
      ...(ok ? { jobs: [...this.jobs.values()] } : {}),
      ...(ok && this.o.updater ? { update: this.o.updater.state() } : {}),
      ...(ok && this.startup ? { startup: this.startup } : {}),
      ...(ok && this.o.awake ? { awake: { on: this.o.awake.isOn(), ...(this.awakeNote ? { note: this.awakeNote } : {}) } } : {}),
      ...(ok && this.o.reach ? { reach: this.reachState(this.o.reach.agents()) } : {}),
      ...(ok && this.looking ? { looking: true as const } : {}),
    };
  }

  private reachState(agents: string[] | undefined): SetupState["reach"] {
    const all = this.reachTo.get("all");
    const on = all ?? !!agents;
    const tools = this.reachTools.map(({ vendor, name }) => ({ vendor, on: this.reachTo.get(vendor) ?? all ?? !!agents?.includes(name) }));
    return { on, ...(on && agents ? { agents } : {}), tools, ...(this.reachNote ? { note: this.reachNote } : {}) };
  }

  private get job(): SetupJob | undefined {
    return [...this.jobs.values()].at(-1);
  }

  private keep(job: SetupJob) {
    this.jobs.delete(job.vendor);
    this.jobs.set(job.vendor, job);
  }

  private refresh(): Promise<void> {
    const next = this.refreshing.then(() => this.o.refresh());
    this.refreshing = next.catch(() => {});
    return next;
  }

  private step(job: SetupJob) {
    this.keep(job);
    this.log(`setup from phone: ${this.account(job.vendor).name}, ${job.step.replace("_", " ")}${job.note ? ` (${job.note})` : ""}`);
    this.onChange(this.snapshot());
  }

  private account(id: SetupVendor) {
    return this.accounts.find((a) => a.id === id)!;
  }

  private async look() {
    const mine = ++this.looks;
    const choices = this.o.choices();
    const found = await Promise.all(
      // One this copy can't link at all is left out, and the phone says so.
      SETUP_VENDORS.filter((id) => this.account(id).ready?.() !== false).map(async (id): Promise<SetupVendorInfo> => {
        const a = this.account(id);
        const read = (s: AccountStatus) => (a.local ? localState(s, choices[id]) : vendorState(s, choices[id]));
        let s = await a.status();
        // One slow or failed answer doesn't mean it's gone.
        if (gone(read(s)) && this.vendors.some((v) => v.id === id && v.state === "linked") && choices[id] !== "off") s = await a.status();
        const signIn = a.local ? undefined : this.signIns.see(id, s, choices[id], this.o.agentOf?.(id));
        const now = read(s);
        const v: SetupVendorInfo = {
          id,
          // Its tool still believes in a sign-in that the vendor refuses.
          ...(signIn?.state === "ended" && now.state === "linked" ? { state: "off" as const } : now),
          ...(signIn ? { signIn } : {}),
          ...(s.account ? { account: s.account.slice(0, 200) } : {}),
          ...(s.runs ? { runs: s.runs } : {}),
          ...(s.plan ? { plan: s.plan.slice(0, 60) } : {}),
          // One whose plan was refused is signed in, too, though its tool can't say so.
          ...((s.signedIn || (s.unchecked && saysNoPlan(this.jobs.get(id)?.note ?? ""))) && a.deviceLogin ? { canSwitch: true as const } : {}),
          ...(a.anyPlan ? { anyPlan: true as const } : {}),
        };
        const usage = v.state === "linked" ? await this.o.usage?.(id).catch(() => undefined) : undefined;
        return usage ? { ...v, usage } : v;
      }),
    );
    const on = await this.o.startup?.isOn().catch(() => undefined);
    const reach = await this.o.reach?.tools().catch(() => undefined);
    if (mine !== this.looks) return; // a later look knows more
    this.vendors = found;
    if (reach) this.reachTools = reach;
    if (on !== undefined && on !== this.startup?.on) this.startup = { on };
  }

  private async unlink(vendor: SetupVendor) {
    // Only what OpenComs signed in itself is deleted. The vendor CLIs belong to the person, who may use them elsewhere.
    if (vendor === "chatgpt") (this.o.chatGptUnlink ?? unlinkChatGpt)();
    (this.o.microsoft ?? MICROSOFT)[vendor]?.unlink();
    this.o.choose(vendor, "off");
    this.jobs.delete(vendor);
    this.log(`${this.account(vendor).name} unlinked from the phone`);
    await this.refresh();
  }

  private async link(vendor: SetupVendor, install: boolean, other: boolean, again: boolean, anyPlan: boolean, signal: AbortSignal) {
    const a = this.account(vendor);
    if (a.local) {
      const { problem } = await a.status();
      signal.throwIfAborted();
      if (problem) throw failed(problem);
      return this.tryOut(vendor, signal);
    }
    if (anyPlan) {
      if (!a.anyPlan) throw failed(`${a.name} has only one way to sign in.`);
      return this.linkAnyPlan(a.anyPlan, vendor, install, signal);
    }
    await this.installTool(a, vendor, install, signal);

    const s = await a.status();
    // Some can't say who is signed in, but the person knows.
    if (other && (s.signedIn || s.unchecked) && a.deviceLogin) {
      // Whatever worked before was the other account.
      this.o.choose(vendor, "off");
      if (a.logout) await this.run(a.logout, signal, MINUTES);
      await this.signIn(a, vendor, signal);
    } else if (again || this.signIns.refused(vendor) || (!s.linked && !s.signedIn)) {
      // Some CLIs can't say whether someone is signed in: a test message can.
      const maybe = s.installed && !s.signedOut && !again && !this.signIns.refused(vendor);
      if (maybe) this.step({ vendor, step: "testing" });
      const problem = maybe ? await this.o.test(vendor, signal) : "";
      signal.throwIfAborted();
      if (problem === null) return this.finish(vendor);
      if (problem && (problem === COPILOT_BLOCKED || saysNoPlan(problem) || a.signInThere)) throw failed(problem); // signed in already, or only possible there
      await this.signIn(a, vendor, signal);
    }
    signal.throwIfAborted();
    await this.tryOut(vendor, signal);
  }

  /** Installs the vendor's own tool when it isn't there, after the person agreed. */
  private async installTool(a: Account, vendor: SetupVendor, install: boolean, signal: AbortSignal) {
    if (a.bin && !(await this.has(a.bin))) await addInstallDirs(); // installed since we started?
    if (a.bin && !(await this.has(a.bin))) {
      const step = a.install?.();
      if (!step) throw failed(`${a.name}'s own app (${a.bin}) has to be installed on the computer first.`);
      if (!install) throw new Stop("confirm_install", { installs: step.display });
      this.step({ vendor, step: "installing" });
      const turn = this.installing.then(() => (signal.throwIfAborted(), this.run(step, signal, 10 * MINUTES)));
      this.installing = turn.catch(() => {});
      const r = await turn;
      await addInstallDirs();
      if (r.code !== 0 || !(await this.has(a.bin))) throw failed(`The install didn't finish. On the computer, run: ${step.display}`);
    }
  }

  /** With the vendor's own tool, on whatever plan the person has. */
  private async linkAnyPlan(tool: Account, vendor: SetupVendor, install: boolean, signal: AbortSignal) {
    await this.installTool(tool, vendor, install, signal);
    const s = await tool.status();
    signal.throwIfAborted();
    if (!s.linked || this.signIns.refused(vendor)) {
      // On a screen the browser is simpler: a code has to be allowed in the account's settings first.
      const screen = !(this.o.noDesktop ?? noDesktop)();
      await this.signIn({ ...tool, deviceLogin: screen ? undefined : tool.deviceLogin }, vendor, signal);
    }
    // Otherwise the usual sign-in, whose plan isn't enough, would go on answering.
    if (vendor === "chatgpt") (this.o.chatGptUnlink ?? unlinkChatGpt)();
    signal.throwIfAborted();
    await this.tryOut(vendor, signal);
  }

  private async tryOut(vendor: SetupVendor, signal: AbortSignal) {
    this.step({ vendor, step: "testing" });
    const problem = await this.o.test(vendor, signal);
    signal.throwIfAborted();
    if (problem) throw failed(problem);
    await this.finish(vendor);
  }

  private async finish(vendor: SetupVendor) {
    this.o.choose(vendor, "on");
    await this.refresh();
  }

  private async signIn(a: Account, vendor: SetupVendor, signal: AbortSignal) {
    try {
      await this.askToSignIn(a, vendor, signal);
    } finally {
      forgetAccounts();
    }
    this.signIns.works(vendor);
    await this.look(); // so the phone shows who it is while the test runs
  }

  private async askToSignIn(a: Account, vendor: SetupVendor, signal: AbortSignal) {
    const codex = vendor === "chatgpt" && (a.bin === "codex" || this.signIns.agent(vendor) === "codex");
    const here = vendor === "chatgpt" ? !codex : !a.deviceLogin; // Codex without a screen gets its code
    if (here && (this.o.noDesktop ?? noDesktop)()) throw failed(`${this.computer} has no desktop to sign in on. Run this there: ${a.agents.includes("chatgpt") || !a.login ? `npx opencoms link ${vendor}` : a.login.display}`);
    this.step({ vendor, step: "sign_in" });
    if (vendor === "chatgpt" && !codex) {
      await (this.o.chatGptSignIn ?? ((sig) => signInWithChatGpt({ log: this.log, signal: sig })))(signal);
      return;
    }
    const microsoft = (this.o.microsoft ?? MICROSOFT)[vendor];
    if (microsoft) return microsoft.signIn({ log: this.log, signal });
    const more = (await a.loginArgs?.()) ?? [];
    const login = a.deviceLogin ?? a.login!;
    const step = { ...login, args: [...login.args, ...more] };
    let shown = ""; // what the person was given to sign in with
    const limit = 15 * MINUTES;
    const from = Date.now();
    const r = await this.run(step, signal, limit, (all) => {
      if (shown || !a.deviceLogin) return;
      const d = findDeviceCode(all, a.deviceLogin.hosts, a.deviceLogin.linkHosts);
      if (!d) return;
      shown = d.code ? "code" : "sign-in page";
      this.step({ vendor, step: "sign_in", ...d });
    });
    // Copilot: "Device code expired before authorization completed"
    if (r.code !== 0 && shown && (/\bexpired\b/i.test(r.output) || Date.now() - from >= limit))
      throw failed(`The ${shown} ran out. Try again for a new one.`);
    if (codex && a.deviceLogin && r.code !== 0 && !shown) throw failed("In ChatGPT's security settings, turn on device code sign-in. Then try again.");
    if (r.code !== 0) throw failed(`${a.name}'s sign-in didn't finish.`);
  }

  private async run(s: Step, signal: AbortSignal, timeoutMs: number, onOutput: (all: string) => void = () => {}) {
    const r = await (this.o.runStep ?? runStep)(s, { signal, onOutput, timeoutMs });
    signal.throwIfAborted();
    return r;
  }

  private has(bin: string) {
    return (this.o.installed ?? onPath)(bin);
  }
}

const gone = (v: { state: SetupVendorInfo["state"] }) => v.state === "off" || v.state === "not_installed";

function vendorState(s: AccountStatus, choice?: "on" | "off"): Omit<SetupVendorInfo, "id"> {
  if (s.installed === false) return { state: "not_installed" };
  if (choice === "off") return { state: "off" };
  if (s.linked) return { state: "linked", detail: s.detail.slice(0, 200) };
  if (s.signedOut || s.installed === undefined) return { state: "off" };
  // Signed in as far as we know: it answered a test message when it was linked.
  return { state: choice === "on" ? "linked" : "unknown" };
}

/** A linked one stays linked while it isn't running: starting it is all it takes. */
function localState(s: AccountStatus, choice?: "on" | "off"): Omit<SetupVendorInfo, "id"> {
  if (choice === "on" || (choice !== "off" && s.linked)) return { state: "linked", detail: s.detail.slice(0, 200) };
  return { state: s.installed ? "off" : "not_installed" };
}

/**
 * The sign-in page and one-time code in a CLI's output. Only pages on the vendor's own hosts count.
 * On linkHosts the link itself carries the one-time part, so there is no code.
 */
export function findDeviceCode(output: string, hosts: string[], linkHosts: string[] = []): { url: string; code?: string } | null {
  const text = output.replace(/\x1b\[[0-9;?]*[A-Za-z]/g, "");
  const urls = [...text.matchAll(/https:\/\/[^\s"'<>)\]]+/g)].map((m) => m[0].replace(/[.,;:]+$/, ""));
  const on = (list: string[]) => (u: string) => {
    try {
      const h = new URL(u).hostname;
      return list.some((x) => h === x || h.endsWith("." + x));
    } catch {
      return false;
    }
  };
  // Output comes in pieces: without something after it, the link may still be half a link.
  const link = urls.filter(on(linkHosts)).find((u) => /\s/.test(text[text.indexOf(u) + u.length] ?? ""));
  if (link) return { url: link };
  const url = urls.find(on(hosts));
  if (!url) return null;
  let code: string | null = null;
  for (const k of ["user_code", "code"]) code ??= new URL(url).searchParams.get(k);
  code ??= text.replaceAll(url, " ").match(/\b[A-Z0-9]{3,5}-[A-Z0-9]{3,5}\b/)?.[0] ?? null;
  return code && code.length <= 32 ? { url, code } : null;
}

/**
 * Installers change PATH only for new terminals. This program, and one it is restarted from, keep the old one,
 * so add what a new terminal would get: at every start and after an install.
 */
export async function addInstallDirs() {
  const win = process.platform === "win32";
  const dirs = [join(homedir(), ".grok", "bin"), join(homedir(), ".local", "bin"), join(homedir(), ".opencode", "bin"), join(homedir(), ".kimi-code", "bin")].filter((d) => existsSync(d));
  if (win) {
    if (process.env.APPDATA) dirs.push(join(process.env.APPDATA, "npm")); // npm install -g
    for (const key of ["HKCU\\Environment", "HKLM\\SYSTEM\\CurrentControlSet\\Control\\Session Manager\\Environment"]) {
      const r = await run("reg", ["query", key, "/v", "Path"], { timeoutMs: 10_000 }).catch(() => undefined);
      dirs.push(...pathFromRegistry(r?.stdout ?? "", process.env));
    }
  }
  process.env.PATH = withDirs(process.env.PATH ?? "", dirs, win ? ";" : ":", win);
}

/** The folders in `reg query ... /v Path` output, with %NAMES% filled in. */
export function pathFromRegistry(output: string, env: Record<string, string | undefined>): string[] {
  const value = /^\s*Path\s+REG_(?:EXPAND_)?SZ\s+(.+?)\s*$/im.exec(output)?.[1] ?? "";
  const names = new Map(Object.entries(env).map(([k, v]) => [k.toUpperCase(), v]));
  return value.split(";").map((d) => d.trim().replace(/%([^%]+)%/g, (all, n: string) => names.get(n.toUpperCase()) ?? all)).filter(Boolean);
}

/** `path` with the missing `dirs` at the end, so nothing already found changes. */
export function withDirs(path: string, dirs: string[], sep: string, ignoreCase: boolean): string {
  const same = (d: string) => (ignoreCase ? d.toLowerCase() : d).replace(/[\\/]+$/, "");
  const all = path.split(sep).filter(Boolean);
  const has = new Set(all.map(same));
  for (const d of dirs) if (!has.has(same(d))) (has.add(same(d)), all.push(d));
  return all.join(sep);
}

/** Run a fixed command with no input, showing its output in the terminal too. */
export const runStep: RunStep = (s, o) =>
  new Promise((resolve, reject) => {
    const win = process.platform === "win32";
    const l = resolveLaunch(s.cmd, s.args);
    // Its own process group (or taskkill /T on Windows), so cancelling also stops what it started.
    const child = spawn(l.file, l.args, { stdio: ["ignore", "pipe", "pipe"], windowsVerbatimArguments: l.verbatim, windowsHide: true, detached: !win });
    let output = "";
    const kill = () => {
      if (!child.pid) return;
      if (win) spawn("taskkill", ["/pid", String(child.pid), "/T", "/F"], { stdio: "ignore", windowsHide: true }).on("error", () => {});
      else
        try {
          process.kill(-child.pid, "SIGTERM");
        } catch {
          // already gone
        }
    };
    const timer = setTimeout(kill, o.timeoutMs);
    o.signal.addEventListener("abort", kill);
    if (o.signal.aborted) kill();
    for (const stream of [child.stdout, child.stderr])
      stream.setEncoding("utf8").on("data", (d: string) => {
        process.stdout.write(d);
        output = (output + d).slice(-20_000);
        o.onOutput(output);
      });
    const done = () => {
      clearTimeout(timer);
      o.signal.removeEventListener("abort", kill);
    };
    child.on("error", (e) => (done(), reject(e)));
    // Not "close": a browser the command opened may hold its output open for as long as it runs.
    child.on("exit", (code) => (done(), setTimeout(() => resolve({ code: code ?? 1, output }), 200)));
  });
