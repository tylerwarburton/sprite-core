import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { SentenceStream } from "../src/emotion.js";
import { doing } from "../src/adapters/claude-code.js";
import { ClaudeCodeAdapter } from "../src/index.js";
import type { ActionRequest, AgentMode, AgentTurn } from "../src/index.js";
import { fakeCli } from "./fake-cli.js";

// Stands in for the real `claude` binary and speaks its stream-json format.
const FAKE = `#!/usr/bin/env node
const fs = require("node:fs");
fs.appendFileSync(__dirname + "/starts.jsonl", JSON.stringify(process.argv.slice(2)) + "\\n");
const i = process.argv.indexOf("--resume");
const session_id = i > 0 ? process.argv[i + 1] : "s-" + process.pid;
const out = (o) => process.stdout.write(JSON.stringify({ session_id, parent_tool_use_id: null, ...o }) + "\\n");
const ev = (event, extra) => out({ type: "stream_event", event, ...extra });
const text = (t, extra) => ev({ type: "content_block_delta", delta: { type: "text_delta", text: t } }, extra);
let n = 0;
require("node:readline").createInterface({ input: process.stdin }).on("line", (l) => {
  const m = JSON.parse(l);
  if (m.type === "control_request") {
    if (m.request.subtype === "mcp_status") {
      if (process.env.FAKE_NO_LIST) return out({ type: "control_response", response: { subtype: "error", request_id: m.request_id, error: "not supported" } });
      const tools = [{ name: "list_events", annotations: { readOnly: true } }, { name: "send_email", annotations: { destructive: true } }, { name: "mystery" }];
      return out({ type: "control_response", response: { subtype: "success", request_id: m.request_id, response: { mcpServers: [{ name: "db", status: "failed" }, { name: "claude.ai Gmail", status: "connected", tools }] } } });
    }
    const mode = m.request.mode;
    fs.appendFileSync(__dirname + "/modes.txt", mode + "\\n");
    const no = process.env.FAKE_NO_AUTO && mode === "auto";
    return out({ type: "control_response", response: no ? { subtype: "error", request_id: m.request_id, error: "unknown mode" } : { subtype: "success", request_id: m.request_id, response: { mode } } });
  }
  if (m.type === "control_response") return out({ type: "result", result: JSON.stringify(m.response) });
  const said = typeof m.message.content === "string" ? m.message.content : JSON.stringify(m.message.content);
  if (said === "die unseen") process.exit(3);
  if (said === "unasked first") out({ type: "result", result: "Background job done." });
  out({ type: "user", uuid: m.uuid, isReplay: true });
  if (said === "crash") { process.stderr.write("boom"); process.exit(2); }
  if (said === "login") return out({ type: "result", is_error: true, result: "Not logged in" });
  if (said === "hang") return;
  if (said === "started as") return out({ type: "result", result: process.argv[process.argv.indexOf("--permission-mode") + 1] });
  const want = (tool_name, input) => process.stdout.write(JSON.stringify({ type: "control_request", request_id: "r1", request: { subtype: "can_use_tool", tool_name, input } }) + "\\n");
  if (said === "unchecked") {
    out({ type: "system", subtype: "permission_denied", decision_reason_code: "auto_mode_no_check_in_session" });
    return out({ type: "result", result: "Couldn't." });
  }
  if (said.startsWith("blocked")) {
    for (const id of said === "blocked twice" ? ["toolu_1", "toolu_2"] : ["toolu_1"]) {
      out({ type: "assistant", message: { content: [{ type: "tool_use", id, name: "Bash", input: { command: "git push" } }] } });
      out({ type: "system", subtype: "permission_denied", tool_name: "Bash", tool_use_id: id, decision_reason_type: "classifier" });
      out({ type: "user", message: { content: [{ type: "tool_result", tool_use_id: id, is_error: true, content: "Blocked" }] } });
    }
    if (said === "blocked, then die") return setTimeout(() => process.exit(2), 200);
    return out({ type: "result", result: "It was blocked." });
  }
  if (said === "act") return want("Bash", { command: "touch b.txt", description: "Make a file" });
  if (said === "act, then die") return want("Bash", { command: "ls" }), setTimeout(() => process.exit(2), 200);
  if (said === "act, then drop it") return want("Bash", { command: "ls" }), setTimeout(() => (process.stdout.write(JSON.stringify({ type: "control_cancel_request", request_id: "r1" }) + "\\n"), out({ type: "result", result: "Moved on." })), 200);
  if (said.startsWith("connector ")) return process.stdout.write(JSON.stringify({ type: "control_request", request_id: "r1", request: { subtype: "can_use_tool", tool_name: "mcp__claude_ai_Gmail__" + said.split(" ")[1], input: { to: "sam" }, decision_reason_type: "rule", decision_reason_rule_source: said.split(" ")[2] ?? "flagSettings" } }) + "\\n");
  if (said === "ask a question") return want("AskUserQuestion", { questions: [] });
  if (said === "long task") {
    let left = 6;
    const t = setInterval(() => (--left ? out({ type: "system" }) : (clearInterval(t), out({ type: "result", result: "Task done." }))), 150);
    return;
  }
  if (said === "plan" || said === "steps") {
    const use = (name, input, id = name) => out({ type: "assistant", message: { content: [{ type: "tool_use", id, name, input }] } });
    const todos = (...s) => use("TodoWrite", { todos: s.map((status) => ({ content: "Secret step", status })) });
    if (said === "plan") { todos("in_progress", "pending"); todos("completed", "in_progress"); todos("completed", "completed"); }
    else { use("TaskCreate", {}, "a"); use("TaskCreate", {}, "b"); use("TaskUpdate", { taskId: "7", status: "in_progress" }); use("TaskUpdate", { taskId: "7", status: "completed" }); use("TaskUpdate", { taskId: "8", status: "deleted" }); }
  }
  if (said === "tool") {
    text("Checking. ");
    ev({ type: "content_block_start", content_block: { type: "tool_use", name: "Read" } });
    text("subagent noise", { parent_tool_use_id: "toolu_1" });
    out({ type: "user", message: { content: [{ type: "tool_result", tool_use_id: "toolu_1", content: "" }] } });
  }
  if (said === "limits") out({ type: "rate_limit_event", rate_limit_info: { status: "allowed_warning", rateLimitType: "five_hour", utilization: 0.815, resetsAt: 4102444800 } });
  text("Answer ");
  text(++n + ".");
  out({ type: "result", is_error: false, result: "Answer " + n + " to " + said });
}).on("close", () => process.exit(0));
`;

