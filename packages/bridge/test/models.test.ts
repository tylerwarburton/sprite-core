import { mkdtempSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { describe, expect, it, vi } from "vitest";
import { Bridge, ChatGptAdapter, ClaudeCodeAdapter, CopilotAdapter, grok, GrokBuildAdapter, ModelDesk, type Adapter, type Choice, type ModelInfo } from "../src/index.js";
import { askGrokModels, copilotModels } from "../src/model-lists.js";
import { closestEffort, efforts, parseModelsSet, recommend, type ModelsState } from "../src/models.js";
import { fakeCli } from "./fake-cli.js";

const dir = () => mkdtempSync(join(tmpdir(), "models-"));
const LIST: ModelInfo[] = [
  { id: "big", name: "Big", efforts: ["low", "medium", "high"], isDefault: true },
  { id: "mid", name: "Mid", efforts: ["low", "medium"], recommended: true },
  { id: "plain", name: "Plain" },
];

function make(o: { saved?: Record<string, Choice>; quick?: boolean; list?: () => Promise<ModelInfo[]> } = {}) {
  const saved = o.saved ?? {};
  const who = { allowed: true };
  const sent: ModelsState[] = [];
  let changes = 0;
  let asked = 0;
  const a = { id: "claude-code", name: "Claude Code", models: () => (asked++, (o.list ?? (async () => LIST))()), choiceChanged: () => void changes++ } as unknown as Adapter;
  const claw = { id: "openclaw", name: "OpenClaw" } as unknown as Adapter;
  const d = new ModelDesk({ allowed: () => who.allowed, saved: { get: (id) => saved[id], set: (id, c) => void (saved[id] = c) }, quick: o.quick });
  d.agents = () => [a, claw];
  d.onChange = (s) => sent.push(s);
  const set = (c: object, extra: object = {}) => d.set({ session: d.session, agent: "claude-code", ...c, ...extra });
  const listed = async () => {
    d.state();
    await vi.waitFor(() => expect(sent.length).toBeGreaterThan(0));
  };
  return { d, a, saved, who, sent, set, listed, changes: () => changes, asked: () => asked };
}

describe("choosing a model and thinking", () => {
  it("changes nothing on a computer that was in use before, until the person chooses", async () => {
    const { d, a, saved, set, listed, changes } = make();
    expect(d.state().agents).toEqual([]);
    await listed();
    // An agent that can't be told isn't there.
    expect(d.state().agents).toEqual([{ agent: "claude-code", models: LIST }]);
    expect(d.choice(a)).toEqual({});
    expect((await set({ model: "mid", effort: "low" })).agents[0]).toMatchObject({ model: "mid", effort: "low" });
    expect([d.choice(a), changes()]).toEqual([{ model: "mid", effort: "low" }, 1]);
    await set({ effort: "high" });
    expect(saved["claude-code"]).toEqual({ effort: "high" });
    await set({});
    expect(d.choice(a)).toEqual({});
  });

  it("starts a new computer with the recommended model and little thinking, and tells the agent", async () => {
    const { d, a, saved, set, changes } = make({ quick: true });
    d.start();
    await vi.waitFor(() => expect(changes()).toBe(1));
    expect(d.choice(a)).toEqual({ model: "mid", effort: "low" });
    expect(saved).toEqual({});
    await set({});
    expect(d.choice(a)).toEqual({});
  });

  it("takes only what it offered, from a proven phone, in this session", async () => {
    const { set, listed, saved, who } = make();
    await set({ model: "mid" }); // not listed yet
    await listed();
    await set({ model: "other" });
    await set({ model: "mid", effort: "high" });
    await set({ model: "plain", effort: "low" });
    await set({ model: "mid" }, { session: "old" });
    await set({ model: "mid" }, { agent: "openclaw" });
    await set({ model: "mid" }, { args: ["--yolo"] });
    who.allowed = false;
    expect(await set({ model: "mid" })).toMatchObject({ agents: [] });
    expect(saved).toEqual({});
    expect(parseModelsSet({ session: "s", agent: "a", model: "" })).toBeNull();
  });

  it("uses the closest there is when a chosen one is gone", async () => {
    const { d, a, listed } = make({ saved: { "claude-code": { model: "old", effort: "high" } } });
    expect(d.choice(a)).toEqual({ model: "old", effort: "high" });
    await listed();
    expect(d.choice(a)).toEqual({ model: "mid", effort: "medium" });
    expect([closestEffort("xhigh", ["low", "high"]), closestEffort("none", ["low"]), closestEffort("low", [])]).toEqual(["high", "low", undefined]);
  });

  it("asks a tool once for many questions, and keeps quiet when it can't say", async () => {
    const { d, asked, sent } = make({ list: async () => { throw new Error("not signed in"); } });
    d.state();
    d.state();
    await new Promise((r) => setTimeout(r, 10));
    d.state();
    expect([asked(), sent, d.state().agents]).toEqual([1, [], []]);
  });

  it("only shows the model of an agent that has it set in its own app", async () => {
    let now = "one";
    const own = { id: "openclaw", name: "OpenClaw", showsModel: true, models: async () => [{ id: now, name: now, thinks: "low", isDefault: true }] } as unknown as Adapter;
    const saved = vi.fn();
    const d = new ModelDesk({ allowed: () => true, saved: { get: () => undefined, set: saved }, quick: true });
    d.agents = () => [own];
    const sent: ModelsState[] = [];
    d.onChange = (s) => sent.push(s);
    d.state();
    await vi.waitFor(() => expect(sent.at(-1)?.agents).toEqual([{ agent: "openclaw", models: [{ id: "one", name: "one", thinks: "low", isDefault: true }] }]));
    await d.set({ session: d.session, agent: "openclaw", model: "one" });
    expect(saved).not.toHaveBeenCalled();
    now = "two";
    const later = vi.spyOn(Date, "now").mockReturnValue(Date.now() + 6_000);
    d.state();
    await vi.waitFor(() => expect(sent.at(-1)?.agents[0]?.models[0]?.id).toBe("two"));
    later.mockRestore();
  });
  it("doesn't ask again each time the agents are looked at", async () => {
    const { d, asked, changes } = make({ quick: true });
    d.start();
    await vi.waitFor(() => expect(changes()).toBe(1));
    d.start();
    expect(asked()).toBe(1);
  });

  it("knows the levels and the newest of a family", () => {
    expect(efforts(["max", "low", "persistent"])).toEqual({ efforts: ["low", "max"] });
    const ids = (nth: number) => recommend(["grok-4.6", "grok-4.10", "grok-4.7", "x"].map((id) => ({ id, name: id })), /^grok/, nth).find((m) => m.recommended)?.id;
    expect([ids(0), ids(1), ids(9)]).toEqual(["grok-4.10", "grok-4.7", "grok-4.6"]);
  });
});

describe("over the bridge", () => {
  it("answers only the phone, and gives each agent its choice", async () => {
    const { d, a } = make();
    const crypto = { secure: true, ready: true, seal: (e: unknown) => e, open: (e: unknown) => e };
    const bridge = new Bridge({ relayUrl: "http://127.0.0.1:1", pair: "p_1", token: "t", adapters: [a], crypto: crypto as never, models: d });
    const out: any[] = [];
    bridge.link.send = async (e) => void out.push(e);
    const ask = (type: string, body: object, from = "phone") => bridge.handle({ v: 0, id: "1", ts: 0, pair: "p_1", from, type, body } as never);
    await ask("models.get", {}, "watch");
    expect(out).toEqual([]);
    await ask("models.get", {});
    await vi.waitFor(() => expect(out.at(-1).body.agents).toHaveLength(1));
    await ask("models.set", { session: d.session, agent: "claude-code", model: "mid" });
    expect(out.at(-1)).toMatchObject({ type: "models.state", body: { agents: [{ agent: "claude-code", model: "mid" }] } });
    expect(a.choice!()).toEqual({ model: "mid" });
    bridge.stop();
  });
});

const turn = { text: "hi", thread: "t", history: [], system: "SYS" };

describe("Claude Code", () => {
  // as claude 2.1.358 answers
  const FAKE = `#!/usr/bin/env node
const fs = require("node:fs");
const out = (o) => process.stdout.write(JSON.stringify(o) + "\\n");
const levels = ["low", "medium", "high"];
const models = [
  { value: "default", resolvedModel: "claude-opus-5-6", displayName: "Default (recommended)", supportedEffortLevels: levels },
  { value: "opus", resolvedModel: "claude-opus-5-6", displayName: "Opus", description: "Opus 5.6 · For complex work · $4/$20 per Mtok", supportedEffortLevels: levels },
  { value: "sonnet", resolvedModel: "claude-sonnet-5-6", displayName: "Sonnet", supportedEffortLevels: levels },
];
require("node:readline").createInterface({ input: process.stdin }).on("line", (l) => {
  const m = JSON.parse(l);
  if (m.type === "control_request") {
    fs.appendFileSync(__dirname + "/asked.jsonl", JSON.stringify(m.request) + "\\n");
    const response = { initialize: { models }, get_settings: { applied: { model: "claude-opus-5-6" } } }[m.request.subtype];
    return out({ type: "control_response", response: { subtype: "success", request_id: m.request_id, response } });
  }
  out({ type: "user", uuid: m.uuid });
  out({ type: "result", result: "Hello.", session_id: "s1" });
}).on("close", () => process.exit(0));
`;
  const setup = () => {
    const at = dir();
    const a = new ClaudeCodeAdapter({ bin: fakeCli(at, "claude", FAKE), cwd: at });
    const asked = () => { try { return readFileSync(join(at, "asked.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l)); } catch { return []; } };
    return { a, asked };
  };

  it("lists its models with what is in use now, without prices", async () => {
    const efforts = ["low", "medium", "high"];
    expect(await setup().a.models()).toEqual([
      { id: "opus", name: "Opus", about: "Opus 5.6 · For complex work", efforts, isDefault: true },
      { id: "sonnet", name: "Sonnet", efforts, recommended: true },
    ]);
  });

  it("is told only what changed, and gets the person's own settings back", async () => {
    const { a, asked } = setup();
    let c: Choice = {};
    a.choice = () => c;
    await a.send(turn, () => {});
    expect(asked()).toEqual([]);
    c = { model: "sonnet", effort: "low" };
    a.choiceChanged();
    await a.send(turn, () => {});
    c = { model: "sonnet" };
    await a.send(turn, () => {});
    c = {};
    await a.send(turn, () => {});
    expect(asked()).toEqual([
      { subtype: "set_model", model: "sonnet" }, { subtype: "apply_flag_settings", settings: { effortLevel: "low" } },
      { subtype: "apply_flag_settings", settings: { effortLevel: null } },
      { subtype: "set_model" },
    ]);
    a.close();
  });

  it("has the claude that waits ready with the choice", async () => {
    const { a, asked } = setup();
    a.choice = () => ({ effort: "low" });
    a.warm("SYS");
    await a.send(turn, () => {});
    expect(asked()).toEqual([{ subtype: "apply_flag_settings", settings: { effortLevel: "low" } }]);
    a.close();
  });
});

describe("the other agents", () => {
  const args = (Adapter: typeof CopilotAdapter | typeof GrokBuildAdapter, c?: Choice) => {
    let got: string[] = [];
    const a: Adapter = new Adapter({ instructionsDir: dir(), runner: (async (_b: string, x: string[]) => ((got = x), { code: 0, stdout: "ok", stderr: "" })) as never });
    if (c) a.choice = () => c;
    return a.send(turn, () => {}).then(() => got.join(" "));
  };
  it("pass the choice on with each message, and nothing without one", async () => {
    const c = { model: "m-1", effort: "low" };
    expect(await args(CopilotAdapter, c)).toMatch(/ --model m-1 --reasoning-effort low$/);
    expect(await args(GrokBuildAdapter, c)).toMatch(/ -m m-1 --reasoning-effort low$/);
    expect(await args(CopilotAdapter)).not.toMatch(/model|effort/);
    expect(await args(GrokBuildAdapter, {})).not.toMatch(/ -m |effort/);
  });

  it("Grok lists its own models, not other vendors'", async () => {
    // as grok 2.0.25 answers
    const levels = (...l: string[]) => ({ reasoningEfforts: l.map((value) => ({ id: value, value })) });
    const state = { currentModelId: "grok-4.7", availableModels: [
      { modelId: "default", name: "Auto", description: "Balanced quality and speed", _meta: {} },
      { modelId: "grok-4.7", name: "Grok 4.7", _meta: levels("low", "high") },
      { modelId: "claude-opus-5-6", name: "Opus" },
      { modelId: "grok-4.6", name: "Grok 4.6", _meta: levels("low") },
    ] };
    const bin = fakeCli(dir(), "grok", `#!/usr/bin/env node
process.stdin.once("data", (d) => { const m = JSON.parse(d); console.log(JSON.stringify({ jsonrpc: "2.0", method: "_x.ai/settings/update", params: {} })); console.log(JSON.stringify({ jsonrpc: "2.0", id: m.id, result: { _meta: { modelState: ${JSON.stringify(state)} } } })); });
`);
    expect(await askGrokModels(bin)).toEqual([
      { id: "default", name: "Auto", about: "Balanced quality and speed" },
      { id: "grok-4.7", name: "Grok 4.7", efforts: ["low", "high"], isDefault: true },
      { id: "grok-4.6", name: "Grok 4.6", efforts: ["low"], recommended: true },
    ]);
    expect(await askGrokModels(join(dir(), "none"))).toEqual([]);
  });

  it("Copilot lists what the plan allows", async () => {
    const models = [
      { id: "claude-sonnet-5.6", name: "Claude Sonnet 5.6", supportedReasoningEfforts: ["low", "high"], policy: { state: "enabled" } },
      { id: "gpt-6.2-sol", name: "GPT-6.2-Sol", policy: { state: "disabled" } },
      { id: "auto", name: "Auto" },
    ];
    const bin = fakeCli(dir(), "copilot", `#!/usr/bin/env node
process.stdin.once("data", (d) => { const m = JSON.parse(String(d).split("\\r\\n\\r\\n")[1]); const r = JSON.stringify(m.method === "models.list" ? { jsonrpc: "2.0", id: m.id, result: ${JSON.stringify({ models })} } : { id: m.id, error: { message: "no" } }); process.stdout.write("Content-Length: " + Buffer.byteLength(r) + "\\r\\n\\r\\n" + r); });
`);
    expect(await copilotModels(bin)).toEqual([{ id: "claude-sonnet-5.6", name: "Claude Sonnet 5.6", efforts: ["low", "high"], recommended: true }, { id: "auto", name: "Auto" }]);
  });

  it("ChatGPT keeps its usual model until one is chosen, and thinks only as OpenAI lists", async () => {
    const sent: any[] = [];
    const models = [
      { slug: "gpt-6.3-astra", display_name: "GPT-6.3-Astra", visibility: "list" },
      { slug: "gpt-6.2-sol", visibility: "list", supported_reasoning_levels: [{ effort: "low" }, { effort: "high" }] },
      { slug: "gpt-secret", visibility: "hide" },
    ];
    const fetchImpl = (async (u: string, i: RequestInit) => {
      if (u.endsWith("/models")) return new Response(JSON.stringify({ models }));
      sent.push(JSON.parse(String(i.body)));
      return new Response('data: {"type":"response.output_text.delta","delta":"Hi"}\n\ndata: {"type":"response.completed"}\n\n');
    }) as typeof fetch;
    const a = new ChatGptAdapter({ token: async () => "t", fetchImpl });
    expect(await a.models()).toEqual([{ id: "gpt-6.3-astra", name: "GPT-6.3-Astra", isDefault: true }, { id: "gpt-6.2-sol", name: "gpt-6.2-sol", efforts: ["low", "high"], recommended: true }]);
    await a.send(turn, () => {});
    a.choice = () => ({ model: "gpt-6.2-sol", effort: "low" });
    await a.send(turn, () => {});
    expect(sent.map((b) => [b.model, b.reasoning])).toEqual([["gpt-6.3-astra", undefined], ["gpt-6.2-sol", { effort: "low" }]]);
  });

  it("Grok with an API key lists chat models only", async () => {
    let model = "";
    const a = grok({ apiKey: "k", model: "grok-4.7", fetchImpl: (async (u: string, i: RequestInit) => {
      if (u.endsWith("/models")) return new Response(JSON.stringify({ data: ["grok-4.7", "grok-imagine-image", "grok-4.6"].map((id) => ({ id })) }));
      model = JSON.parse(String(i.body)).model;
      return new Response(JSON.stringify({ choices: [{ message: { content: "Hi" } }] }));
    }) as typeof fetch });
    expect(await a.models!()).toEqual([{ id: "grok-4.7", name: "grok-4.7", isDefault: true }, { id: "grok-4.6", name: "grok-4.6" }]);
    a.choice = () => ({ model: "grok-4.6" });
    await a.send(turn, () => {});
    expect(model).toBe("grok-4.6");
  });
});
