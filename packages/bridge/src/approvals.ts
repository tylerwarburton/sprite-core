import { createHash, randomBytes, randomUUID } from "node:crypto";
import type { Change } from "./connect.js";
import type { ActionAnswer, ActionRequest, Adapter, AgentMode } from "./adapters/types.js";
import { parseApprovalsDo, type AgentConnections, type AgentTools, type Approval, type ApprovalsState, type ConnectionChange, type OpenClawApprovals } from "./openclaw-approvals.js";
import { isOpen, isRule, isWhole, opened, serverOf, switched } from "./tool-rules.js";

/** Same limit as for OpenClaw's requests. */
const MAX_TEXT = 20_000;
/** The relay takes at most 256 KB, and encryption makes a message a third longer. */
const MAX_BYTES = 150_000;
const MAX_TOOL_BYTES = 60_000;
const MAX_CONNECTION_BYTES = 30_000;
const MAX_ITEMS = 8;
const KEEP_CLOSED_MS = 10 * 60_000;

export interface ApprovalDeskOptions {
  /** may this phone decide? (its pairing proof checked out) */
  allowed: () => boolean;
  /** OpenClaw's own requests, shown in the same list */
  openclaw?: OpenClawApprovals;
  /** how long an agent waits for an answer; none by then means no */
  waitMs?: number;
  /** what the person chose for each agent */
  modes?: { get: (agent: string) => AgentMode | undefined; set: (agent: string, mode: AgentMode) => void };
  /** connected tools the person switched on, for agents that can't ask */
  tools?: { get: (agent: string) => string[]; set: (agent: string, tools: string[]) => void };
  /** may an agent that can't ask run commands and change files? */
  acts?: { get: (agent: string) => boolean; set: (agent: string, on: boolean) => void };
  log?: (m: string, kept?: string) => void;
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
  /** the agents in use now; set by the bridge */
  agents: () => Adapter[] = () => [];
  private items = new Map<string, Approval & { closedAt?: number; done: (a: ActionAnswer) => void }>();
  private connected = new Map<string, Omit<AgentConnections, "agent" | "add" | "change">>();
  private changes = new Map<string, ConnectionChange>();
  private lookups = new Map<string, Pick<AgentTools, "state" | "blocked"> & { names: string[] }>();
  private log: (m: string, kept?: string) => void;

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

  /** Asking is what happens whenever anything else isn't certain. */
  mode(a: Adapter): AgentMode {
    const chosen = this.o.modes?.get(a.id);
    if (!chosen) return a.ownMode?.() ?? "ask";
    return this.o.allowed() && a.offers?.().includes(chosen) ? chosen : "ask";
  }

  /** The chosen mode doesn't work on this computer: ask again, and let the phone show that. */
  refused(a: Adapter, mode: AgentMode, why?: string) {
    if (this.o.modes?.get(a.id) !== mode) return;
    this.log(`${a.name}: ${mode} doesn't work on this computer, so it asks again${why ? ` (${why.slice(0, 300)})` : ""}`);
    this.o.modes.set(a.id, "ask");
    a.modeChanged?.();
    this.onChange(this.state());
  }

  private choose(agent: string, mode: AgentMode) {
    const a = this.agents().find((x) => x.id === agent);
    if (!this.o.modes || !a?.offers?.().includes(mode)) return this.log("ignored a mode this agent doesn't have");
    this.o.modes.set(agent, mode);
    this.log(`${a.name}: the phone chose ${mode}`);
    a.modeChanged?.();
  }

  /** Ask the agent's own app which connected tools it has. That starts its servers, so only when the phone asks. */
  private async lookUp(a: Adapter) {
    const before = this.lookups.get(a.id);
    if (before?.state === "looking") return;
    this.lookups.set(a.id, { names: before?.names ?? [], blocked: before?.blocked, state: "looking" });
    const names = await a.listTools!().catch((e: Error) => void this.log(`${a.name}: couldn't list its connected tools: ${e.message}`));
    this.lookups.set(a.id, { names: names ?? before?.names ?? [], state: names ? "ready" : "failed", blocked: await this.blocked(a) });
    this.onChange(this.state());
  }

