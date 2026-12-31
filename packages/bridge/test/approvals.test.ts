import { describe, expect, it, vi } from "vitest";
import { describeAction } from "../src/adapters/claude-actions.js";
import type { Change } from "../src/connect.js";
import { ApprovalDesk, Bridge, parseApprovalsDo, type Adapter, type AgentMode, type ApprovalsState } from "../src/index.js";

const claude = { id: "claude-code", name: "Claude" };
const run = { title: "Run a command", summary: "Make a file", text: "touch b.txt" };
function desk(o: { allowed?: boolean; waitMs?: number } = {}) {
  const sent: ApprovalsState[] = [];
  const d = new ApprovalDesk({ allowed: () => o.allowed ?? true, waitMs: o.waitMs });
  d.onChange = (s) => sent.push(s);
  const act = (action: string, extra: object = {}) => {
    const i = d.state().items[0]!;
    return d.do({ session: d.session, action, id: i.id, seen: i.seen, ...extra });
  };
  return { d, sent, act };
}

describe("what waits for the person's OK", () => {
  it("shows the request and passes on the answer", async () => {
    const { d, sent, act } = desk();
    const answer = d.ask(claude, run);
    expect(sent.at(-1)).toMatchObject({ access: "unavailable", items: [{ ...run, agent: "claude-code", agentName: "Claude", canAllow: true, state: "open" }] });
    expect(d.busy).toBe(true);
    const after = await act("allow");
    expect(await answer).toBe("allowed");
    expect(after.items[0]!.state).toBe("allowed");
    expect(d.busy).toBe(false);
  });

  it("keeps the first answer", async () => {
    const { d, act } = desk();
    const answer = d.ask(claude, run);
    await act("deny");
    await act("allow");
    expect(await answer).toBe("denied");
    expect(d.state().items[0]!.state).toBe("denied");
  });

  it("ignores an answer to something else than what was shown", async () => {
    const { d, act } = desk({ waitMs: 200 });
    const answer = d.ask(claude, run);
    await act("allow", { seen: "other" });
    await act("allow", { session: "old" });
    await act("allow", { extra: 1 });
    expect(d.state().items[0]!.state).toBe("open");
    expect(await answer).toBe("expired");
  });

  it("is a no when no phone may decide, and tells that phone nothing", async () => {
    const { d } = desk({ allowed: false });
    expect(await d.ask(claude, run)).toBe("nobody");
    expect(d.state().items).toEqual([]);
  });

  it("is cancelled when the agent or the bridge stops", async () => {
    const { d } = desk();
    const c = new AbortController();
    const one = d.ask(claude, run, c.signal);
    const two = d.ask(claude, run);
    c.abort();
    expect(await one).toBe("cancelled");
    d.stop();
    expect(await two).toBe("cancelled");
  });

  it("can't be allowed when it's too long to show whole", async () => {
    const { d, act } = desk({ waitMs: 200 });
    const answer = d.ask(claude, { ...run, text: "x".repeat(20_001) });
    expect(d.state().items[0]!.canAllow).toBe(false);
    await act("allow");
    expect(await answer).toBe("expired");
  });

  it("writes out characters that hide or reorder text", () => {
    const { d } = desk();
    void d.ask(claude, { ...run, text: "a\r\nb\u202Ec\u0007\rd" });
    expect(d.state().items[0]!.text).toBe("a\nb\\u{202e}c\\u{7}\\u{d}d");
    d.stop();
  });

  it("stays small enough for the relay", () => {
    const { d } = desk();
    for (let i = 0; i < 8; i++) void d.ask(claude, { ...run, text: "\u20ac".repeat(19_000) });
    const s = d.state();
    expect(s.items.length).toBeGreaterThan(0);
    expect(Buffer.byteLength(JSON.stringify(s))).toBeLessThan(155_000);
    d.stop();
  });
});