const turn = (text: string, o: Partial<AgentTurn> = {}): AgentTurn => ({ text, thread: "t1", history: [], system: "SYS", ...o });
const open: ClaudeCodeAdapter[] = [];
afterEach(() => open.splice(0).forEach((a) => a.close()));

function make(o: ConstructorParameters<typeof ClaudeCodeAdapter>[0] = {}) {
  const dir = mkdtempSync(join(tmpdir(), "fake-claude-"));
  const bin = fakeCli(dir, "claude", FAKE);
  const a = new ClaudeCodeAdapter({ bin, ...o });
  open.push(a);
  const starts = () => readFileSync(join(dir, "starts.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l) as string[]);
  const modes = () => { try { return readFileSync(join(dir, "modes.txt"), "utf8").trim().split("\n"); } catch { return []; } };
  return { a, starts, modes };
}
const none = () => {};
/** Waits until a process started ahead of time really runs, however slow the computer is. */
const started = (starts: () => unknown[]) => vi.waitFor(() => expect(starts()).toHaveLength(1), 10_000);

describe("Claude Code, kept running", () => {
  it("streams text and answers follow-ups from the same process", async () => {
    const { a, starts } = make();
    const deltas: string[] = [];
    expect(await a.send(turn("one", { onText: (d) => deltas.push(d) }), none)).toBe("Answer 1 to one");
    expect(deltas).toEqual(["Answer ", "1."]);
    expect(await a.send(turn("two"), none)).toBe("Answer 2 to two");
    expect(starts()).toHaveLength(1);
    expect(starts()[0]).toEqual([
      "-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose",
      "--include-partial-messages", "--replay-user-messages", "--append-system-prompt", "SYS",
    ]);
  });

  it("gets the tools for the phone and watch while they're switched on, with the key kept out of its arguments", async () => {
    const { a, starts } = make();
    await a.send(turn("one"), none);
    a.hands = () => ({ url: "http://127.0.0.1:1/mcp", key: "secret-key" });
    await a.send(turn("two"), none);
    const args = starts()[1]!;
    expect(args).toContain("--resume");
    expect(args[args.indexOf("--allowedTools") + 1]).toBe("mcp__phone_and_watch__*");
    expect(JSON.parse(args[args.indexOf("--mcp-config") + 1]!).mcpServers.phone_and_watch).toEqual({ type: "http", url: "http://127.0.0.1:1/mcp", headers: { Authorization: "Bearer ${OPENCOMS_DEVICE_KEY}" } });
    expect(args.join(" ")).not.toContain("secret-key");
    await a.send(turn("three"), none);
    expect(starts()).toHaveLength(2);
  });

  it("counts the steps of claude's plan, and doesn't say what they are", async () => {
    const { a } = make();
    const seen = async (text: string) => {
      const s: unknown[] = [];
      await a.send(turn(text), (x) => x.progress && s.push([x.progress.done, x.progress.total, x.note]));
      return s;
    };
    expect(await seen("plan")).toEqual([[0, 2, undefined], [1, 2, undefined], [2, 2, undefined]]);
    expect(await seen("steps")).toEqual([[0, 1, undefined], [0, 2, undefined], [0, 2, undefined], [1, 2, undefined], [1, 1, undefined]]);
    expect(await seen("no plan")).toEqual([]);
  });

  it("goes on with the conversation after it was stopped", async () => {
    const { a, starts } = make();
    await a.send(turn("one"), none);
    const ctl = new AbortController();
    const hung = a.send(turn("hang", { signal: ctl.signal }), none);
    setTimeout(() => ctl.abort(), 50);
    await expect(hung).rejects.toThrow("cancelled");
    expect(await a.send(turn("two"), none)).toBe("Answer 1 to two");
    expect(starts()[1]).toContain("--resume");
  });

  it("gives claude pictures in the message and the path of any other file", async () => {
    const filesDir = mkdtempSync(join(tmpdir(), "fake-files-"));
    const file = (name: string, mime: string) => {
      writeFileSync(join(filesDir, name), "DATA");
      return { kind: "file", name, mime, path: join(filesDir, name), size: 4 };
    };
    const { a, starts } = make({ filesDir });
    const reply = await a.send(turn("parts", { files: [file("a.png", "image/png"), file("d.pdf", "application/pdf")] }), none);
    expect(starts()[0]!.slice(-2)).toEqual(["--add-dir", filesDir]);
    expect(JSON.parse(reply.slice(reply.indexOf("[")))).toEqual([
      { type: "image", source: { type: "base64", media_type: "image/png", data: Buffer.from("DATA").toString("base64") } },
      { type: "text", text: `parts\n\nThe user attached:\n- d.pdf: ${join(filesDir, "d.pdf")}` },
    ]);
  });

  it("tells a conversation that goes on about new instructions, once", async () => {
    const { a, starts } = make();
    await a.send(turn("one"), none);
    expect(await a.send(turn("two", { system: "NEW" }), none)).toMatch(/instructions replace.*\nNEW\n[^]*\n\ntwo$/);
    expect(starts()[1]).toContain("--resume");
    expect(await a.send(turn("three", { system: "NEW" }), none)).toBe("Answer 2 to three");
  });

  it("passes on what claude says about the plan's limits, and nothing before it does", async () => {
    const { a } = make();
    await a.send(turn("one"), none);
    expect(await a.usage()).toBeUndefined();
    await a.send(turn("limits"), none);
    expect((await a.usage())?.limits).toEqual([{ name: "5-hour limit", state: "near", usedPercent: 81.5, resetsAt: 4102444800000 }]);
  });

  it("keeps conversations apart and answers one message at a time in each", async () => {
    const { a, starts } = make();
    const r = await Promise.all([a.send(turn("a1"), none), a.send(turn("a2"), none), a.send(turn("b1", { thread: "t2" }), none)]);
    expect(r).toEqual(["Answer 1 to a1", "Answer 2 to a2", "Answer 1 to b1"]);
    expect(starts()).toHaveLength(2);
  });

  it("says what it does by the tool's name", () => {
    expect(["Bash", "WebSearch", "mcp__claude_ai_Gmail__search_threads", "mcp__home__lights", "Something", undefined].map(doing))
      .toEqual(["running a command", "searching the web", "using Gmail", "using home", "using a tool", "using a tool"]);
  });

  it("reports tool use and hides subagent text", async () => {
    const { a } = make();
    const deltas: string[] = [];
    const states: string[] = [];
    await a.send(turn("tool", { onText: (d) => deltas.push(d) }), (s) => states.push(s.note ?? s.state));
    expect(states).toEqual(["thinking", "reading", "thinking"]);
    expect(deltas.join("")).toBe("Checking. Answer 1.");
  });

  it("closes quiet conversations beyond the limit and resumes them later", async () => {
    const { a, starts } = make({ maxLive: 1 });
    await a.send(turn("x"), none);
    await a.send(turn("y", { thread: "t2" }), none);
    await a.send(turn("z"), none);
    expect(starts()).toHaveLength(3);
    expect(starts()[2]!.slice(-2)[0]).toBe("--resume");
  });

  it("closes a quiet conversation but keeps the latest one open", async () => {
    const { a, starts } = make({ idleMs: 0 });
    await a.send(turn("x"), none);
    await new Promise((r) => setTimeout(r, 20));
    await a.send(turn("y", { thread: "t2" }), none);
    await new Promise((r) => setTimeout(r, 20));
    (a as any).tidy();
    expect([...(a as any).live.keys()]).toEqual(["t2"]);
    expect(await a.send(turn("y2", { thread: "t2" }), none)).toBe("Answer 2 to y2");
    expect(starts()).toHaveLength(2);
  });

  it("answers the first message from a process started ahead of time", async () => {
    const { a, starts } = make();
    const unasked: unknown[] = [];
    a.onMessage = (m) => unasked.push(m);
    a.warm("SYS");
    a.warm("SYS");
    await started(starts);
    expect(await a.send(turn("unasked first"), none)).toBe("Answer 1 to unasked first");
    expect(starts()).toHaveLength(1);
    expect(unasked).toEqual([{ thread: "t1", text: "Background job done." }]);
    await a.send(turn("other", { thread: "t2" }), none);
    expect(starts()).toHaveLength(2);
  });

  it("starts again when the kept-open process died before seeing the message", async () => {
    const { a, starts } = make();
    await a.send(turn("one"), none);
    (a as any).live.get("t1").child.kill("SIGKILL");
    expect(await a.send(turn("two"), none)).toBe("Answer 1 to two");
    expect(starts()).toHaveLength(2);
    expect(starts()[1]).toContain("--resume");
  });

  it("does not loop when a message kills claude every time", async () => {
    const { a, starts } = make();
    await a.send(turn("one"), none);
    await expect(a.send(turn("die unseen"), none)).rejects.toThrow(/exit 3/);
    expect(starts()).toHaveLength(2);
  });

  it("does not repeat a message claude had already started on", async () => {
    const { a, starts } = make();
    await a.send(turn("one"), none);
    await expect(a.send(turn("crash"), none)).rejects.toThrow(/exit 2.*boom/);
    expect(starts()).toHaveLength(1);
  });

  it("reports a failed sign-in and starts fresh on the next message", async () => {
    const { a, starts } = make();
    await expect(a.send(turn("login"), none)).rejects.toThrow(/Not logged in/);
    expect(await a.send(turn("again"), none)).toBe("Answer 1 to again");
    expect(starts()).toHaveLength(2);
  });

  it("gives up after the time limit, and can be cancelled", async () => {
    const { a } = make({ timeoutMs: 300 });
    await expect(a.send(turn("hang"), none)).rejects.toThrow(/longer than/);
    const c = new AbortController();
    const p = make().a.send(turn("hang", { signal: c.signal }), none);
    setTimeout(() => c.abort(), 100);
    await expect(p).rejects.toThrow(/cancelled/);
  });

  it("lets a long task run while there are signs of life, and stops one that went silent", async () => {
    const { a, starts } = make({ silentMs: 600 });
    a.warm("SYS");
    await started(starts); // a slow computer needs longer than 600 ms just to start it
    expect(await a.send(turn("long task"), none)).toBe("Task done.");
    await expect(a.send(turn("hang"), none)).rejects.toThrow(/went silent/);
  });

  it("passes on what claude says unasked instead of taking it for the answer", async () => {
    const { a } = make();
    const unasked: unknown[] = [];
    a.onMessage = (m) => unasked.push(m);
    expect(await a.send(turn("unasked first"), none)).toBe("Answer 1 to unasked first");
    expect(unasked).toEqual([{ thread: "t1", text: "Background job done." }]);
  });
});

describe("SentenceStream", () => {
  const run = (chunks: string[]) => {
    const s = new SentenceStream();
    return [...chunks.flatMap((c) => s.push(c)), ...s.flush()];
  };
  it("gives the same sentences however the text is chunked", () => {
    const t = '<<<happy-2>>>It works! Dr. Lee said "yes." At 3.5 seconds, e.g. now. <<<sad>>>One left';
    const want = [
      { text: "It works!", emotion: "happy" },
      { text: 'Dr. Lee said "yes."', emotion: "happy" },
      { text: "At 3.5 seconds, e.g. now.", emotion: "happy" },
      { text: "One left", emotion: "sad" },
    ];
    expect(run([...t])).toEqual(want);
    expect(run(t.match(/.{1,7}/g)!)).toEqual(want);
  });
  it("holds back an unfinished sentence", () => {
    const s = new SentenceStream();
    expect(s.push("Almost there")).toEqual([]);
    expect(s.push(". Next")).toEqual([{ text: "Almost there." }]);
  });
});

describe("asking the person before claude acts", () => {
  const answer = async (a: ClaudeCodeAdapter, text: string) => JSON.parse(await a.send(turn(text), none)).response;

  it("does it only after a yes, exactly as asked", async () => {
    const { a, starts } = make();
    const seen: unknown[] = [];
    a.askFirst = async (r) => (seen.push(r), "allowed");
    expect(await answer(a, "act")).toEqual({ behavior: "allow", updatedInput: { command: "touch b.txt", description: "Make a file" } });
    expect(seen).toEqual([{ title: "Run a command", summary: "Make a file", text: "touch b.txt" }]);
    expect(starts()[0]!.join(" ")).toContain("--permission-mode default --permission-prompt-tool stdio");
  });

  it("asks about a connector unless it only reads, in every mode", async () => {
    const { a, starts } = make();
    const seen: ActionRequest[] = [];
    a.askFirst = async (r) => (seen.push(r), "denied");
    for (const mode of ["ask", "auto", "full"] as const) {
      a.mode = () => mode;
      seen.length = 0;
      expect(await answer(a, "connector list_events")).toEqual({ behavior: "allow", updatedInput: { to: "sam" } });
      expect(seen).toEqual([]);
      // One that doesn't say what it does counts as sending, and so does one that isn't in the list.
      for (const tool of ["send_email", "mystery", "new_tool"]) expect((await answer(a, `connector ${tool}`)).behavior).toBe("deny");
      expect(seen.map((r) => r.title)).toEqual(["Use send email (Gmail)", "Use mystery (Gmail)", "Use new tool (Gmail)"]);
      expect(seen[0]!.text).toBe("to: sam");
    }
    for (const args of starts()) expect(JSON.parse(args[args.indexOf("--settings") + 1]!)).toEqual({ permissions: { ask: ["mcp__claude_ai_*"] } });
  });

  it("asks about reading too when the rule isn't ours, or claude can't list its connectors", async () => {
    const { a } = make();
    let asked = 0;
    a.askFirst = async () => (asked++, "allowed");
    await answer(a, "connector list_events policySettings");
    expect(asked).toBe(1);
    process.env.FAKE_NO_LIST = "1";
    try {
      const old = make();
      old.a.askFirst = a.askFirst;
      await answer(old.a, "connector list_events");
      expect(asked).toBe(2);
    } finally {
      delete process.env.FAKE_NO_LIST;
    }
  });

  it("takes anything else as a no", async () => {
    for (const no of ["denied", "expired", "nobody"] as const) {
      const { a } = make();
      a.askFirst = async () => no;
      expect((await answer(a, "act")).behavior).toBe("deny");
    }
    const { a } = make();
    a.askFirst = async () => { throw new Error("broken"); };
    expect((await answer(a, "act")).behavior).toBe("deny");
  });

  it("doesn't take waiting for the person as silence", async () => {
    const { a, starts } = make({ silentMs: 300 });
    a.askFirst = () => new Promise((r) => setTimeout(() => r("allowed"), 1000));
    a.warm("SYS");
    await started(starts);
    expect((await answer(a, "act")).behavior).toBe("allow");
  });

  it("takes the question back when claude stops or moves on", async () => {
    for (const [text, end] of [["act, then die", undefined], ["act, then drop it", "Moved on."]] as const) {
      const { a } = make();
      let signal!: AbortSignal;
      a.askFirst = (_, s) => ((signal = s), new Promise((r) => s.addEventListener("abort", () => r("cancelled"))));
      const got = await a.send(turn(text), none).catch(() => undefined);
      expect(got).toBe(end);
      expect(signal.aborted).toBe(true);
    }
  });

  it("has claude put its own questions in the reply", async () => {
    const { a } = make();
    a.askFirst = async () => "allowed";
    expect((await answer(a, "ask a question")).message).toContain("in your reply");
  });

  it("changes nothing for a bridge without a phone to ask", async () => {
    const { a, starts } = make();
    await a.send(turn("hi"), none);
    expect(starts()[0]!.join(" ")).not.toContain("--permission");
  });
});

describe("how much claude may do by itself", () => {
  const withMode = (mode: AgentMode) => {
    const m = make();
    const now = { mode };
    const refused: AgentMode[] = [];
    m.a.askFirst = async () => "denied";
    m.a.mode = () => now.mode;
    m.a.onModeRefused = (x) => (refused.push(x), (now.mode = "ask"));
    const choose = (x: AgentMode) => ((now.mode = x), m.a.modeChanged());
    const started = (i: number) => m.starts()[i]![m.starts()[i]!.indexOf("--permission-mode") + 1];
    return { ...m, choose, refused, started };
  };

  it("uses claude's own auto mode, set after the start", async () => {
    const { a, modes, started } = withMode("auto");
    await a.send(turn("hi"), none);
    expect(started(0)).toBe("default");
    expect(modes()).toEqual(["auto"]);
  });

  it("changes a running conversation at once", async () => {
    const { a, modes, starts, choose } = withMode("ask");
    await a.send(turn("hi"), none);
    const slow = a.send(turn("long task"), none);
    choose("auto");
    choose("ask");
    await slow;
    expect(modes()).toEqual(["auto", "default"]);
    expect(starts()).toHaveLength(1);
  });

  it("starts claude again for full auto, and again to leave it, in the same conversation", async () => {
    const { a, modes, starts, choose, started } = withMode("ask");
    await a.send(turn("hi"), none);
    choose("full");
    await a.send(turn("hi"), none);
    choose("ask");
    await a.send(turn("hi"), none);
    expect([started(0), started(1), started(2)]).toEqual(["default", "bypassPermissions", "default"]);
    expect(starts()[1]).toContain("--resume");
    // Until the next message, the running one goes as far as it can: auto, and straight back to asking.
    expect(modes()).toEqual(["auto", "default"]);
  });

  it("has the claude that waits ready in the new mode", async () => {
    const { a, starts, choose } = withMode("ask");
    a.warm("SYS");
    choose("full");
    // Both start at the same time, so the one that answers says which it is.
    expect(await a.send(turn("started as"), none)).toBe("bypassPermissions");
    expect(starts().length).toBeLessThanOrEqual(2);
  });

  it("goes back to asking when claude doesn't know auto, or can't check anything", async () => {
    process.env.FAKE_NO_AUTO = "1";
    try {
      const { a, modes, refused } = withMode("auto");
      await a.send(turn("hi"), none);
      await a.send(turn("hi"), none);
      expect(refused).toEqual(["auto"]);
      expect(modes()).toEqual(["auto", "default"]);
    } finally {
      delete process.env.FAKE_NO_AUTO;
    }
    const { a, modes, refused } = withMode("auto");
    await a.send(turn("unchecked"), none);
    await a.send(turn("hi"), none);
    expect(refused).toEqual(["auto"]);
    expect(modes()).toEqual(["auto", "default"]);
  });

  describe("when its safety check stops something", () => {
    const blocked = (answer: (s: AbortSignal) => Promise<"allowed" | "denied">) => {
      const m = withMode("auto");
      const seen: unknown[] = [];
      const said: string[] = [];
      m.a.askFirst = (r, s) => (seen.push(r), answer(s));
      m.a.onMessage = (x) => said.push(x.text);
      return { ...m, seen, said };
    };

    it("asks the person, and tells claude exactly what they allowed", async () => {
      let yes!: () => void;
      const { a, seen, said } = blocked(() => new Promise((r) => (yes = () => r("allowed"))));
      // The reply doesn't wait for the person.
      expect(await a.send(turn("blocked"), none)).toBe("It was blocked.");
      expect(seen).toEqual([{ title: "Run a command", summary: "git push", text: "git push" }]);
      expect(said).toEqual([]);
      yes();
      await expect.poll(() => said.length).toBe(1);
      expect(said[0]).toContain('I allow it once, exactly as it is here and nothing else: {"tool":"Bash","input":{"command":"git push"}}\n');
    });

    it("says nothing after a no, and doesn't ask about the same thing again", async () => {
      const { a, seen, said } = blocked(async () => "denied");
      await a.send(turn("blocked twice"), none);
      await a.send(turn("blocked"), none);
      expect(await a.send(turn("hi"), none)).toContain("to hi");
      expect(seen).toHaveLength(1);
      expect(said).toEqual([]);
    });

    it("takes the question back when claude stops", async () => {
      let signal!: AbortSignal;
      const { a } = blocked((s) => ((signal = s), new Promise((r) => s.addEventListener("abort", () => r("denied")))));
      await a.send(turn("blocked, then die"), none).catch(() => {});
      expect(signal.aborted).toBe(true);
    });
  });
});
