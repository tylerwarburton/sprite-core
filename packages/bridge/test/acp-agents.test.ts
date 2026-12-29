import { mkdtempSync, readFileSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { delimiter, join } from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { describeAcp } from "../src/adapters/acp-actions.js";
import { accountById } from "../src/accounts/index.js";
import { agyWontAsk, openCodeConfig } from "../src/adapters/acp-agents.js";
import { GeminiAdapter, KimiCodeAdapter, OpenCodeAdapter } from "../src/index.js";
import type { ActionAnswer, ActionRequest, AgentMode, AgentTurn } from "../src/index.js";
import { fakeCli } from "./fake-cli.js";

// Stands in for `opencode acp` 1.19.6 and `kimi acp` 2.9.1 and `agy acp` 1.6.2, with what the real ones sent on Dec 27 2026.
const FAKE = `#!/usr/bin/env node
const fs = require("node:fs");
const has = (f) => fs.existsSync(__dirname + "/" + f);
const out = (o) => process.stdout.write(JSON.stringify({ jsonrpc: "2.0", ...o }) + "\\n");
const log = (o) => fs.appendFileSync(__dirname + "/log.jsonl", JSON.stringify(o) + "\\n");
const kimi = __filename.includes("kimi"), agy = __filename.includes("agy");
if (process.argv[2] === "login") {
  if (has("signed-out")) console.error("Error: not signed in; run 'antigravity login' to sign in");
  process.exit(has("signed-out") ? 1 : 0);
}
log({ start: process.argv.slice(2), config: process.env.OPENCODE_CONFIG_CONTENT });
if (has("busy")) { log({ pid: process.pid }); process.on("SIGTERM", () => {}); setInterval(() => {}, 1000); }
let mode = kimi || agy ? "default" : "build", ask;
const options = () => has("no-modes") ? [] : [{ id: "mode", currentValue: mode }];
const once = [{ optionId: "yes", kind: "allow_once" }, { optionId: "always", kind: "allow_always" }, { optionId: "no", kind: "reject_once" }];
require("node:readline").createInterface({ input: process.stdin }).on("line", (l) => {
  const m = JSON.parse(l), p = m.params, ok = (result) => out({ id: m.id, result });
  log(m);
  const up = (update) => out({ method: "session/update", params: { sessionId: "s1", update } });
  const say = (text) => up({ sessionUpdate: "agent_message_chunk", content: { type: "text", text } });
  if (m.method === "initialize") return ok({ protocolVersion: 1 });
  if (m.method === "session/new") return has("signed-out") ? out({ id: m.id, error: { code: -32000, message: "Authentication required" } }) : ok({ sessionId: "s1", configOptions: options() });
  if (m.method === "session/set_config_option" && agy && p.value === "auto" && !has("sandbox")) return out({ id: m.id, error: { code: -32602, message: "Auto mode is not available: it needs the OS terminal sandbox" } });
  if (m.method === "session/set_config_option") { mode = p.value; return ok({ configOptions: options() }); }
  if (m.method === "session/prompt" && has("no-plan")) return out({ id: m.id, error: { code: -32000, message: "Authentication required: Your current subscription does not have access to Kimi Code right now. Upgrade your plan" } });
  if (m.method === "session/prompt" && has("no-model")) {
    const line = 'timestamp=2026-12-29T15:15:26.526Z level=ERROR run=d8 message="stream error" providerID=spark modelID=qwen3-coder:30b session.id=s1 small=false agent=build mode=primary error.error="AI_APICallError: Cannot connect to API: Unable to connect. Is the computer able to access the url?"';
    let n = 0;
    const t = setInterval(() => { console.error(line.replace("small=false", "small=true")); console.error(line); if (has("comes-back") && ++n === 3) { clearInterval(t); say("Back."); ok({ stopReason: "end_turn" }); } }, 5);
    ask = () => { clearInterval(t); ok({ stopReason: "cancelled" }); };
    return;
  }
  if (m.method === "session/cancel" && typeof ask === "function") return ask();
  if (m.method === "session/prompt") {
    if (!p.prompt[0].text.endsWith("do it") || /full|^auto$/.test(mode)) { say("Done."); return ok({ stopReason: "end_turn" }); }
    ask = m.id;
    const args = { path: "/w/a.txt", content: "one\\ntwo" };
    if (kimi) up({ sessionUpdate: "tool_call", toolCallId: "t1", title: "Write", kind: "edit", status: "pending", content: [{ type: "content", content: { type: "text", text: JSON.stringify(args).slice(0, has("half") ? 20 : 999) } }] });
    const agyCall = has("tool")
      ? { title: "MCP Tool kb_get", kind: "execute", rawInput: { ServerName: "kb", ToolName: "kb_get", Arguments: { id: "kim" } } }
      : has("command")
      ? { title: "touch a.txt", kind: "execute", rawInput: { CommandLine: "touch a.txt", WaitMsBeforeAsync: 5000, toolSummary: "Make a file", IsDaemon: true } }
      : { title: "File a.txt", kind: "edit", rawInput: { Path: "/w/a.txt", Content: "one\\ntwo" }, content: [{ type: "diff", path: "/w/a.txt", newText: "one\\ntwo" }] };
    const toolCall = agy ? { toolCallId: "t1", status: "pending", ...agyCall } : kimi
      ? { toolCallId: "t1", title: "Write", content: [{ type: "content", content: { type: "text", text: "Requesting approval to Writing /w/a.txt" } }] }
      : { toolCallId: "t1", title: "/w/a.txt", kind: "edit", rawInput: { filepath: "/w/a.txt", diff: "+one" } };
    return out({ id: 900, method: "session/request_permission", params: { sessionId: "s1", options: once, toolCall } });
  }
  if (m.id === 900) { const yes = m.result.outcome.optionId === "yes"; if (kimi || yes) say(yes ? "Written." : "Fine, I won't."); out({ id: ask, result: { stopReason: "end_turn" } }); }
}).on("close", () => has("busy") || process.exit(0));
`;

const quiet = () => {};
const open: { close(): void }[] = [];
afterEach(() => {
  vi.unstubAllEnvs();
  for (const a of open.splice(0)) a.close();
});

function setup(which: "opencode" | "kimi" | "agy", o: { mode?: AgentMode; answer?: ActionAnswer; files?: string[] } = {}) {
  const dir = mkdtempSync(join(tmpdir(), "acp-agents-"));
  for (const f of o.files ?? []) writeFileSync(join(dir, f), "");
  const bin = fakeCli(dir, which, FAKE);
  const a = which === "agy" ? new GeminiAdapter({ bin, cwd: dir, settings: join(dir, "settings.json") }) : new (which === "kimi" ? KimiCodeAdapter : OpenCodeAdapter)({ bin, cwd: dir });
  const asked: ActionRequest[] = [];
  const refused: AgentMode[] = [];
  const whys: (string | undefined)[] = [];
  const s = { mode: o.mode ?? ("ask" as AgentMode) };
  a.askFirst = async (r) => (asked.push(r), o.answer ?? "allowed");
  a.mode = () => s.mode;
  a.onModeRefused = (m, why) => (refused.push(m), whys.push(why));
  open.push(a);
  const send = (text: string, t: Partial<AgentTurn> = {}) => a.send({ text, thread: "a", history: [], system: "SYS", ...t }, quiet);
  const log = (): any[] => readFileSync(join(dir, "log.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l));
  const calls = (method: string) => log().filter((l) => l.method === method).map((l) => l.params);
  return { a, dir, bin, s, asked, refused, whys, send, log, calls, modes: () => calls("session/set_config_option").map((p) => p.value) };
}

describe("OpenCode", () => {
  it("stops one that is too busy to notice that it should", async () => {
    const t = setup("opencode", { files: ["busy"] });
    await t.send("hi");
    const pid = t.log().find((l) => l.pid).pid as number;
    const alive = () => { try { return process.kill(pid, 0); } catch { return false; } };
    t.a.close();
    await new Promise((r) => setTimeout(r, 300));
    if (process.platform !== "win32") expect(alive()).toBe(true); // Windows has no polite way
    await vi.waitFor(() => expect(alive()).toBe(false), 6000);
  }, 10_000);

  it("says so when nothing answers where its model should be, instead of waiting with it", async () => {
    const t = setup("opencode", { files: ["no-model"] });
    await expect(t.send("hi")).rejects.toThrow("OpenCode can't reach its AI model qwen3-coder:30b (spark).");
    expect(await setup("opencode", { files: ["no-model", "comes-back"] }).send("hi")).toBe("Back.");
  });

  it("works as an agent of its own that asks, whatever the person's settings allow", async () => {
    const t = setup("opencode");
    await t.send("do it");
    expect(t.modes()).toEqual(["opencoms"]);
    expect(t.asked).toEqual([{ title: "Change a file", summary: "/w/a.txt", text: "/w/a.txt\n\n+one" }]);
    const c = JSON.parse(t.log()[0].config);
    expect(c.default_agent).toBe("opencoms");
    expect(c.agent.opencoms.permission).toMatchObject({ "*": "ask", task: "deny", read: { "*.env": "ask" } });
  });

  it("answers nothing at all when it can't be set to ask", async () => {
    const t = setup("opencode", { files: ["no-modes"] });
    await expect(t.send("do it")).rejects.toThrow("it can't be set to ask first");
    expect(t.calls("session/prompt")).toEqual([]);
  });

  it("has no safety check of its own, so there is no Auto to choose", async () => {
    const t = setup("opencode", { mode: "full" });
    expect(t.a.offers()).toEqual(["ask", "full"]);
    expect(await t.send("do it")).toBe("Done.");
    t.s.mode = "auto";
    await t.send("do it");
    expect(t.modes()).toEqual(["opencoms-full", "opencoms"]);
    expect(t.refused).toEqual(["auto"]);
    expect(t.asked).toHaveLength(1);
  });

  it("keeps what the person set for it in the same variable", () => {
    const c = JSON.parse(openCodeConfig('{ model: "a/b", agent: { mine: { mode: "primary" }, opencoms: { permission: "allow" } } }'));
    expect(c.model).toBe("a/b");
    expect(Object.keys(c.agent)).toEqual(["mine", "opencoms", "opencoms-full"]);
    expect(c.agent.opencoms.permission["*"]).toBe("ask");
    expect(JSON.parse(openCodeConfig("{ broken")).default_agent).toBe("opencoms");
  });
});

describe("Kimi Code", () => {
  it("shows all of a change, which its question leaves out", async () => {
    const t = setup("kimi");
    expect(await t.send("do it")).toBe("Written.");
    expect(t.asked).toEqual([{ title: "Change a file", summary: "/w/a.txt", text: "/w/a.txt\n\ncontent:\none\ntwo" }]);
  });

  it("says no by itself when it never said what it would change", async () => {
    const t = setup("kimi", { files: ["half"] });
    await t.send("do it");
    expect(t.asked).toEqual([]);
    expect(t.log().find((l) => l.id === 900 && l.result).result.outcome.optionId).toBe("no");
  });

  it("answers a no in its own words", async () => {
    expect(await setup("kimi", { answer: "denied" }).send("do it")).toBe("Fine, I won't.");
  });

  it("goes by its own names for the modes", async () => {
    const t = setup("kimi", { mode: "auto" });
    await t.send("hi");
    t.s.mode = "full";
    await t.send("hi");
    t.s.mode = "ask";
    await t.send("hi");
    expect(t.modes()).toEqual(["yolo", "auto", "default"]);
  });

  it("is told who it writes for once, and again when that changes", async () => {
    const t = setup("kimi");
    await t.send("one", { history: [{ role: "user", content: "before" }] });
    await t.send("two");
    await t.send("three", { system: "WATCH" });
    const texts = t.calls("session/prompt").map((p) => p.prompt[0].text);
    expect(texts[0]).toMatch(/^Instructions from the OpenComs app[^]*SYS\n\nConversation so far:\nUser: before\n\nUser: one$/);
    expect(texts[1]).toBe("two");
    expect(texts[2]).toMatch(/WATCH\n\nUser: three$/);
  });

  it("says how to sign in, and tries again with the next message", async () => {
    const t = setup("kimi", { files: ["signed-out"] });
    for (let i = 0; i < 2; i++) await expect(t.send("hi")).rejects.toThrow("Kimi Code is not signed in. On the computer, run: kimi login");
    expect(t.calls("session/new")).toHaveLength(2);
  });

  it("doesn't take a refused plan for a missing sign-in", async () => {
    await expect(setup("kimi", { files: ["no-plan"] }).send("hi")).rejects.toThrow("Kimi Code failed: Your current subscription does not have access to Kimi Code right now. Upgrade your plan");
  });
});

describe("Gemini", () => {
  it("shows the whole change, and the whole command", async () => {
    const t = setup("agy");
    expect(await t.send("do it")).toBe("Written.");
    expect(t.modes()).toEqual([]); // it starts in the one that asks
    expect(t.asked).toEqual([{ title: "Change a file", summary: "/w/a.txt", text: "/w/a.txt\n\nContent:\none\ntwo" }]);
    writeFileSync(join(t.dir, "command"), "");
    await t.send("do it");
    expect(t.asked[1]).toEqual({ title: "Run a command", summary: "Make a file", text: 'touch a.txt\n\n{\n  "IsDaemon": true\n}' });
  });

  it("asks before it uses a connected tool, and shows which one and with what", async () => {
    const t = setup("agy", { files: ["tool"] });
    expect(await t.send("do it")).toBe("Written.");
    expect(t.asked).toEqual([{ title: "Use a tool", summary: "kb_get (kb)", text: 'kb_get (kb)\n\n{\n  "Arguments": {\n    "id": "kim"\n  }\n}' }]);
  });

  it("says that it left it when Google's tool stops at a no without a word", async () => {
    expect(await setup("agy", { answer: "denied" }).send("do it")).toBe("Okay, I left that.");
  });

  it("offers Google's own Auto, and asks where that isn't available", async () => {
    const t = setup("agy", { mode: "auto" });
    expect(t.a.offers()).toEqual(["ask", "auto"]);
    await t.send("do it");
    expect(t.refused).toEqual(["auto"]);
    expect(t.whys[0]).toContain("needs the OS terminal sandbox");
    expect(t.asked).toHaveLength(1);
    const boxed = setup("agy", { mode: "auto", files: ["sandbox"] });
    expect(await boxed.send("do it")).toBe("Done.");
    expect(boxed.asked).toEqual([]);
  });

  it("doesn't start when the person's own settings would let it act without asking", async () => {
    const t = setup("agy");
    const set = (s: string) => writeFileSync(join(t.dir, "settings.json"), s);
    set('\uFEFF{ "toolPermission": "always-proceed" }');
    await expect(t.send("do it")).rejects.toThrow("set Tool Permission to request-review");
    expect(() => t.log()).toThrow(); // never ran
    for (const fine of ['{ "toolPermission": "strict" }', "{ broken", "null"]) {
      set(fine);
      expect(agyWontAsk(join(t.dir, "settings.json"))).toBeUndefined();
    }
  });

  it("knows whether someone is signed in, and never takes that for a plan that works", async () => {
    const t = setup("agy");
    if (process.platform !== "win32") symlinkSync(t.bin, join(t.dir, "agy"));
    vi.stubEnv("PATH", t.dir + delimiter + process.env.PATH);
    expect(await accountById("gemini")!.status()).toMatchObject({ linked: false, signedIn: true, unchecked: true });
    writeFileSync(join(t.dir, "signed-out"), "");
    expect(await accountById("gemini")!.status()).toMatchObject({ linked: false, signedOut: true });
    await expect(t.send("hi")).rejects.toThrow("Gemini is not signed in. On the computer, run: agy login");
  });
});

it("a tool nobody described is refused", () => {
  const options = [{ optionId: "y", kind: "allow_once" }];
  expect(describeAcp({ toolCall: { toolCallId: "x", title: "send_mail" }, options })).toBeUndefined();
  expect(describeAcp({ toolCall: { toolCallId: "x", title: "send_mail" }, options }, { kind: "other", rawInput: { to: "a@b.c" } })?.ask.text).toContain("a@b.c");
});