describe("an agent's mode", () => {
  const make = (o: { allowed?: boolean; saved?: Record<string, AgentMode>; offers?: AgentMode[] } = {}) => {
    const saved = o.saved ?? {};
    const who = { allowed: o.allowed ?? true };
    let changes = 0;
    const a = { id: "claude-code", name: "Claude Code", offers: () => o.offers ?? ["ask", "auto", "full"], modeChanged: () => void changes++ } as unknown as Adapter;
    const plain = { id: "chatgpt", name: "ChatGPT" } as unknown as Adapter;
    const d = new ApprovalDesk({ allowed: () => who.allowed, modes: { get: (id) => saved[id], set: (id, m) => void (saved[id] = m) } });
    d.agents = () => [a, plain];
    const choose = (mode: string, extra: object = {}) => d.do({ session: d.session, action: "mode", agent: "claude-code", mode, ...extra });
    return { d, a, saved, who, choose, changes: () => changes };
  };

  it("is Ask until the person picks another one", async () => {
    const { d, a, saved, choose, changes } = make();
    expect(d.state().modes).toEqual([{ agent: "claude-code", mode: "ask", offers: ["ask", "auto", "full"] }]);
    // A rule on the computer: the phone has to know there will be no questions.
    d.agents = () => [Object.assign(Object.create(a), { cantAsk: true })];
    expect(d.state().modes![0]).toMatchObject({ mode: "ask", cantAsk: true });
    d.agents = () => [a];
    expect((await choose("full")).modes![0]!.mode).toBe("full");
    expect([d.mode(a), saved["claude-code"], changes()]).toEqual(["full", "full", 1]);
  });

  it("ignores what this agent, session or computer doesn't have", async () => {
    const { saved, choose } = make({ offers: ["ask", "auto"] });
    await choose("full");
    await choose("root");
    await choose("auto", { session: "old" });
    await choose("auto", { agent: "chatgpt" });
    await choose("auto", { id: "x" });
    expect(saved).toEqual({});
  });

  it("asks, whatever was saved, once the phone isn't proven", async () => {
    const { d, a, who, saved, choose } = make({ saved: { "claude-code": "full" } });
    expect(d.mode(a)).toBe("full");
    who.allowed = false;
    expect(d.mode(a)).toBe("ask");
    expect(d.state().modes).toBeUndefined();
    await choose("auto");
    expect(saved["claude-code"]).toBe("full");
  });

  it("starts from the person's own settings, which never undo a choice", () => {
    const { d, a, saved, who } = make();
    a.ownMode = () => "full";
    expect(d.mode(a)).toBe("full");
    saved["claude-code"] = "ask";
    expect(d.mode(a)).toBe("ask");
    who.allowed = false;
    expect(d.mode(a)).toBe("ask");
  });

  it("shows Ask again when a mode doesn't work", async () => {
    const { d, a, saved } = make({ saved: { "claude-code": "auto" } });
    const sent: ApprovalsState[] = [];
    d.onChange = (s) => sent.push(s);
    d.refused(a, "auto");
    expect(saved["claude-code"]).toBe("ask");
    expect(sent.at(-1)!.modes![0]!.mode).toBe("ask");
  });

  it("is the only thing its request may name", () => {
    expect(parseApprovalsDo({ session: "s", action: "allow", id: "1", seen: "h", mode: "full", agent: "claude-code" })).toBeNull();
    expect(parseApprovalsDo({ session: "s", action: "mode", agent: "claude-code" })).toBeNull();
    expect(parseApprovalsDo({ session: "s", action: "constructor" })).toBeNull();
  });
});

