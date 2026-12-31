import { existsSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { describeCodex } from "../src/adapters/codex-actions.js";
import { CodexAdapter } from "../src/index.js";
import { fakeCli } from "./fake-cli.js";
import type { ActionAnswer, ActionRequest, AgentMode, AgentTurn, Choice } from "../src/index.js";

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
const asksForApps = process.argv.some((a) => a.includes("apps._default"));
if (asksForApps && fs.existsSync(__dirname + "/no-writes")) { process.stderr.write("Error: unknown variant \`writes\`\\nin \`apps._default.default_tools_approval_mode\`"); process.exit(1); }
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
  if (m.method === "thread/resume" && fs.existsSync(__dirname + "/slow-resume")) return setTimeout(() => ok({ thread: { id: p.threadId } }), 300);
  if (m.method === "thread/resume") return p.threadId === "gone" ? out({ id: m.id, error: { code: -32600, message: "no rollout found" } }) : ok({ thread: { id: p.threadId } });
  if (m.method === "thread/inject_items") return ok({});
  if (m.method === "config/read") return ok({ config: { model: null, model_reasoning_effort: fs.existsSync(__dirname + "/xhigh") ? "xhigh" : null, ...(asksForApps && !fs.existsSync(__dirname + "/ignores") ? { apps: { _default: { default_tools_approval_mode: "writes", approvals_reviewer: "user" } } } : {}), ...(fs.existsSync(__dirname + "/config.json") ? JSON.parse(fs.readFileSync(__dirname + "/config.json", "utf8")) : {}) } });
  const rules = fs.existsSync(__dirname + "/rules.json") ? JSON.parse(fs.readFileSync(__dirname + "/rules.json", "utf8")) : null;
  if (m.method === "configRequirements/read") return fs.existsSync(__dirname + "/no-rules") ? out({ id: m.id, error: { code: -32600, message: "unknown variant" } }) : ok({ requirements: rules });
  if (m.method === "turn/start" && rules && p.approvalPolicy && !rules.allowedApprovalPolicies.includes(p.approvalPolicy)) return out({ id: m.id, error: { code: -32600, message: "invalid value for \`approval_policy\`: not in the allowed set" } });
  if (m.method === "model/list") return ok({ data: [{ model: "other", defaultReasoningEffort: "low" }, { model: "main", displayName: "Main", isDefault: true, defaultReasoningEffort: "medium" }, { model: "secret", hidden: true }, ...["gpt-6.1-sol", "gpt-6.2-sol"].map((model) => ({ model, defaultReasoningEffort: "medium", supportedReasoningEfforts: ["low", "medium", "high", "persistent"].map((reasoningEffort) => ({ reasoningEffort })) }))] });
  if (m.method === "thread/unsubscribe") return ok({ status: "unsubscribed" });
  const threadId = p?.threadId ?? asked?.threadId, turnId = p?.turnId ?? (m.method ? "u" + ++turns : asked?.turnId);
  const ev = (method, x) => out({ method, params: { threadId, turnId, ...x } });
  const say = (text, phase) => { ev("item/started", { item: { type: "agentMessage", phase } }); for (const w of text.split(/(?<= )/)) ev("item/agentMessage/delta", { delta: w }); ev("item/completed", { item: { type: "agentMessage", text, phase } }); };
  const end = (status = "completed", error = null) => ev("turn/completed", { turn: { id: turnId, status, error } });
  if (m.method === "thread/compact/start") {
    ok({});
    ev("turn/started", { turn: { id: turnId } });
    if (fs.existsSync(__dirname + "/slow")) return;
    ev("item/completed", { item: { type: "contextCompaction", id: "k1" } });
    return end();
  }
  if (m.method === "turn/interrupt") return ok({}), setTimeout(() => end("interrupted"), 50);
  if (!m.method) return say("Told: " + JSON.stringify(m.result), "final_answer"), end();
  if (m.method !== "turn/start") return;
  if (p.approvalsReviewer === "auto_review" && fs.existsSync(__dirname + "/old")) return out({ id: m.id, error: { code: -32600, message: "unknown variant \`auto_review\`" } });
  const said = p.input[0].text;
  if (said === "slow to start") return setTimeout(() => process.stdout.write([{ id: m.id, result: { turn: { id: turnId } } }, { method: "turn/started", params: { threadId, turnId, turn: { id: turnId } } }].map((x) => JSON.stringify(x) + "\\n").join("")), 200);
  ok({ turn: { id: turnId } });
  ev("turn/started", { turn: { id: turnId } });
  if (said.startsWith("big")) ev("thread/tokenUsage/updated", { tokenUsage: { last: { totalTokens: 195000 }, total: { totalTokens: 900000 } } });
  if (said.startsWith("Go ahead")) say("Halfway there.", "commentary");
  if (said === "crash") { process.stderr.write("boom"); process.exit(2); }
  if (said === "hang") return;
  if (said === "login") return ev("error", { error: { message: "401 Unauthorized" }, willRetry: false }), end("failed", { message: "401 Unauthorized" });
  if (said === "build it") { ev("item/started", { item: { type: "agentMessage" } }); for (const d of ["<<", "<wo", "rk>>> I'll", " build it."]) ev("item/agentMessage/delta", { delta: d }); ev("item/completed", { item: { type: "agentMessage", text: "<<<work>>> I'll build it.", phase: "final_answer" } }); return end(); }
  if (said === "feel") return say("<<<happy>>>Hi.", "final_answer"), end();
  if (said === "change") {
    asked = { threadId, turnId };
    ev("item/started", { item: { type: "fileChange", id: "f1", changes: [{ path: "/a.txt", kind: { type: "add" }, diff: "hello" }, { path: "/b.txt", kind: { type: "delete" }, diff: "bye" }] } });
    return out({ id: 901, method: "item/fileChange/requestApproval", params: { threadId, turnId, itemId: "f1", reason: null } });
  }
  if (said === "run it") { asked = { threadId, turnId }; return out({ id: 902, method: "item/commandExecution/requestApproval", params: { kind: "command", threadId, turnId, itemId: "c1", command: "rm -r old", cwd: "/w", reason: "Clean up?" } }); }
  if (said.startsWith("use ")) { asked = { threadId, turnId }; const app = said === "use app"; return out({ id: 905, method: "mcpServer/elicitation/request", params: { threadId, turnId, serverName: app ? "codex_apps" : "local", mode: "form", message: "Allow it?", requestedSchema: { type: "object", properties: {} }, _meta: { codex_approval_kind: "mcp_tool_call", tool_params: { to: "sam" }, ...(app ? { connector_id: "c1", connector_name: "Gmail" } : {}) } } }); }
  if (said === "which one") { asked = { threadId, turnId }; return out({ id: 904, method: "item/tool/requestUserInput", params: { threadId, turnId, itemId: "i1", questions: [{ id: "q1", header: "Color", question: "Which?" }] } }); }
  if (said === "never mind") { out({ id: 903, method: "item/commandExecution/requestApproval", params: { threadId, turnId, itemId: "c2", command: "ls" } }); return setTimeout(() => { ev("serverRequest/resolved", { requestId: 903 }); say("Went on.", "final_answer"); end(); }, 50); }
  if (said === "ask") { asked = { threadId, turnId }; return out({ id: 900, method: "item/commandExecution/requestApproval", params: { threadId, turnId } }); }
  if (said === "plan") ev("turn/plan/updated", { plan: [{ step: "One", status: "completed" }, { step: "Two", status: "inProgress" }, { step: "Three", status: "pending" }] });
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

function setup(o: { effort?: string; timeoutMs?: number; restMs?: number } = {}) {
  const dir = mkdtempSync(join(tmpdir(), "codex-"));
  const bin = fakeCli(dir, "codex", FAKE);
  const a = new CodexAdapter({ bin, cwd: dir, ...o });
  open.push(a);
  const log = (): any[] => (existsSync(join(dir, "log.jsonl")) ? readFileSync(join(dir, "log.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l)) : []);
  const calls = (method: string) => log().filter((l) => l.method === method).map((l) => l.params);
  return { a, dir, log, calls, starts: () => log().filter((l) => l.start).map((l) => l.start) };
}

afterEach(() => {
  for (const a of open.splice(0)) a.close();
});

it("gives Codex pictures to look at, and tells it where other files are", async () => {
  const { a, dir, calls, log } = setup();
  const file = (name: string, mime: string) => ({ kind: mime.startsWith("image/") ? "image" : "file", name, mime, size: 3, path: join(dir, name) });
  const files = [file("shot.png", "image/png"), file("list.pdf", "application/pdf")];
  expect(a.takes).toEqual(["image", "file"]);
  await a.send(turn({ text: "fix this", files }), quiet);
  await a.send(turn({ text: "", files: files.slice(0, 1) }), quiet);
  const [first, second] = calls("turn/start").map((p) => p.input);
  expect(first[0].text).toBe(`fix this\n\nThe user attached:\n- list.pdf: ${files[1]!.path}`);
  expect(first.slice(1)).toEqual([{ type: "localImage", path: files[0]!.path }]);
  expect(second).toEqual([{ type: "text", text: "See what I sent.", text_elements: [] }, { type: "localImage", path: files[0]!.path }]);

  // Real work goes on in the same conversation, which has the picture already.
  await a.send(turn({ text: "build it", thread: "b", files: files.slice(0, 1) }), quiet);
  expect(calls("turn/start").slice(2).map((p) => p.input.length)).toEqual([2, 1]);

  a.close();
  writeFileSync(join(dir, "no-server"), "");
  await a.send(turn({ text: "fix this", files }), quiet);
  expect(log().at(-1).args.slice(-3)).toEqual([`--image=${files[0]!.path}`, "--", first[0].text]);
  const comma = file("a,b.png", "image/png");
  await a.send(turn({ text: "fix this", files: [comma] }), quiet);
  expect(log().at(-1).args.slice(-2)).toEqual(["--", `fix this\n\nThe user attached:\n- a,b.png: ${comma.path}`]);
});

it("starts Codex again with the tools for the phone and watch once they're switched on, and goes on with the conversation", async () => {
  const { a, calls, log } = setup();
  await a.send(turn(), quiet);
  a.hands = () => ({ url: "http://127.0.0.1:1/mcp", key: "secret-key" });
  await a.send(turn({ text: "next" }), quiet);
  await a.send(turn({ text: "again" }), quiet);
  const [before, after, ...more] = log().filter((l) => l.start).map((l) => l.args.join(" "));
  expect(more).toEqual([]);
  expect(before).not.toContain("phone_and_watch");
  expect(after).toContain('mcp_servers.phone_and_watch.url="http://127.0.0.1:1/mcp"');
  expect(after).not.toContain("secret-key");
  expect(calls("thread/start")).toHaveLength(1);
  expect(calls("thread/resume")).toHaveLength(1);
});

describe("Codex, with a model and thinking chosen on the phone", () => {
  const told = (p: any) => [p.input[0].text.slice(0, 8), p.model, p.effort];
  it("lists its models, and says which it uses now", async () => {
    const { a, dir } = setup();
    const sol = (id: string) => ({ id, name: id, efforts: ["low", "medium", "high"] });
    const list = [{ id: "other", name: "other" }, { id: "main", name: "Main" }, sol("gpt-6.1-sol"), { ...sol("gpt-6.2-sol"), recommended: true }];
    expect(await a.models()).toEqual(list.map((m) => (m.id === "main" ? { ...m, isDefault: true } : m)));
    writeFileSync(join(dir, "config.json"), JSON.stringify({ model: "other" }));
    expect((await a.models()).filter((m) => m.isDefault).map((m) => m.id)).toEqual(["other"]);
  });

  it("thinks as long as chosen for real work, and names the person's own settings once the choice is gone", async () => {
    const { a, calls, dir } = setup();
    writeFileSync(join(dir, "xhigh"), "");
    let c: Choice = { model: "gpt-6.2-sol", effort: "high" };
    a.choice = () => c;
    await a.send(turn({ text: "build it" }), quiet);
    c = { model: "gpt-6.2-sol" };
    await a.send(turn({ text: "build it" }), quiet); // its own level is one this model doesn't have
    c = {};
    await a.send(turn({ text: "build it" }), quiet);
    await a.send(turn(), quiet);
    expect(calls("turn/start").map(told)).toEqual([
      ["build it", "gpt-6.2-sol", "low"], ["Go ahead", "gpt-6.2-sol", "high"],
      ["build it", "gpt-6.2-sol", "low"], ["Go ahead", "gpt-6.2-sol", "high"],
      ["build it", "main", "low"], ["Go ahead", undefined, "xhigh"],
      ["hi", undefined, "low"],
    ]);
  });

  it("does everything in one go when little thinking is chosen, and says so to a running conversation", async () => {
    const { a, calls } = setup();
    let c: Choice = {};
    a.choice = () => c;
    await a.send(turn(), quiet);
    c = { effort: "low" };
    await a.send(turn({ text: "next" }), quiet);
    await a.send(turn({ text: "again" }), quiet);
    expect(calls("thread/start")[0].developerInstructions).toContain("<<<work>>>");
    expect(calls("thread/inject_items").map((p) => p.items[0].content[0].text)).toEqual([expect.not.stringContaining("<<<work>>>")]);
    expect(calls("turn/start").map(told)).toEqual([["hi", undefined, "low"], ["next", undefined, "low"], ["again", undefined, "low"]]);
  });

  it("goes before the computer's config, which counts again afterwards", async () => {
    const { a, calls } = setup({ effort: "config" });
    let c: Choice = { effort: "low" };
    a.choice = () => c;
    await a.send(turn(), quiet);
    c = {};
    await a.send(turn(), quiet);
    await a.send(turn(), quiet);
    expect(calls("turn/start").map((p) => p.effort)).toEqual(["low", "medium", undefined]);
  });

  it("starts the waiting conversation again when the choice changes what it was told", async () => {
    const { a, calls } = setup();
    let c: Choice = {};
    a.choice = () => c;
    a.warm("SYS");
    await vi.waitFor(() => expect(calls("thread/start")).toHaveLength(1), 10_000);
    c = { model: "gpt-6.2-sol" };
    a.choiceChanged();
    c = { effort: "low" };
    a.choiceChanged();
    await a.send(turn(), quiet);
    expect(calls("thread/start")).toHaveLength(2);
    expect(calls("thread/start")[1].developerInstructions).not.toContain("<<<work>>>");
  });

  it("goes along with codex exec, too", async () => {
    const { a, dir, log } = setup();
    writeFileSync(join(dir, "no-server"), "");
    a.choice = () => ({ model: "gpt-6.2-sol", effort: "high" });
    await a.send(turn(), quiet);
    expect(log().at(-1).args).toEqual(expect.arrayContaining(['model="gpt-6.2-sol"', 'model_reasoning_effort="high"']));
  });
});

describe("Codex, kept open", () => {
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
    await vi.waitFor(() => expect(calls("thread/start")).toHaveLength(1), 10_000);
    await a.send(turn(), quiet);
    expect(calls("thread/start")).toHaveLength(1);
    await a.send(turn({ thread: "b" }), quiet);
    expect(calls("thread/start")).toHaveLength(2);
  });

  it("a message that comes while the last conversation is being opened doesn't open it twice", async () => {
    const { a, calls, dir } = setup();
    writeFileSync(join(dir, "slow-resume"), "");
    a.sessions.set("a", "old-1");
    a.warm("NEW");
    await vi.waitFor(() => expect(calls("thread/resume")).toHaveLength(1), 10_000);
    await a.send(turn({ system: "NEW" }), quiet);
    expect(calls("thread/resume")).toHaveLength(1);
  });

  it("after a restart it opens the last conversation again, and passes on new instructions once", async () => {
    const { a, calls } = setup();
    a.sessions.set("a", "old-1");
    a.warm("NEW");
    await vi.waitFor(() => expect(calls("thread/resume")).toHaveLength(1), 10_000);
    await a.send(turn({ system: "NEW" }), quiet);
    await a.send(turn({ system: "NEW", text: "next" }), quiet);
    expect(calls("thread/resume").map((p) => p.threadId)).toEqual(["old-1"]);
    expect(calls("thread/start")).toEqual([]);
    expect(calls("thread/inject_items")).toEqual([{ threadId: "old-1", items: [{ type: "message", role: "developer", content: [{ type: "input_text", text: expect.stringContaining("replace the earlier ones:\nNEW") }] }] }]);
    expect(calls("turn/start").map((p) => p.input[0].text)).toEqual(["hi", "next"]);
  });

  it("counts the steps of its plan", async () => {
    const seen: unknown[] = [];
    await setup().a.send(turn({ text: "plan" }), (s) => s.progress && seen.push(s.progress));
    expect(seen).toEqual([{ done: 1, total: 3 }]);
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
    const seen: string[] = [];
    const onText = (d: string) => seen.push(d);
    expect(await a.send(turn({ text: "build it", onText }), (s) => seen.push(`[${s.note ?? s.state}]`))).toBe("Answer u2.");
    // It says what it is going to do before it starts, and then nothing until it's done.
    expect(seen).toEqual(["[thinking]", "I'll build it.", "[working on it]", "Answer ", "u2."]);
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

  it("can be stopped before Codex says that it started", async () => {
    const { a, calls } = setup();
    const stop = new AbortController();
    const one = a.send(turn({ text: "slow to start", signal: stop.signal }), quiet);
    one.catch(quiet);
    await vi.waitFor(() => expect(calls("turn/start")).toHaveLength(1), 10_000);
    stop.abort();
    await expect(one).rejects.toThrow("cancelled");
    expect(calls("turn/interrupt").map((p) => p.turnId)).toEqual(["u1"]);
  });

  it("can be stopped, by the person or by the time limit", async () => {
    const { a, calls } = setup({ timeoutMs: 400 });
    const stop = new AbortController();
    const one = a.send(turn({ text: "hang", signal: stop.signal }), quiet);
    one.catch(quiet);
    await vi.waitFor(() => expect(calls("turn/start")).toHaveLength(1), 10_000);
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

  const full = { sandbox_mode: "danger-full-access", approval_policy: "never" };
  /** as the bridge sets it up */
  const linked = (o: { chosen?: AgentMode; config?: object; answer?: ActionAnswer }) => {
    const s = setup();
    if (o.config) writeFileSync(join(s.dir, "config.json"), JSON.stringify(o.config));
    const asked: ActionRequest[] = [];
    let mode = o.chosen;
    s.a.mode = () => mode ?? s.a.ownMode() ?? "ask";
    s.a.onModeRefused = () => (mode = "ask");
    s.a.askFirst = async (r) => (asked.push(r), o.answer ?? "allowed");
    return { ...s, asked, mode: () => mode };
  };

  it("works as chosen on the phone, message by message", async () => {
    const box = { sandbox_mode: "workspace-write", sandbox_workspace_write: { writable_roots: ["/more"], network_access: true } };
    const { a, calls } = linked({ config: box });
    let mode: AgentMode = "ask";
    a.mode = () => mode;
    for (mode of ["ask", "auto", "full"] as const) await a.send(turn(), quiet);
    expect(calls("turn/start").map((p) => [p.approvalPolicy, p.approvalsReviewer, p.sandboxPolicy])).toEqual([
      ["on-request", "user", { type: "readOnly", networkAccess: false }],
      ["on-request", "auto_review", { type: "workspaceWrite", writableRoots: ["/more"], networkAccess: true, excludeTmpdirEnvVar: false, excludeSlashTmp: false }],
      ["on-request", "user", { type: "dangerFullAccess" }],
    ]);
  });

  it("until something is chosen, keeps doing everything only if the person's own Codex does", async () => {
    const own = linked({ config: full });
    await own.a.send(turn(), quiet);
    expect(own.a.ownMode()).toBe("full");
    expect(own.calls("turn/start")[0].sandboxPolicy).toEqual({ type: "dangerFullAccess" });
    const half = linked({ config: { ...full, approval_policy: "on-request" } });
    await half.a.send(turn(), quiet);
    expect(half.calls("turn/start")[0].approvalsReviewer).toBe("user");
    const chosen = linked({ config: full, chosen: "ask" });
    await chosen.a.send(turn(), quiet);
    expect(chosen.calls("turn/start")[0].sandboxPolicy.type).toBe("readOnly");
  });

  it("asks before it acts, with all of what it would do", async () => {
    const yes = linked({});
    expect(await yes.a.send(turn({ text: "run it" }), quiet)).toBe('Told: {"decision":"accept"}');
    expect(yes.asked).toEqual([{ title: "Run a command", summary: "Clean up?", text: "rm -r old\n\nIn /w" }]);
    const no = linked({ answer: "denied" });
    expect(await no.a.send(turn({ text: "change" }), quiet)).toBe('Told: {"decision":"decline"}');
    expect(no.asked).toEqual([{ title: "Change 2 files", summary: "/a.txt", text: "New file: /a.txt\nhello\n\nDelete: /b.txt\nbye" }]);
  });

  it("says no to what it can't show, without asking", async () => {
    const { a, asked } = linked({});
    expect(await a.send(turn({ text: "ask" }), quiet)).toBe('Told: {"decision":"decline"}');
    expect(asked).toEqual([]);
    const tool = { serverName: "gmail", mode: "form", message: "Send it?", requestedSchema: { type: "object", properties: {} } };
    const meta = { codex_approval_kind: "mcp_tool_call", tool_params: { to: "sam" } };
    expect(describeCodex("mcpServer/elicitation/request", { ...tool, _meta: meta })?.ask).toEqual({ title: "Use gmail", summary: "Send it?", text: 'Send it?\n\n{\n  "to": "sam"\n}' });
    expect(describeCodex("mcpServer/elicitation/request", { ...tool, _meta: null })).toBeUndefined();
    expect(describeCodex("mcpServer/elicitation/request", { ...tool, _meta: meta, requestedSchema: { properties: { password: {} } } })).toBeUndefined();
  });

  it("lets the person decide about apps from their account, also in Full auto, and nothing else there", async () => {
    const yes = JSON.stringify({ action: "accept", content: null, _meta: null });
    const no = JSON.stringify({ action: "decline", content: null, _meta: null });
    for (const chosen of ["ask", "auto", "full"] as const) {
      const { a, asked } = linked({ chosen, answer: "denied" });
      expect(await a.send(turn({ text: "use app" }), quiet)).toBe(`Told: ${no}`);
      expect(asked).toEqual([{ title: "Use Gmail", summary: "Allow it?", text: 'Allow it?\n\n{\n  "to": "sam"\n}' }]);
    }
    const { a, asked } = linked({ chosen: "full" });
    expect(await a.send(turn({ text: "use other" }), quiet)).toBe(`Told: ${yes}`);
    // What a rule of the person's holds back isn't let through by Full auto, as before.
    expect(await a.send(turn({ text: "run it" }), quiet)).toBe('Told: {"decision":"decline"}');
    expect(asked).toEqual([]);
  });

  it("runs without apps when this codex can't ask about them", async () => {
    for (const old of ["no-writes", "ignores"]) {
      const { a, dir, calls } = linked({ chosen: "full" });
      writeFileSync(join(dir, old), "");
      expect(await a.send(turn(), quiet)).toBe("Answer u1.");
      const starts = readFileSync(join(dir, "log.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l)).filter((l) => l.start);
      expect(starts.map((s) => s.args.includes("features.apps=false"))).toEqual([false, true]);
      expect(calls("turn/start")[0].approvalPolicy).toBe("never");
    }
  });

  it("answers where a rule on the computer forbids asking, with each mode's own limits and without apps", async () => {
    const { a, dir, calls, log } = setup();
    writeFileSync(join(dir, "rules.json"), JSON.stringify({ allowedApprovalPolicies: ["never"] }));
    let mode: AgentMode = "ask";
    const refused: string[] = [];
    a.mode = () => mode;
    a.onModeRefused = (m) => refused.push(m);
    for (mode of ["ask", "auto", "full"] as const) expect(await a.send(turn(), quiet)).toMatch(/^Answer/);
    expect(calls("turn/start").map((p) => [p.approvalPolicy, p.sandboxPolicy.type])).toEqual([["never", "readOnly"], ["never", "workspaceWrite"], ["never", "dangerFullAccess"]]);
    expect(refused).toEqual([]);
    expect(log().filter((l) => l.start).at(-1).args).toEqual(["-c", "features.apps=false"]);
    expect(calls("thread/start").at(-1).developerInstructions).toContain("requirements.toml");
  });

  it("asks as always when the rules allow it, or this codex can't say", async () => {
    for (const file of ["rules.json", "no-rules"]) {
      const { a, dir, calls } = setup();
      writeFileSync(join(dir, file), JSON.stringify({ allowedApprovalPolicies: ["on-request", "never"] }));
      a.mode = () => "ask";
      await a.send(turn(), quiet);
      expect(calls("turn/start")[0].approvalPolicy).toBe("on-request");
      expect(calls("thread/start")[0].developerInstructions).not.toContain("requirements.toml");
    }
  });

  it("takes the question back when Codex no longer waits", async () => {
    const { a } = linked({});
    let gone = false;
    a.askFirst = (_, signal) => new Promise((done) => signal.addEventListener("abort", () => ((gone = true), done("cancelled"))));
    expect(await a.send(turn({ text: "never mind" }), quiet)).toBe("Went on.");
    expect(gone).toBe(true);
  });

  it("asks when this codex can't do what was chosen", async () => {
    const { a, dir, calls, mode } = linked({ chosen: "auto" });
    writeFileSync(join(dir, "old"), "");
    expect(await a.send(turn(), quiet)).toMatch(/^Answer/);
    expect(mode()).toBe("ask");
    expect(calls("turn/start").map((p) => p.approvalsReviewer)).toEqual(["auto_review", "user"]);
  });

  it("codex exec can't ask, so there it only gets the chosen sandbox", async () => {
    const { a, dir, log } = linked({ chosen: "ask" });
    writeFileSync(join(dir, "no-server"), "");
    await a.send(turn(), quiet);
    expect(log().at(-1).args).toContain('sandbox_mode="read-only"');
  });

  it("isn't held up by a question in the middle of its work", async () => {
    const { a } = setup();
    expect(await a.send(turn({ text: "which one" }), quiet)).toMatch(/^Told: \{"answers":\{"q1":\{"answers":\["The person can't answer in the middle/);
  });

  it("summarizes a big conversation while nobody waits, then gives its instructions again", async () => {
    const { a, calls } = setup({ restMs: 20 });
    await a.send(turn(), quiet);
    await new Promise((r) => setTimeout(r, 100));
    expect(calls("thread/compact/start")).toEqual([]); // small
    await a.send(turn({ text: "big" }), quiet);
    await vi.waitFor(() => expect(calls("thread/compact/start")).toHaveLength(1), 10_000);
    expect(await a.send(turn({ text: "next" }), quiet)).toMatch(/^Answer/);
    expect(calls("thread/inject_items")).toHaveLength(1);
    expect(calls("turn/interrupt")).toEqual([]);
  });

  it("a new message doesn't wait for the summary", async () => {
    const { a, dir, calls } = setup({ restMs: 20 });
    writeFileSync(join(dir, "slow"), "");
    await a.send(turn({ text: "big" }), quiet);
    await vi.waitFor(() => expect(calls("thread/compact/start")).toHaveLength(1), 10_000);
    const before = Date.now();
    expect(await a.send(turn({ text: "next" }), quiet)).toMatch(/^Answer/);
    expect(Date.now() - before).toBeLessThan(1500);
    expect(calls("turn/interrupt")).toHaveLength(1);
    // It isn't tried again at the next short rest, which would only use up the plan.
    await new Promise((r) => setTimeout(r, 120));
    expect(calls("thread/compact/start")).toHaveLength(1);
    await vi.waitFor(() => expect(calls("thread/compact/start")).toHaveLength(2), 10_000);
    // Someone who keeps writing isn't interrupted by it either.
    const busy = setup({ restMs: 300 });
    for (let i = 0; i < 3; i++) await busy.a.send(turn({ text: "big " + i }), quiet);
    expect(busy.calls("thread/compact/start")).toEqual([]);
  });

  it("passes on what it says later by itself", async () => {
    const { a } = setup();
    const later: unknown[] = [];
    a.onMessage = (m) => later.push(m);
    await a.send(turn({ text: "more later" }), quiet);
    await vi.waitFor(() => expect(later).toEqual([{ thread: "a", text: "Done now." }]), 10_000);
  });

  it("keeps only the latest few conversations open", async () => {
    const { a, calls } = setup();
    for (const thread of ["a", "b", "c", "a", "d"]) await a.send(turn({ thread }), quiet);
    await vi.waitFor(() => expect(calls("thread/unsubscribe").map((p) => p.threadId)).toEqual([a.sessions.get("b")]), 10_000);
    await a.send(turn({ thread: "b" }), quiet);
    expect(calls("thread/resume").map((p) => p.threadId)).toEqual([a.sessions.get("b")]);
  });
});