  /** The same for what an agent is connected to. Its program's own words stay out of the log: they can hold an address or a key. */
  private async lookUpConnections(a: Adapter) {
    const before = this.connected.get(a.id);
    if (before?.state === "looking") return;
    this.connected.set(a.id, { state: "looking", servers: before?.servers ?? [] });
    const servers = await a.connections!().catch(() => null);
    if (!servers) this.log(`${a.name}: ${servers === null ? "couldn't list" : "can't be asked about"} its connections`);
    this.connected.set(a.id, { state: servers ? "ready" : servers === null ? "failed" : "unknown", servers: servers ?? [] });
    // While something is being changed the list goes along with how that ended.
    if (this.changes.get(a.id)?.state !== "working") this.onChange(this.state());
  }

  private looks = new Map<string, Promise<void>>();

  /** One look at a time; who asks meanwhile waits for the same answer. */
  private lookUpAll(a: Adapter): Promise<void> {
    const now = this.looks.get(a.id);
    if (now) return now;
    const look = (async () => {
      if (a.listTools) await this.lookUp(a);
      if (a.connections) await this.lookUpConnections(a);
    })().finally(() => this.looks.delete(a.id));
    this.looks.set(a.id, look);
    return look;
  }

  /**
   * Change an agent's own settings, then look at them again: only what its program shows afterwards counts as done.
   * The address and the key stay out of the log and out of the answer.
   */
  private async change(a: Adapter, c: Change) {
    if (this.changes.get(a.id)?.state === "working") return this.log(`${a.name}: ignored a change while another one is being made`);
    const known = () => this.connected.get(a.id)?.servers.find((s) => s.name === c.name);
    const end = (state: ConnectionChange["state"], why?: ConnectionChange["why"]) => {
      this.changes.set(a.id, { action: c.action, name: c.name, state, ...(why ? { why } : {}) });
      this.onChange(this.state());
    };
    if (c.action !== "add" && !known()?.can?.includes(c.action)) return this.log("ignored a connection that can't be changed");
    end("working");
    try {
      if (c.action === "add") {
        const url = address(c.url);
        if (!url) return end("failed", "address");
        // It may have been added on the computer since.
        await this.lookUpAll(a);
        if (this.connected.get(a.id)?.state !== "ready") return end("failed", "agent");
        if (this.connected.get(a.id)!.servers.some((s) => s.name.toLowerCase() === c.name.toLowerCase())) return end("failed", "exists");
        await a.changeConnection!({ ...c, url });
      } else {
        await a.changeConnection!(c);
        // Another server with this name mustn't find the switches of the old one.
        if (c.action === "remove" && this.o.tools) {
          const now = this.o.tools.get(a.id);
          const left = now.filter((t) => serverOf(t.replace(/^!/, "")) !== c.name);
          if (left.length !== now.length) this.o.tools.set(a.id, left);
        }
      }
      await this.lookUpAll(a);
      const s = known();
      const done = this.connected.get(a.id)?.state === "ready" && (c.action === "add" ? !!s : c.action === "remove" ? !s : !!s && (s.status === "off") !== c.on);
      this.log(`${a.name}: the phone's change of its connections ${done ? "is done" : "didn't work"} (${c.action})`);
      end(done ? "done" : "failed", done ? undefined : "agent");
    } catch (e) {
      this.log(`${a.name}: couldn't ${c.action} a connection: ${c.action === "add" ? without(c, (e as Error).message) : (e as Error).message}`);
      end("failed", "agent");
    }
  }

  private blocked = async (a: Adapter) => a.toolsBlocked?.().catch(() => "version" as const);