describe("connected tools of an agent that can't ask", () => {
  const make = (names: string[] | Error = ["db__get", "db__drop"]) => {
    const saved: Record<string, string[]> = {};
    const who = { allowed: true };
    const a = { id: "grok-build", name: "Grok", listTools: async () => { if (names instanceof Error) throw names; return names; }, toolsBlocked: async () => (saved["grok-build"]?.length ? "version" : undefined) } as unknown as Adapter;
    const d = new ApprovalDesk({ allowed: () => who.allowed, tools: { get: (id) => saved[id] ?? [], set: (id, t) => void (saved[id] = t) } });
    d.agents = () => [a, { id: "chatgpt", name: "ChatGPT" } as unknown as Adapter];
    const look = () => new Promise<ApprovalsState>((r) => { d.onChange = r; void d.do({ session: d.session, action: "tools", agent: "grok-build" }); });
    const turn = (tool: string, to: string, extra: object = {}) => d.do({ session: d.session, action: "tool", agent: "grok-build", tool, to, ...extra });
    return { d, saved, who, look, turn };
  };

  it("looks them up only when asked, and starts with all off", async () => {
    const { d, look } = make();
    expect(d.state().tools).toEqual([{ agent: "grok-build", state: "idle", tools: [], servers: [] }]);
    const done = look();
    expect(d.state().tools![0]!.state).toBe("looking");
    expect((await done).tools).toEqual([{ agent: "grok-build", state: "ready", tools: [{ name: "db__drop", on: false }, { name: "db__get", on: false }], servers: [{ name: "db", on: false }] }]);
  });

  it("turns on only what it listed, and anything off", async () => {
    const { saved, look, turn } = make();
    await turn("db__get", "on");
    expect(saved).toEqual({});
    await look();
    for (const no of ["app__*", "*", "k__*", "db__g*", "!db__get"]) await turn(no, "on");
    await turn("db__get", "yes");
    await turn("db__get", "on", { session: "old" });
    await turn("db__get", "on", { agent: "chatgpt" });
    expect(saved).toEqual({});
    const s = await turn("db__get", "on");
    expect(saved).toEqual({ "grok-build": ["db__get"] });
    expect(s.tools![0]).toMatchObject({ blocked: "version", tools: [{ name: "db__drop", on: false }, { name: "db__get", on: true }] });
    saved["grok-build"] = ["gone__x"];
    expect((await turn("gone__x", "off")).tools![0]!.blocked).toBeUndefined();
    expect(saved).toEqual({ "grok-build": [] });
  });

  it("switches a whole server, and one tool inside it", async () => {
    const { d, saved, look, turn } = make(["db__get", "db__drop", "app__list"]);
    await turn("db__*", "on");
    expect(saved, "not before it's on the list").toEqual({});
    await look();
    let t = (await turn("db__*", "on")).tools![0]!;
    expect(t.servers).toEqual([{ name: "app", on: false }, { name: "db", on: true }]);
    expect(t.tools).toEqual([{ name: "app__list", on: false }, { name: "db__drop", on: true }, { name: "db__get", on: true }]);
    t = (await turn("db__drop", "off")).tools![0]!;
    expect(t.servers).toContainEqual({ name: "db", on: true });
    expect(t.tools).toContainEqual({ name: "db__drop", on: false });
    expect(saved).toEqual({ "grok-build": ["!db__drop", "db__*"] });
    // After a restart nothing is looked up yet, and the switch must still say so.
    const later = new ApprovalDesk({ allowed: () => true, tools: { get: (id) => saved[id] ?? [], set: () => {} } });
    later.agents = d.agents;
    expect(later.state().tools![0]).toMatchObject({ state: "idle", tools: [{ name: "db__drop", on: false }], servers: [{ name: "db", on: true }] });
    await turn("db__*", "off");
    expect(saved).toEqual({ "grok-build": [] });
  });

  it("keeps quiet without a proven phone, and says when the list fails", async () => {
    const { d, saved, who, look, turn } = make(new Error("no"));
    expect((await look()).tools![0]!.state).toBe("failed");
    who.allowed = false;
    expect(d.state().tools).toBeUndefined();
    await turn("db__get", "on");
    expect(saved).toEqual({});
  });

  it("may act only once the person says so, where the computer has that switch", async () => {
    const { d, who } = make();
    const acts = (to: string, extra: object = {}) => d.do({ session: d.session, action: "acts", agent: "grok-build", to, ...extra });
    await acts("on"); // no such switch
    expect(d.state().tools![0]).not.toHaveProperty("acts");
    let on = false;
    (d as any).o.acts = { get: (id: string) => id === "grok-build" && on, set: (_: string, v: boolean) => void (on = v) };
    expect(d.state().tools![0]!.acts).toBe(false);
    for (const extra of [{ session: "old" }, { agent: "chatgpt" }, { tool: "db__get" }, { to: "yes" }]) await acts("on", extra);
    who.allowed = false;
    await acts("on");
    expect(on).toBe(false);
    who.allowed = true;
    expect((await acts("on")).tools![0]!.acts).toBe(true);
    expect((await acts("off")).tools![0]!.acts).toBe(false);
  });

  it("never hides one that's on, however long the list is", async () => {
    const { d, saved, look } = make(Array.from({ length: 3000 }, (_, i) => `server__a_tool_with_a_long_name_${i}`));
    saved["grok-build"] = ["zz__last"];
    const t = (await look()).tools![0]!.tools;
    expect(t.length).toBeLessThanOrEqual(1000);
    expect(t).toContainEqual({ name: "zz__last", on: true });
    expect(JSON.stringify(d.state()).length).toBeLessThan(70_000);
  });
});

describe("what Claude's request says", () => {
  it("leaves nothing out", () => {
    expect(describeAction("Bash", { command: "rm -r x", description: "Tidy up", dangerouslyDisableSandbox: true }).text).toBe("rm -r x\ndangerouslyDisableSandbox: true");
    expect(describeAction("Edit", { file_path: "/a", old_string: "1", new_string: "2", replace_all: true }).text).toBe("/a\n\nOld:\n1\n\nNew:\n2\nreplace_all: true");
    expect(describeAction("Write", { file_path: "/a", content: "hi" })).toEqual({ title: "Write a file", summary: "/a", text: "/a\n\nhi" });
    expect(describeAction("mcp__my_mail__send_email", { to: "sam" })).toEqual({ title: "Use send email (my mail)", summary: "send email (my mail)", text: "to: sam" });
  });
});

