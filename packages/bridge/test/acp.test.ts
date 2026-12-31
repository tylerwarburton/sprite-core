import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { describeAcp } from "../src/adapters/acp-actions.js";
import { COPILOT_BLOCKED } from "../src/adapters/cli-agents.js";
import { CopilotAdapter } from "../src/index.js";
import type { ActionAnswer, ActionRequest, AgentMode, AgentTurn, Choice } from "../src/index.js";
import { fakeCli } from "./fake-cli.js";

// Stands in for the real `copilot`: `--acp` as version 1.0.129 speaks it (Dec 25 2026), and `-p`.
const FAKE = `#!/usr/bin/env node
const fs = require("node:fs");
const has = (f) => fs.existsSync(__dirname + "/" + f);
const log = (o) => fs.appendFileSync(__dirname + "/log.jsonl", JSON.stringify(o) + "\\n");
const out = (o) => process.stdout.write(JSON.stringify({ jsonrpc: "2.0", ...o }) + "\\n");
log({ start: process.argv.slice(2), allowAll: process.env.COPILOT_ALLOW_ALL });
if (process.argv[2] === "-p") {
  if (has("old") && process.argv.includes("--assisted-approval")) { process.stderr.write("error: unknown option '--assisted-approval'"); process.exit(1); }
  if (has("refused")) { process.stderr.write("Error: Access denied by policy settings"); process.exit(1); }
  console.log("From -p."); process.exit(0);
}
if (has("no-acp")) { process.stderr.write("error: unknown option '--acp'"); process.exit(1); }
const open = {}; let n = 0, ask, prompt;
const options = (s) => [...(has("no-modes") ? [] : [{ id: "allow_all", currentValue: s.allow_all }]), { id: "model", currentValue: s.model }, { id: "reasoning_effort", currentValue: s.reasoning_effort }];
const once = [{ optionId: "a1", kind: "allow_once" }, { optionId: "aa", kind: "allow_always" }, { optionId: "r1", kind: "reject_once" }];
require("node:readline").createInterface({ input: process.stdin }).on("line", (l) => {
  const m = JSON.parse(l);
  log(m);
  const p = m.params, ok = (result) => out({ id: m.id, result }), no = (message) => out({ id: m.id, error: { code: -32000, message } });
  const up = (id, update) => out({ method: "session/update", params: { sessionId: id, update } });
  const say = (id, text) => { for (const w of text.split(/(?<= )/)) up(id, { sessionUpdate: "agent_message_chunk", messageId: "m1", content: { type: "text", text: w } }); };
  if (m.method === "initialize") return ok({ protocolVersion: 1 });
  if (m.method === "session/new") { if (has("refused")) return no("Authentication required"); const id = "s" + process.pid + "-" + ++n; open[id] = { allow_all: "off", model: "auto", reasoning_effort: "medium" }; return ok({ sessionId: id, configOptions: options(open[id]) }); }
  if (m.method === "session/load") {
    if (p.sessionId === "gone") return no("Session not found");
    open[p.sessionId] = { allow_all: "on", model: "auto", reasoning_effort: "medium" };
    say(p.sessionId, "What was said before.");
    return ok({ configOptions: options(open[p.sessionId]) });
  }
  if (m.method === "session/set_config_option") {
    if (p.configId === "allow_all" && p.value !== "off" && has("policy")) return ok({ configOptions: options(open[p.sessionId]) });
    if (p.value === "no-such") return no("Unknown model");
    open[p.sessionId][p.configId] = p.value;
    return ok({ configOptions: options(open[p.sessionId]) });
  }
  if (m.method === "session/cancel") return prompt && out({ id: prompt.id, result: { stopReason: "cancelled" } });
  if (m.method === "session/prompt") {
    prompt = m;
    const id = p.sessionId, text = p.prompt[0].text, end = () => ok({ stopReason: "end_turn" });
    if (text === "crash") process.exit(3);
    if (text === "hang") return;
    if (text === "fall back") { open[id].allow_all = "off"; up(id, { sessionUpdate: "config_option_update", configOptions: options(open[id]) }); }
    // Copilot 1.0.129, tried with a server that refuses
    const err = (t) => up(id, { sessionUpdate: "agent_message_chunk", content: { type: "text", text: "Error: " + t } });
    if (text === "refused later") { say(id, "Let me look."); err("402 You have no quota"); return end(); }
    if (text === "policy") { err("Access denied by policy settings. Your Copilot CLI policy setting may be preventing access."); return end(); }
    if (text === "went on") err("connection lost");
    if (text === "limit") return no("You reached your limit");
    if (/run it$|odd$/.test(text) && open[id].allow_all !== "on") {
      say(id, "Let me do that.");
      up(id, { sessionUpdate: "tool_call", toolCallId: "t1", kind: "execute" });
      ask = { id, prompt: m.id };
      return out({ id: 900, method: "session/request_permission", params: { sessionId: id, toolCall: { kind: "execute", title: "rm -r old", rawInput: text.endsWith("odd") ? {} : { command: "rm -r old", commands: ["rm"] } }, options: once } });
    }
    if (text === "plan") up(id, { sessionUpdate: "plan", entries: [{ content: "One", status: "completed" }, { content: "Two", status: "in_progress" }] });
    say(id, "Answer to " + text + ".");
    return end();
  }
  if (m.id === 900) {
    up(ask.id, { sessionUpdate: "tool_call_update", toolCallId: "t1", status: "completed" });
    if (m.result.outcome.optionId === "a1") say(ask.id, "It's gone.");
    else up(ask.id, { sessionUpdate: "agent_message_chunk", content: { type: "text", text: "Info: Operation cancelled by user" } });
    out({ id: ask.prompt, result: { stopReason: "end_turn" } });
  }
}).on("close", () => process.exit(0));
`;

