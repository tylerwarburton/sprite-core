import { afterEach, describe, expect, it } from "vitest";
import { createServer, type Server, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { describe as shown, HermesAdapter } from "../src/adapters/hermes.js";
import type { ActionAnswer, ActionRequest, AgentMode, AgentTurn } from "../src/adapters/types.js";

const servers: Server[] = [];
afterEach(() => Promise.all(servers.splice(0).map((s) => new Promise((r) => (s.closeAllConnections(), s.close(r))))));

type Run = { say: (event: string, more?: object) => void; asks: (command: string, more?: object) => Promise<string>; gone: (n?: number) => void; end: () => void; body: any };
/** Like Hermes 0.16 to 0.19: an answer goes to the oldest open request, and says nothing about which that is. */
async function hermes(script: (run: Run) => unknown, o: { old?: boolean; status?: object } = {}) {
  const calls: string[] = [];
  const answers: any[] = [];
  const waiting: ((choice: string) => void)[] = [];
  let stream: ServerResponse;
  let body: any;
  const s = createServer((req, res) => {
    let text = "";
    req.on("data", (d) => (text += d)).on("end", () => {
      const json = (code: number, x: object) => (res.writeHead(code, { "content-type": "application/json" }), res.end(JSON.stringify(x)));
      expect(req.headers.authorization).toBe("Bearer k");
      calls.push(`${req.method} ${req.url}`);
      if (req.url === "/v1/chat/completions") return json(200, { choices: [{ message: { content: "the old way" } }] });
      if (req.url === "/v1/models") return json(200, { data: [{ id: "hermes-agent" }] });
      if (o.old) return json(404, {});
      if (req.url === "/v1/runs") return (body = JSON.parse(text)), json(202, { run_id: "run_1", status: "started" });
      if (req.url === "/v1/runs/run_1") return json(200, o.status ?? { status: "running" });
      if (req.url === "/v1/runs/run_1/stop") return json(200, {});
      if (req.url === "/v1/runs/run_1/approval") {
        answers.push(JSON.parse(text));
        const next = waiting.shift();
        if (!next) return json(409, { error: { code: "approval_not_pending" } });
        next(answers.at(-1).choice);
        return json(200, { resolved: 1 });
      }
      stream = res;
      res.writeHead(200, { "content-type": "text/event-stream" });
      const say = (event: string, more = {}) => void res.write(`data: ${JSON.stringify({ event, run_id: "run_1", timestamp: 1, ...more })}\n\n`);
      void script({
        say,
        asks: (command, more) => (say("approval.request", { command, description: "looks risky", pattern_key: "p", pattern_keys: ["p"], choices: ["once", "deny"], ...more }), new Promise((r) => waiting.push(r))),
        gone: (n = 1) => void waiting.splice(0, n),
        end: () => void res.end(),
        body,
      });
    });
  });
  servers.push(s);
  await new Promise<void>((r) => s.listen(0, "127.0.0.1", r));
  const a = new HermesAdapter({ id: "hermes", kind: "hermes", name: "Hermes", local: true, baseUrl: `http://127.0.0.1:${(s.address() as AddressInfo).port}/v1`, apiKey: "k", takes: ["image"] });
  return { a, calls, answers, stream: () => stream };
}

/** A phone where the test presses the buttons. */
function phone(a: HermesAdapter, mode: AgentMode = "ask") {
  const cards: { r: ActionRequest; press: (x: ActionAnswer) => void; closed: boolean }[] = [];
  a.mode = () => mode;
  a.askFirst = (r, signal) =>
    new Promise((done) => {
      const card = { r, press: done, closed: false };
      signal.addEventListener("abort", () => ((card.closed = true), done("cancelled")));
      cards.push(card);
    });
  const card = async (n: number) => {
    while (!cards[n]) await new Promise((r) => setTimeout(r, 5));
    return cards[n]!;
  };
  return { cards, card };
}
const send = (a: HermesAdapter, t: Partial<AgentTurn> = {}) => a.send({ text: "do it", thread: "t", history: [], system: "SYS", ...t }, () => {});

describe("Hermes", () => {
  it("shows what Hermes wants to do, and does it once after Allow", async () => {
    const h = await hermes(async (r) => {
      r.say("tool.started");
      const said = await r.asks("rm -r old");
      r.say("tool.completed");
      r.say("run.completed", { output: `it was ${said}` });
    });
    const p = phone(h.a);
    const reply = send(h.a);
    const card = await p.card(0);
    expect(card.r).toEqual({ title: "Run a command", summary: "rm -r old", text: "rm -r old\n\nlooks risky" });
    expect(h.answers).toEqual([]);
    card.press("allowed");
    expect(await reply).toBe("it was once");
    expect(h.answers).toEqual([{ choice: "once" }]);
  });

  it("doesn't do it after Deny, or with no phone to ask", async () => {
    const script = async (r: Run) => r.say("run.completed", { output: `it was ${await r.asks("rm -r old")}` });
    const h = await hermes(script);
    const p = phone(h.a);
    const reply = send(h.a);
    (await p.card(0)).press("denied");
    expect(await reply).toBe("it was deny");
    const alone = await hermes(script);
    expect(await send(alone.a)).toBe("it was deny\n\nI couldn't ask you for your OK, so I left that.");
  });

  it("asks about everything that's open at once, since an answer doesn't say what it's for", async () => {
    const h = await hermes(async (r) => {
      const said = [r.asks("one"), r.asks("two")];
      r.say("run.completed", { output: (await Promise.all(said)).join() });
    });
    const p = phone(h.a);
    const reply = send(h.a);
    const card = await p.card(1);
    expect(p.cards[0]!.closed).toBe(true);
    expect(card.r.text).toContain("one");
    expect(card.r.text).toContain("two");
    expect(h.answers).toEqual([]);
    card.press("allowed");
    expect(await reply).toBe("once,once");
  });

  it("takes a request back when Hermes stopped waiting, so a late Allow can't hit the next one", async () => {
    const h = await hermes(async (r) => {
      r.say("tool.started");
      void r.asks("one");
      await new Promise((x) => setTimeout(x, 30));
      r.gone();
      r.say("tool.completed");
      r.say("tool.started");
      r.say("run.completed", { output: await r.asks("two") });
    });
    const p = phone(h.a);
    const reply = send(h.a);
    const second = await p.card(1);
    expect(p.cards[0]!.closed).toBe(true);
    p.cards[0]!.press("allowed");
    expect(second.r.summary).toBe("two");
    second.press("denied");
    expect(await reply).toBe("deny\n\nHermes stopped waiting for your OK, so it left that.");
    expect(h.answers).toEqual([{ choice: "deny" }]);
  });

  it("offers Ask and Full auto, which says yes by itself", async () => {
    const h = await hermes(async (r) => r.say("run.completed", { output: `${await r.asks("one")},${await r.asks("two")}` }));
    const p = phone(h.a, "full");
    expect(h.a.offers()).toEqual(["ask", "full"]);
    expect(await send(h.a)).toBe("once,once");
    expect(p.cards).toEqual([]);
  });

  it("answers a request that has a name with that name", async () => {
    const h = await hermes(async (r) => r.say("run.completed", { output: await r.asks("one", { request_id: "q1", execution_generation: 3 }) }));
    const p = phone(h.a);
    const reply = send(h.a);
    (await p.card(0)).press("allowed");
    await reply;
    expect(h.answers).toEqual([{ request_id: "q1", execution_generation: 3, choice: "once" }]);
  });

  it("sends the conversation, with earlier pictures next to the new message", async () => {
    const path = join(mkdtempSync(join(tmpdir(), "hermes-")), "a.png");
    writeFileSync(path, "png");
    let body: any;
    const h = await hermes((r) => ((body = r.body), r.say("run.completed", { output: "ok" })));
    await send(h.a, { history: [{ role: "user", content: "look", files: [{ name: "a.png", mime: "image/png", kind: "image", path } as any] }, { role: "assistant", content: "nice" }] });
    expect(body).toMatchObject({ instructions: "SYS", session_id: "opencoms-t", conversation_history: [{ role: "user", content: "look" }, { role: "assistant", content: "nice" }] });
    expect(body.input[0].content.map((c: any) => c.type)).toEqual(["text", "image_url"]);
  });

  it("stops the run when the person does, and says when it failed", async () => {
    const h = await hermes((r) => r.say("tool.started"));
    const stop = new AbortController();
    const reply = send(h.a, { signal: stop.signal });
    while (!h.calls.includes("GET /v1/runs/run_1/events")) await new Promise((r) => setTimeout(r, 5));
    stop.abort();
    await expect(reply).rejects.toThrow();
    expect(h.calls).toContain("POST /v1/runs/run_1/stop");
    const bad = await hermes((r) => r.say("run.failed", { error: "no credits" }));
    await expect(send(bad.a)).rejects.toThrow("Hermes failed: no credits");
  });

  it("gets the reply of a finished run after the connection broke, and otherwise stops it", async () => {
    const h = await hermes((r) => r.end(), { status: { status: "completed", output: "done" } });
    expect(await send(h.a)).toBe("done");
    const lost = await hermes((r) => r.end());
    await expect(send(lost.a)).rejects.toThrow("broke off");
    expect(lost.calls).toContain("POST /v1/runs/run_1/stop");
  });

  it("talks to a Hermes without runs like before", async () => {
    const h = await hermes(() => {}, { old: true });
    expect(await send(h.a)).toBe("the old way");
  });

  it("shows a script without its wrapping, and everything it doesn't know", () => {
    const e = { command: "execute_code <<'PY'\nprint(1)\nPY", pattern_key: "execute_code", description: "execute_code script execution. The script can ..." };
    expect(shown(e)).toEqual({ title: "Run a script", summary: "Python", text: "print(1)" });
    expect(shown({ ...e, smart_denied: true, cwd: "/srv" }).text).toMatch(/said no[^]*print\(1\)[^]*\/srv/);
    expect(shown({ ...e, pattern_key: "p" }).title).toBe("Run a command");
    expect(shown({ tool: "send_mail" })).toMatchObject({ title: "Use a tool", text: expect.stringContaining("send_mail") });
  });
});