describe("telling a sleeping phone", () => {
  it("wakes it once for each new request, not for an answer", async () => {
    const { d, act } = desk();
    const crypto = { secure: true, ready: true, seal: (e: unknown) => e, open: (e: unknown) => e };
    const bridge = new Bridge({ relayUrl: "http://127.0.0.1:1", pair: "p_1", token: "t", adapters: [], crypto: crypto as never, approvals: d });
    const wakes: unknown[] = [];
    bridge.send = (async (_type: string, _body: unknown, extra: { wake?: true } = {}) => void wakes.push(extra.wake)) as never;
    void d.ask(claude, run);
    void d.ask(claude, { ...run, text: "ls" });
    await act("deny");
    d.stop();
    expect(wakes).toEqual([true, true, undefined, undefined]);
  });
});

describe("what each agent is connected to", () => {
  const make = (says: () => Promise<unknown>) => {
    const who = { allowed: true };
    const log: string[] = [];
    let asked = 0;
    const d = new ApprovalDesk({ allowed: () => who.allowed, tools: { get: () => [], set: () => {} }, log: (m) => log.push(m) });
    d.agents = () => [{ id: "claude-code", name: "Claude", connections: () => (asked++, says()) }, { id: "ollama", name: "Ollama" }] as unknown as Adapter[];
    const look = (extra: object = {}) => new Promise<ApprovalsState>((r) => {
      d.onChange = r;
      void d.do({ session: d.session, action: "tools", agent: "claude-code", ...extra });
    });
    return { d, who, log, look, asked: () => asked };
  };

  it("looks it up only when asked, for one agent, and shows none for an agent that only chats", async () => {
    const { d, look, asked } = make(async () => [{ name: "notes", status: "ok", tools: 2 }, { name: "Mail\u202e", status: "signin" }, { name: "x".repeat(300), status: "set" }]);
    expect(d.state().connections).toEqual([{ agent: "claude-code", state: "idle", servers: [] }]);
    expect(d.state().tools, "no switches, so older phones show none").toBeUndefined();
    expect(asked()).toBe(0);
    const done = look();
    expect(d.state().connections![0]!.state).toBe("looking");
    const c = (await done).connections!;
    expect(c).toEqual([{ agent: "claude-code", state: "ready", servers: [{ name: "Mail\\u{202e}", status: "signin" }, { name: "notes", status: "ok", tools: 2 }, { name: "x".repeat(80), status: "set" }] }]);
  });

  it("says when an agent can't be asked or couldn't answer, without its own words in the log", async () => {
    expect((await make(async () => undefined).look()).connections![0]).toEqual({ agent: "claude-code", state: "unknown", servers: [] });
    const bad = make(async () => { throw new Error("http://x/?key=SECRET"); });
    expect((await bad.look()).connections![0]).toEqual({ agent: "claude-code", state: "failed", servers: [] });
    expect(bad.log.join()).toBe("Claude: couldn't list its connections");
  });

  it("keeps it from a phone that isn't proven, and switches nothing", async () => {
    const { d, who, asked } = make(async () => []);
    await d.do({ session: d.session, action: "tool", agent: "claude-code", tool: "notes__*", to: "on" });
    await d.do({ session: d.session, action: "acts", agent: "claude-code", to: "on" });
    await d.do({ session: "old", action: "tools", agent: "claude-code" });
    who.allowed = false;
    await d.do({ session: d.session, action: "tools", agent: "claude-code" });
    expect(d.state().connections).toBeUndefined();
    expect(asked()).toBe(0);
  });

  it("stays small, however many there are", async () => {
    const { look } = make(async () => Array.from({ length: 2000 }, (_, i) => ({ name: `server ${i}`, status: "set" })));
    expect(JSON.stringify((await look()).connections).length).toBeLessThan(31_000);
  });
});

