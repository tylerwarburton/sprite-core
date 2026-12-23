import { describe, expect, it } from "vitest";
import { describeAction } from "../src/adapters/claude-actions.js";
import { ApprovalDesk, type ApprovalsState } from "../src/index.js";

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

describe("what Claude's request says", () => {
  it("leaves nothing out", () => {
    expect(describeAction("Bash", { command: "rm -r x", description: "Tidy up", dangerouslyDisableSandbox: true }).text).toBe("rm -r x\ndangerouslyDisableSandbox: true");
    expect(describeAction("Edit", { file_path: "/a", old_string: "1", new_string: "2", replace_all: true }).text).toBe("/a\n\nOld:\n1\n\nNew:\n2\nreplace_all: true");
    expect(describeAction("Write", { file_path: "/a", content: "hi" })).toEqual({ title: "Write a file", summary: "/a", text: "/a\n\nhi" });
    expect(describeAction("mcp__my_mail__send_email", { to: "sam" })).toEqual({ title: "Use send email (my mail)", summary: "send email (my mail)", text: "to: sam" });
  });
});