  private async switchTool(a: Adapter, tool: string, on: boolean) {
    const now = this.o.tools!.get(a.id);
    const names = this.lookups.get(a.id)?.names ?? [];
    const listed = isWhole(tool) ? names.some((n) => serverOf(n) === serverOf(tool)) : names.includes(tool);
    if (!isRule(tool) || tool.startsWith("!") || (on && !listed)) return this.log("ignored a tool that wasn't on the list");
    const next = switched(now, tool, on, names);
    if (next.join() === [...now].sort().join()) return;
    this.o.tools!.set(a.id, next);
    this.log(`${a.name}: the phone turned ${tool} ${on ? "on" : "off"}`);
    const blocked = await this.blocked(a);
    const latest = this.lookups.get(a.id);
    this.lookups.set(a.id, { names: latest?.names ?? [], state: latest?.state ?? "idle", blocked });
  }

  private switchActs(a: Adapter, on: boolean) {
    if (!this.o.acts) return this.log("ignored a switch this computer doesn't have");
    this.o.acts.set(a.id, on);
    this.log(`${a.name}: the phone turned commands and file changes ${on ? "on" : "off"}`);
  }

  private tools(): AgentTools[] {
    if (!this.o.tools || !this.o.allowed()) return [];
    let left = MAX_TOOL_BYTES;
    return this.agents().filter((a) => a.listTools).map((a) => {
      const { names = [], state = "idle", blocked } = this.lookups.get(a.id) ?? {};
      const may = opened(this.o.tools!.get(a.id));
      // The ones the person decided about come first, then what is on, so a list that's too long hides those last.
      const known = [...new Set([...may.tools, ...may.but, ...names])].map((name) => ({ name, on: isOpen(may, name) }));
      const chosen = new Set([...may.tools, ...may.but]);
      const rank = (t: { name: string; on: boolean }) => (chosen.has(t.name) ? 0 : t.on ? 1 : 2);
      const all = known.sort((x, y) => rank(x) - rank(y));
      const servers = [...new Set([...may.servers, ...known.map((t) => serverOf(t.name))])].sort().map((name) => ({ name, on: may.servers.includes(name) }));
      const tools = all.slice(0, 1000).filter((t) => (left -= Buffer.byteLength(JSON.stringify(t)) + 1) >= 0).sort((x, y) => (x.name < y.name ? -1 : 1));
      return { agent: a.id, state, tools, servers, ...(blocked ? { blocked } : {}), ...(this.o.acts ? { acts: this.o.acts.get(a.id) } : {}) };
    });
  }

  private connections(): AgentConnections[] {
    if (!this.o.allowed()) return [];
    let left = MAX_CONNECTION_BYTES;
    return this.agents().filter((a) => a.connections).map((a) => {
      const { state = "idle", servers = [] } = this.connected.get(a.id) ?? {};
      const shown = servers.map((s) => ({ ...s, name: visible(s.name).slice(0, 80) })).filter((s) => s.name && (left -= Buffer.byteLength(JSON.stringify(s)) + 1) >= 0);
      const change = this.changes.get(a.id);
      const may = !!a.changeConnection && state !== "unknown";
      const listed = may ? shown : shown.map(({ can: _, ...s }) => s);
      return { agent: a.id, state, servers: listed.sort((x, y) => (x.name.toLowerCase() < y.name.toLowerCase() ? -1 : 1)), ...(may ? { add: true as const } : {}), ...(change ? { change } : {}) };
    });
  }