describe("changing what an agent is connected to", () => {
  const KEY = "SECRET-1";
  const server = { name: "notes", url: "https://example.com/mcp", key: KEY };
  /** An agent with settings of its own. `works` false: it says yes and does nothing. */
  const make = (o: { works?: boolean; fails?: string } = {}) => {
    const has = new Map<string, "ok" | "off">([["old", "ok"]]);
    const log: string[] = [];
    const did: Change[] = [];
    const rules = { now: ["old__*", "!old__drop", "older__get"] };
    const who = { allowed: true };
    const d = new ApprovalDesk({ allowed: () => who.allowed, tools: { get: () => rules.now, set: (_, t) => (rules.now = t) }, log: (m) => log.push(m) });
    const agent = {
      id: "codex", name: "ChatGPT",
      connections: async () => [...[...has].map(([name, status]) => ({ name, status, can: ["switch", "remove"] })), { name: "account", status: "ok" }],
      changeConnection: async (c: Change) => {
        did.push(c);
        if (o.fails) throw new Error(o.fails);
        if (o.works === false) return;
        if (c.action === "add") has.set(c.name, "ok");
        else if (c.action === "remove") has.delete(c.name);
        else has.set(c.name, c.on ? "ok" : "off");
      },
    };
    d.agents = () => [agent, { id: "claude-code", name: "Claude", connections: async () => [] }] as unknown as Adapter[];
    const now = () => d.state().connections![0]!;
    const act = async (body: object) => {
      await d.do({ session: d.session, agent: "codex", ...body });
      await vi.waitFor(() => expect(now().change?.state).not.toBe("working"));
      return now();
    };
    return { d, log, did, rules, who, act, now };
  };

  it("adds, switches and removes, and says so once the agent's own program shows it", async () => {
    const { d, log, did, rules, act } = make();
    expect(d.state().connections!.map((c) => c.add)).toEqual([true, undefined]);
    let c = await act({ action: "add", server });
    expect(c.change).toEqual({ action: "add", name: "notes", state: "done" });
    expect(c.servers.map((s) => s.name)).toEqual(["account", "notes", "old"]);
    expect(did[0]).toEqual({ action: "add", ...server });
    c = await act({ action: "switch", to: "off", server: { name: "old" } });
    expect(c.servers.at(-1)).toEqual({ name: "old", status: "off", can: ["switch", "remove"] });
    c = await act({ action: "remove", server: { name: "old" } });
    expect(c.servers.map((s) => s.name)).toEqual(["account", "notes"]);
    expect(rules.now, "a new server with that name starts closed").toEqual(["older__get"]);
    expect(JSON.stringify([d.state(), log])).not.toMatch(/SECRET|example\.com/);
  });

  it("says why it didn't work, and never replaces one", async () => {
    const taken = make();
    expect((await taken.act({ action: "add", server: { ...server, name: "OLD" } })).change).toEqual({ action: "add", name: "OLD", state: "failed", why: "exists" });
    expect((await taken.act({ action: "add", server: { ...server, url: "https://me:pw@example.com/" } })).change?.why).toBe("address");
    expect(taken.did).toEqual([]);
    const refused = make({ fails: `no "${KEY}" for https://example.com/s/SECRET-2?k=SECRET-3, /s/SECRET-2?k=SECRET-3` });
    expect((await refused.act({ action: "add", server: { ...server, url: "https://example.com/s/SECRET-2?k=SECRET-3" } })).change?.why).toBe("agent");
    expect(refused.log.join()).toContain("couldn't add a connection: no ");
    expect(JSON.stringify([refused.d.state(), refused.log])).not.toMatch(/SECRET/);
    expect((await make({ works: false }).act({ action: "add", server })).change, "it said yes, but there is none").toEqual({ action: "add", name: "notes", state: "failed", why: "agent" });
  });

  it("does nothing else that is asked for", async () => {
    const { d, did, who, act } = make();
    await act({ action: "tools" });
    const bad = [
      { action: "add", server: { name: "notes", command: "run me" } },
      { action: "add", server: { ...server, command: "run me" } },
      { action: "add", server: { ...server, name: "--notes" } },
      { action: "add", server: { ...server, name: "my notes" } },
      { action: "add", server: { ...server, url: "file:///etc/passwd" } },
      { action: "add", server: { ...server, key: "a\nb" } },
      { action: "add", server: { ...server, header: "X: y" } },
      { action: "add" },
      { action: "add", server, agent: "claude-code" },
      { action: "add", server, session: "old" },
      { action: "switch", server: { name: "old" } },
      { action: "switch", to: "off", server: { name: "account" } },
      { action: "remove", server: { name: "nobody" } },
      { action: "remove", server },
      { action: "tool", tool: "x__y", to: "on", server },
    ];
    for (const b of bad) await d.do({ session: d.session, agent: "codex", ...b });
    who.allowed = false;
    await d.do({ session: d.session, agent: "codex", action: "add", server });
    await new Promise((r) => setTimeout(r, 20));
    expect(did).toEqual([]);
  });
});