const turn = (t: Partial<AgentTurn> = {}): AgentTurn => ({ text: "hi", thread: "a", history: [], system: "SYS", ...t });
const open: CopilotAdapter[] = [];
const quiet = () => {};

function setup(o: { mode?: AgentMode; answer?: ActionAnswer; files?: string[]; idleMs?: number; timeoutMs?: number } = {}) {
  const dir = mkdtempSync(join(tmpdir(), "acp-"));
  for (const f of o.files ?? []) writeFileSync(join(dir, f), "");
  const bin = fakeCli(dir, "copilot", FAKE);
  const asked: ActionRequest[] = [];
  const refused: AgentMode[] = [];
  const s = { mode: o.mode ?? ("ask" as AgentMode), choice: {} as Choice };
  const make = () => {
    const a = new CopilotAdapter({ bin, cwd: dir, instructionsDir: join(dir, "told"), idleMs: o.idleMs, timeoutMs: o.timeoutMs });
    a.askFirst = async (r) => (asked.push(r), o.answer ?? "allowed");
    a.mode = () => s.mode;
    a.choice = () => s.choice;
    a.onModeRefused = (m) => (refused.push(m), (s.mode = "ask"));
    open.push(a);
    return a;
  };
  const log = (): any[] => readFileSync(join(dir, "log.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l));
  const calls = (method: string) => log().filter((l) => l.method === method).map((l) => l.params);
  const set = () => calls("session/set_config_option").map((p) => `${p.configId}=${p.value}`);
  const told = () => readFileSync(join(dir, "told", ".github", "instructions", "opencoms.instructions.md"), "utf8");
  return { a: make(), make, dir, s, asked, refused, log, calls, set, told, starts: () => log().filter((l) => l.start).map((l) => l.start[0]) };
}

afterEach(() => {
  vi.unstubAllEnvs();
  for (const a of open.splice(0)) a.close();
});

describe("Copilot, when a phone can answer", () => {
  it("answers every message from one process and session, and streams", async () => {
    const t = setup();
    let heard = "";
    expect(await t.a.send(turn({ onText: (x) => (heard += x) }), quiet)).toBe("Answer to hi.");
    expect(heard).toBe("Answer to hi.");
    expect(await t.a.send(turn({ text: "more" }), quiet)).toBe("Answer to more.");
    expect(t.starts()).toEqual(["--acp"]);
    expect(t.calls("session/new")).toHaveLength(1);
    expect(t.told()).toContain("SYS");
    // a phone and a watch get other instructions
    await t.a.send(turn({ text: "on the watch", system: "SHORT" }), quiet);
    expect(t.calls("session/prompt").at(-1).prompt[0].text).toMatch(/^Instructions from the OpenComs app[^]*SHORT\n\nUser: on the watch$/);
  });

  it("counts the steps of its plan", async () => {
    const seen: unknown[] = [];
    await setup().a.send(turn({ text: "plan" }), (s) => s.progress && seen.push(s.progress));
    expect(seen).toEqual([{ done: 1, total: 2 }]);
  });

  it("asks before it acts, with all of what it would do", async () => {
    const yes = setup();
    const notes: (string | undefined)[] = [];
    let heard = "";
    expect(await yes.a.send(turn({ text: "run it", onText: (x) => (heard += x) }), (s) => notes.push("note" in s ? s.note : undefined))).toBe("It's gone.");
    expect(heard).toBe("Let me do that.\nIt's gone.");
    expect(notes).toEqual([undefined, "running a command", undefined]);
    expect(yes.asked).toEqual([{ title: "Run a command", summary: "rm -r old", text: "rm -r old" }]);
    expect(yes.log().find((l) => l.id === 900 && l.result).result).toEqual({ outcome: { outcome: "selected", optionId: "a1" } });
  });

  it.each([["denied", "Okay, I left that."], ["expired", "Nobody answered in time, so I left that."]] as const)("%s means no, and it says so", async (answer, says) => {
    const t = setup({ answer });
    expect(await t.a.send(turn({ text: "run it" }), quiet)).toBe(`Let me do that.\n${says}`);
    expect(t.log().find((l) => l.id === 900 && l.result).result.outcome.optionId).toBe("r1");
  });

  it("says no to what it can't show, without asking", async () => {
    const t = setup();
    expect(await t.a.send(turn({ text: "odd" }), quiet)).toContain("couldn't ask you");
    expect(t.asked).toEqual([]);
  });

  it("works as chosen on the phone, message by message", async () => {
    const t = setup({ mode: "auto" });
    await t.a.send(turn(), quiet);
    t.s.mode = "full";
    expect(await t.a.send(turn({ text: "run it" }), quiet)).toBe("Answer to run it.");
    t.s.mode = "ask";
    await t.a.send(turn({ text: "run it" }), quiet);
    expect(t.set()).toEqual(["allow_all=auto", "allow_all=on", "allow_all=off"]);
    expect(t.asked).toHaveLength(1);
  });

  it("asks when the chosen mode isn't allowed here", async () => {
    const t = setup({ mode: "full", files: ["policy"] });
    await t.a.send(turn({ text: "run it" }), quiet);
    expect(t.refused).toEqual(["full"]);
    expect(t.asked).toHaveLength(1);
    const old = setup({ mode: "auto", files: ["no-modes"] });
    await old.a.send(turn({ text: "run it" }), quiet);
    expect(old.refused).toEqual(["auto"]);
    expect(old.asked).toHaveLength(1);
  });

  it("an OK for everything in the environment counts only until a mode is chosen", async () => {
    vi.stubEnv("COPILOT_ALLOW_ALL", "true");
    const t = setup();
    expect(t.a.ownMode()).toBe("full");
    await t.a.send(turn(), quiet);
    expect(t.log()[0].allowAll).toBe("");
    vi.stubEnv("COPILOT_ALLOW_ALL", "0");
    expect(t.a.ownMode()).toBeUndefined();
  });

  it("sets the mode again when Copilot itself has left it", async () => {
    const t = setup({ mode: "auto" });
    await t.a.send(turn({ text: "fall back" }), quiet);
    await t.a.send(turn({ text: "more" }), quiet);
    await t.a.send(turn({ text: "still" }), quiet);
    expect(t.set()).toEqual(["allow_all=auto", "allow_all=auto"]);
  });

  it("after a restart it goes on with the conversation, in the mode chosen now", async () => {
    const t = setup();
    t.a.sessions.set("a", "old-1");
    let heard = "";
    expect(await t.a.send(turn({ text: "run it", onText: (x) => (heard += x) }), quiet)).toBe("It's gone.");
    expect(heard).not.toContain("before");
    expect(t.set()).toEqual(["allow_all=off"]); // it was on
    expect(t.asked).toHaveLength(1);
  });

  it("starts over with what was said last when its session is gone", async () => {
    const t = setup();
    t.a.sessions.set("a", "gone");
    await t.a.send(turn({ history: [{ role: "user", content: "I'm Kim" }] }), quiet);
    expect(t.calls("session/prompt")[0].prompt[0].text).toBe("Conversation so far:\nUser: I'm Kim\n\nUser: hi");
    expect(t.a.sessions.get("a")).not.toBe("gone");
  });

  it("uses the model and thinking chosen on the phone, and its own again afterwards", async () => {
    const t = setup();
    t.s.choice = { model: "m-1", effort: "low" };
    await t.a.send(turn(), quiet);
    expect(t.set()).toEqual(["allow_all=off", "model=m-1", "reasoning_effort=low"].slice(1));
    t.s.choice = {};
    await t.a.send(turn(), quiet);
    expect(t.calls("session/new")).toHaveLength(2);
    t.s.choice = { model: "no-such" };
    await expect(t.a.send(turn(), quiet)).rejects.toThrow("Copilot failed: Unknown model");
  });

  it("falls back to copilot -p, which can't ask, in the chosen mode", async () => {
    const t = setup({ files: ["no-acp"] });
    expect(await t.a.send(turn(), quiet)).toBe("From -p.");
    t.s.mode = "full";
    await t.a.send(turn(), quiet);
    const runs = t.log().map((l) => l.start.join(" "));
    expect(runs[0]).toBe("--acp");
    expect(runs[1]).not.toContain("allow");
    expect(runs[2]).toContain("--allow-all");
    expect(runs).toHaveLength(3); // it isn't tried again for each message
    const old = setup({ mode: "auto", files: ["no-acp", "old"] });
    expect(await old.a.send(turn(), quiet)).toBe("From -p.");
    expect(old.refused).toEqual(["auto"]);
  });

  it("says why GitHub refuses", async () => {
    await expect(setup({ files: ["refused"] }).a.send(turn(), quiet)).rejects.toThrow(COPILOT_BLOCKED);
    await expect(setup().a.send(turn({ text: "limit" }), quiet)).rejects.toThrow("Copilot failed: You reached your limit");
  });

  it("takes an error that Copilot hands over like an answer for what it is", async () => {
    let heard = "";
    const { a } = setup();
    await expect(a.send(turn({ text: "policy", onText: (x) => (heard += x) }), quiet)).rejects.toThrow(COPILOT_BLOCKED);
    expect(heard).toBe("");
    await expect(a.send(turn({ text: "refused later" }), quiet)).rejects.toThrow("Copilot failed: 402 You have no quota");
    expect(await a.send(turn({ text: "went on" }), quiet)).toBe("Answer to went on.");
  });

  it("can be stopped, and a crash is reported, not repeated", async () => {
    const t = setup();
    const c = new AbortController();
    const hung = t.a.send(turn({ text: "hang", signal: c.signal }), quiet);
    await vi.waitFor(() => expect(t.calls("session/prompt")).toHaveLength(1), 10_000);
    c.abort();
    await expect(hung).rejects.toThrow("cancelled");
    expect(await t.a.send(turn(), quiet)).toBe("Answer to hi.");
    await expect(t.a.send(turn({ text: "crash" }), quiet)).rejects.toThrow("Copilot stopped");
    expect(await t.a.send(turn(), quiet)).toBe("Answer to hi.");
    expect(t.starts()).toEqual(["--acp", "--acp"]);
    await expect(setup({ timeoutMs: 50 }).a.send(turn({ text: "hang" }), quiet)).rejects.toThrow("took longer");
  });

  it("closes when nobody talks to it, and goes on when somebody does", async () => {
    const t = setup({ idleMs: 30 });
    await t.a.send(turn(), quiet);
    await new Promise((r) => setTimeout(r, 200));
    expect(await t.a.send(turn(), quiet)).toBe("Answer to hi.");
    expect(t.starts()).toHaveLength(2);
    expect(t.calls("session/load")).toHaveLength(1);
  });
});

describe("what a request says", () => {
  const options = [{ optionId: "y", kind: "allow_once" }];
  it("shows a change with its text, and anything unknown as it came", () => {
    expect(describeAcp({ toolCall: { kind: "edit", title: "Edit file", rawInput: { fileName: "/w/a.txt", diff: "\n-a\n+b\n" } }, options })?.ask).toEqual({ title: "Change a file", summary: "/w/a.txt", text: "/w/a.txt\n\n-a\n+b" });
    expect(describeAcp({ toolCall: { kind: "execute", title: "ls", rawInput: { command: "ls", outsideSandbox: true } }, options })?.ask.text).toContain('"outsideSandbox": true');
    expect(describeAcp({ toolCall: { kind: "read", title: "Access paths outside trusted directories", rawInput: { path: "/etc/x" } }, options })?.ask).toMatchObject({ title: "Read a file", text: expect.stringContaining("/etc/x") });
    const tool = (more: object) => describeAcp({ toolCall: { kind: "execute", title: "MCP Tool send", rawInput: { ServerName: "mail", ToolName: "send", ...more } }, options })?.ask;
    expect(tool({ Arguments: {} })).toEqual({ title: "Use a tool", summary: "send (mail)", text: "send (mail)" });
    // whatever shape it has, the person sees it
    for (const more of [{ Arguments: { to: "Kim" } }, { Arguments: "Kim" }, { Arguments: ["Kim"] }, { Arguments: {}, Extra: "Kim" }, { ServerName: ["Kim"] }, { command: ["Kim"] }]) expect(tool(more)?.text).toContain("Kim");
    expect(describeAcp({ toolCall: { kind: "other", title: "send", rawInput: { to: "Kim" } }, options })?.ask).toMatchObject({ title: "Use a tool", summary: "send", text: expect.stringContaining("Kim") });
  });
  it("is nothing to allow when part of it is missing, or it can only be allowed for good", () => {
    expect(describeAcp({ toolCall: { kind: "edit", title: "Edit file", rawInput: { fileName: "/w/a.txt" } }, options })).toBeUndefined();
    expect(describeAcp({ toolCall: { kind: "execute", rawInput: { command: "ls" } }, options: [{ optionId: "z", kind: "allow_always" }] })).toBeUndefined();
  });
});