  state(): ApprovalsState {
    const claw = this.o.openclaw?.state();
    const own = !this.o.allowed() ? [] : [...this.items.values()]
      .filter((i) => !i.closedAt || Date.now() - i.closedAt < KEEP_CLOSED_MS)
      .map(({ closedAt: _, done: __, ...i }) => i);
    const all = [...own, ...(claw?.items ?? [])].sort((a, b) => Number(a.state !== "open") - Number(b.state !== "open") || a.expiresAt - b.expiresAt);
    const tools = this.tools();
    const connections = this.connections();
    let left = MAX_BYTES - (tools.length ? Buffer.byteLength(JSON.stringify(tools)) : 0) - (connections.length ? Buffer.byteLength(JSON.stringify(connections)) : 0);
    const items = all.slice(0, MAX_ITEMS).filter((i, n) => (left -= Buffer.byteLength(JSON.stringify(i))) >= 0 || n === 0);
    const modes = !this.o.modes || !this.o.allowed() ? [] : this.agents().filter((a) => a.offers).map((a) => ({ agent: a.id, mode: this.mode(a), offers: a.offers!(), ...(a.cantAsk ? { cantAsk: true } : {}) }));
    return { session: this.session, access: claw?.access ?? "unavailable", ...(claw?.request ? { request: claw.request } : {}), items, ...(modes.length ? { modes } : {}), ...(tools.length ? { tools } : {}), ...(connections.length ? { connections } : {}) };
  }

  async do(body: unknown): Promise<ApprovalsState> {
    const d = parseApprovalsDo(body);
    const item = d?.action === "allow" || d?.action === "deny" ? this.items.get(d.id) : undefined;
    if (d?.action === "tools" || d?.action === "tool" || d?.action === "acts") {
      const a = this.agents().find((x) => x.id === d.agent && (x.listTools || (d.action === "tools" && x.connections)));
      if (d.session !== this.session || !this.o.allowed() || !this.o.tools || !a) this.log("ignored an approvals request that wasn't valid");
      else if (d.action === "tools") void this.lookUpAll(a);
      else if (d.action === "acts") this.switchActs(a, d.to === "on");
      else await this.switchTool(a, d.tool, d.to === "on");
    } else if (d?.action === "add" || d?.action === "switch" || d?.action === "remove") {
      const a = this.agents().find((x) => x.id === d.agent && x.connections && x.changeConnection);
      if (d.session !== this.session || !this.o.allowed() || !a) this.log("ignored an approvals request that wasn't valid");
      else void this.change(a, d.action === "add" ? { action: "add", ...d.server } : d.action === "switch" ? { action: "switch", name: d.server.name, on: d.to === "on" } : { action: "remove", name: d.server.name });
    } else if (d && (item || d.action === "mode")) {
      if (d.session !== this.session || !this.o.allowed()) this.log("ignored an approvals request that wasn't valid");
      else if (d.action === "mode") this.choose(d.agent, d.mode);
      else if (!item || !("seen" in d)) return this.state();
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
      this.log(`${agent.name}: ${shown.title}: waiting for an answer on the phone or watch`, `${agent.name}: a request: waiting for an answer`);
      this.onChange(this.state());
    });
  }

  private close(id: string, state: Exclude<ActionAnswer, "nobody">) {
    const i = this.items.get(id);
    if (i?.state !== "open") return;
    Object.assign(i, { state, closedAt: Date.now() });
    this.log(`${i.agentName}: ${i.title}: ${state}`, `${i.agentName}: a request: ${state}`);
    i.done(state);
    for (const [k, x] of this.items) if (x.closedAt && Date.now() - x.closedAt > KEEP_CLOSED_MS) this.items.delete(k);
    this.onChange(this.state());
  }
}

/** Whatever an error quotes, not the key, nor the part of the address that can hold one. */
const without = (s: { url: string; key?: string }, text: string) =>
  [s.url, /^https?:\/\/[^/?]+\/?(.*)$/i.exec(s.url)?.[1], s.key].reduce<string>((t, x) => (x ? t.replaceAll(x, "[removed]") : t), text);

/** An address without a name and password in it: those belong in the key. */
function address(text: string): string | undefined {
  try {
    const u = new URL(text);
    return /^https?:$/.test(u.protocol) && !u.username && !u.password ? u.href : undefined;
  } catch {
    return;
  }
}

/** Characters that hide or reorder text are written out, so what is read is what will happen. */
function visible(s: string): string {
  return s.replace(/\r\n/g, "\n").replace(/[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/gu, (c) => (c === "\n" || c === "\t" ? c : `\\u{${c.codePointAt(0)!.toString(16)}}`));
}
