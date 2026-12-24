import { chmodSync, existsSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { CodexAdapter } from "../src/index.js";
import type { AgentTurn } from "../src/index.js";

// Stands in for the real `codex` binary: `app-server` over JSON lines, and `exec --json`.
const FAKE = `#!/usr/bin/env node
const fs = require("node:fs");
const log = (o) => fs.appendFileSync(__dirname + "/log.jsonl", JSON.stringify(o) + "\\n");
const out = (o) => process.stdout.write(JSON.stringify(o) + "\\n");
log({ start: process.argv[2], args: process.argv.slice(3) });
if (process.argv[2] === "exec") {
  out({ type: "thread.started", thread_id: "x-1" });
  out({ type: "item.completed", item: { type: "agent_message", text: "From exec." } });
  process.exit(0);
}
if (fs.existsSync(__dirname + "/no-server")) { process.stderr.write("unrecognized subcommand"); process.exit(2); }
let threads = 0, turns = 0, asked;
require("node:readline").createInterface({ input: process.stdin }).on("line", (l) => {
  const m = JSON.parse(l);
  log(m);
  if (m.method === "initialized") return;
  const ok = (result) => out({ id: m.id, result });
  const p = m.params;
  if (m.method === "initialize") return ok({});
  if (m.method === "thread/start") return ok({ thread: { id: "t" + process.pid + "-" + ++threads } });
  if (m.method === "thread/resume") return p.threadId === "gone" ? out({ id: m.id, error: { code: -32600, message: "no rollout found" } }) : ok({ thread: { id: p.threadId } });
  if (m.method === "thread/inject_items") return ok({});
  if (m.method === "config/read") return ok({ config: { model: null, model_reasoning_effort: fs.existsSync(__dirname + "/xhigh") ? "xhigh" : null } });
  if (m.method === "model/list") return ok({ data: [{ model: "other", defaultReasoningEffort: "low" }, { model: "main", isDefault: true, defaultReasoningEffort: "medium" }] });
  if (m.method === "thread/unsubscribe") return ok({ status: "unsubscribed" });
  const threadId = p?.threadId ?? asked?.threadId, turnId = p?.turnId ?? (m.method ? "u" + ++turns : asked?.turnId);
  const ev = (method, x) => out({ method, params: { threadId, turnId, ...x } });
  const say = (text, phase) => { ev("item/started", { item: { type: "agentMessage" } }); for (const w of text.split(/(?<= )/)) ev("item/agentMessage/delta", { delta: w }); ev("item/completed", { item: { type: "agentMessage", text, phase } }); };
  const end = (status = "completed", error = null) => ev("turn/completed", { turn: { id: turnId, status, error } });
  if (m.method === "turn/interrupt") return ok({}), setTimeout(() => end("interrupted"), 50);
  if (!m.method) return say("Told: " + JSON.stringify(m.result), "final_answer"), end();
  if (m.method !== "turn/start") return;
  const said = p.input[0].text;
  ok({ turn: { id: turnId } });
  ev("turn/started", { turn: { id: turnId } });
  if (said === "crash") { process.stderr.write("boom"); process.exit(2); }
  if (said === "hang") return;
  if (said === "login") return ev("error", { error: { message: "401 Unauthorized" }, willRetry: false }), end("failed", { message: "401 Unauthorized" });
  if (said === "build it") { ev("item/started", { item: { type: "agentMessage" } }); for (const d of ["<<", "<wo", "rk>>>"]) ev("item/agentMessage/delta", { delta: d }); ev("item/completed", { item: { type: "agentMessage", text: "<<<work>>>", phase: "final_answer" } }); return end(); }
  if (said === "feel") return say("<<<happy>>>Hi.", "final_answer"), end();
  if (said === "ask") { asked = { threadId, turnId }; return out({ id: 900, method: "item/commandExecution/requestApproval", params: { threadId, turnId } }); }
  if (said === "work") {
    say("Let me look.", "commentary");
    for (const type of ["commandExecution", "webSearch"]) { ev("item/started", { item: { type } }); ev("item/completed", { item: { type } }); }
  }
  say("Answer " + turnId + ".", "final_answer");
  end();
  if (said === "more later") { const turnId2 = "u" + ++turns; out({ method: "item/completed", params: { threadId, turnId: turnId2, item: { type: "agentMessage", text: "Done now.", phase: "final_answer" } } }); }
}).on("close", () => process.exit(0));
`;

const turn = (t: Partial<AgentTurn> = {}): AgentTurn => ({ text: "hi", thread: "a", history: [], system: "SYS", ...t });
const open: CodexAdapter[] = [];
const quiet = () => {};

function setup(o: { effort?: string; timeoutMs?: number } = {}) {
  const dir = mkdtempSync(join(tmpdir(), "codex-"));
  const bin = join(dir, "codex.cjs");
  writeFileSync(bin, FAKE);
  chmodSync(bin, 0o755);
  const a = new CodexAdapter({ bin, cwd: dir, ...o });
  open.push(a);
  const log = (): any[] => (existsSync(join(dir, "log.jsonl")) ? readFileSync(join(dir, "log.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l)) : []);
  const calls = (method: string) => log().filter((l) => l.method === method).map((l) => l.params);
  return { a, dir, log, calls, starts: () => log().filter((l) => l.start).map((l) => l.start) };
}

afterEach(() => {
  for (const a of open.splice(0)) a.close();
});

describe.skipIf(process.platform === "win32")("Codex, kept open", () => {
  it("streams, and answers the next message from the same process and Codex thread", async () => {
    const { a, starts, calls, dir } = setup();
    const heard: string[] = [];
    expect(await a.send(turn({ onText: (d) => heard.push(d) }), quiet)).toBe("Answer u1.");
    expect(heard).toEqual(["Answer ", "u1."]);
    expect(await a.send(turn({ text: "next" }), quiet)).toBe("Answer u2.");
    expect(starts()).toEqual(["app-server"]);
    expect(calls("thread/start")).toHaveLength(1);
    // The person's own Codex settings decide what it may do.
    expect(calls("thread/start")[0]).toEqual({ cwd: dir, approvalPolicy: "never", developerInstructions: expect.stringMatching(/^SYS\n\nAnswer right away/) });
    expect(calls("turn/start").map((p) => [p.input[0].text, p.effort])).toEqual([["hi", "low"], ["next", "low"]]);
  });

  it("starts ahead of time, and the first message uses that thread", async () => {
    const { a, calls } = setup();
    a.warm("SYS");
    await vi.waitFor(() => expect(calls("thread/start")).toHaveLength(1));
    await a.send(turn(), quiet);
    expect(calls("thread/start")).toHaveLength(1);
    await a.send(turn({ thread: "b" }), quiet);
    expect(calls("thread/start")).toHaveLength(2);
  });

  it("after a restart it opens the last conversation again, and passes on new instructions once", async () => {
    const { a, calls } = setup();
    a.sessions.set("a", "old-1");
    a.warm("NEW");
    await vi.waitFor(() => expect(calls("thread/resume")).toHaveLength(1));
    await a.send(turn({ system: "NEW" }), quiet);
    await a.send(turn({ system: "NEW", text: "next" }), quiet);
    expect(calls("thread/resume").map((p) => p.threadId)).toEqual(["old-1"]);
    expect(calls("thread/start")).toEqual([]);
    expect(calls("thread/inject_items")).toEqual([{ threadId: "old-1", items: [{ type: "message", role: "developer", content: [{ type: "input_text", text: expect.stringContaining("replace the earlier ones:\nNEW") }] }] }]);
    expect(calls("turn/start").map((p) => p.input[0].text)).toEqual(["hi", "next"]);
  });

  it("says what it is doing, and stops saying so when that is over", async () => {
    const { a } = setup();
    const states: unknown[] = [];
    let heard = "";
    expect(await a.send(turn({ text: "work", onText: (d) => (heard += d) }), (s) => states.push(s.note ?? s.state))).toBe("Answer u1.");
    expect(states).toEqual(["thinking", "running a command", "thinking", "searching the web", "thinking"]);
    expect(heard).toBe("Let me look.\nAnswer u1.");
  });

  it("does real work with the person's own thinking setting, and quick questions with little", async () => {
    const { a, dir, calls } = setup();
    writeFileSync(join(dir, "xhigh"), "");
    let heard = "";
    const onText = (d: string) => (heard += d);
    expect(await a.send(turn({ text: "build it", onText }), quiet)).toBe("Answer u2.");
    expect(heard).toBe("Answer u2.");
    await a.send(turn({ text: "next" }), quiet);
    expect(calls("turn/start").map((p) => [p.input[0].text, p.effort])).toEqual([["build it", "low"], [expect.stringMatching(/^Go ahead/), "xhigh"], ["next", "low"]]);
    expect(calls("thread/start")[0].developerInstructions).toContain("<<<work>>>");
  });

  it("without a setting of their own, real work gets the model's normal thinking", async () => {
    const { a, calls } = setup();
    await a.send(turn({ text: "build it" }), quiet);
    expect(calls("turn/start").map((p) => p.effort)).toEqual(["low", "medium"]);
  });

  it("still sends a reply that opens with a feeling", async () => {
    const { a } = setup();
    let heard = "";
    expect(await a.send(turn({ text: "feel", onText: (d) => (heard += d) }), quiet)).toBe("<<<happy>>>Hi.");
    expect(heard).toBe("<<<happy>>>Hi.");
  });

  it("thinks as long as the config says", async () => {
    const high = setup({ effort: "high" });
    await high.a.send(turn(), quiet);
    expect(high.calls("turn/start")[0].effort).toBe("high");
    const own = setup({ effort: "config" });
    await own.a.send(turn(), quiet);
    expect(own.calls("turn/start")[0]).not.toHaveProperty("effort");
    expect(own.calls("thread/start")[0].developerInstructions).not.toContain("<<<work>>>");
  });

  it("uses codex exec when app-server doesn't start", async () => {
    const { a, dir, starts, log } = setup();
    writeFileSync(join(dir, "no-server"), "");
    expect(await a.send(turn(), quiet)).toBe("From exec.");
    expect(await a.send(turn({ text: "next" }), quiet)).toBe("From exec.");
    expect(starts()).toEqual(["app-server", "exec", "exec"]);
    expect(log().at(-1).args.slice(-4)).toEqual(["resume", "x-1", "--", "next"]);
    expect(log().at(-1).args.join()).not.toContain("model_reasoning_effort");
  });

  it("gives the reason when it fails, and starts again so a new sign-in counts", async () => {
    const { a, starts, calls } = setup();
    await expect(a.send(turn({ text: "login" }), quiet)).rejects.toThrow("Codex failed: 401 Unauthorized");
    expect(await a.send(turn(), quiet)).toBe("Answer u1.");
    expect(starts()).toEqual(["app-server", "app-server"]);
    expect(calls("thread/resume")).toHaveLength(1);
  });

  it("a crash is reported, not repeated, and the next message works", async () => {
    const { a, calls } = setup();
    await expect(a.send(turn({ text: "crash" }), quiet)).rejects.toThrow("boom");
    expect(await a.send(turn(), quiet)).toBe("Answer u1.");
    expect(calls("turn/start").map((p) => p.input[0].text)).toEqual(["crash", "hi"]);
  });

  it("can be stopped, by the person or by the time limit", async () => {
    const { a, calls } = setup({ timeoutMs: 400 });
    const stop = new AbortController();
    const one = a.send(turn({ text: "hang", signal: stop.signal }), quiet);
    one.catch(quiet);
    await vi.waitFor(() => expect(calls("turn/start")).toHaveLength(1));
    stop.abort();
    await expect(one).rejects.toThrow("cancelled");
    await expect(a.send(turn({ text: "hang" }), quiet)).rejects.toThrow("Codex took longer than");
    expect(calls("turn/interrupt").map((p) => p.turnId)).toEqual(["u1", "u2"]);
    expect(await a.send(turn(), quiet)).toBe("Answer u3.");
  });

  it("answers no when Codex asks for permission", async () => {
    const { a } = setup();
    expect(await a.send(turn({ text: "ask" }), quiet)).toBe('Told: {"decision":"decline"}');
  });

  it("passes on what it says later by itself", async () => {
    const { a } = setup();
    const later: unknown[] = [];
    a.onMessage = (m) => later.push(m);
    await a.send(turn({ text: "more later" }), quiet);
    await vi.waitFor(() => expect(later).toEqual([{ thread: "a", text: "Done now." }]));
  });

  it("keeps only the latest few conversations open", async () => {
    const { a, calls } = setup();
    for (const thread of ["a", "b", "c", "a", "d"]) await a.send(turn({ thread }), quiet);
    await vi.waitFor(() => expect(calls("thread/unsubscribe").map((p) => p.threadId)).toEqual([a.sessions.get("b")]));
    await a.send(turn({ thread: "b" }), quiet);
    expect(calls("thread/resume").map((p) => p.threadId)).toEqual([a.sessions.get("b")]);
  });
});
