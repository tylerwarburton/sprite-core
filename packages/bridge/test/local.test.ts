import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { allAdapters, linkedAdapters, lookAgain, type AgentConfig } from "../src/adapters/index.js";
import { ACCOUNTS } from "../src/accounts/index.js";
import { hermesEnvPath, localAddress, localStatus } from "../src/accounts/local.js";
import type { Place } from "../src/accounts/place.js";
import { linkAccount } from "../src/accounts/link-flow.js";
import { saveConfig } from "../src/config.js";
import { SetupHost, type SetupState } from "../src/setup.js";

let home: string;
const servers: Server[] = [];
beforeEach(() => {
  home = mkdtempSync(join(tmpdir(), "oc-"));
  process.env.OPENCOMS_HOME = home;
});
afterEach(async () => {
  await Promise.all(servers.splice(0).map((s) => new Promise((r) => (s.closeAllConnections(), s.close(r)))));
  rmSync(home, { recursive: true, force: true });
  delete process.env.OPENCOMS_HOME;
});

/** A local agent's own server; `key` is the one it wants. */
async function server(models: string[], o: { key?: string; port?: number } = {}) {
  const asked: { model: string; messages: { role: string; content: unknown }[] }[] = [];
  const s = createServer((req, res) => {
    const answer = (code: number, body: object) => (res.writeHead(code, { "content-type": "application/json" }), res.end(JSON.stringify(body)));
    if (o.key && req.headers.authorization !== `Bearer ${o.key}`) return answer(401, { error: "Invalid API key" });
    if (req.url === "/v1/models") return answer(200, { data: models.map((id) => ({ id })) });
    if (req.url !== "/v1/chat/completions") return answer(404, {});
    let body = "";
    req.on("data", (d) => (body += d)).on("end", () => {
      asked.push(JSON.parse(body));
      answer(200, { choices: [{ message: { content: "Linked to OpenComs." } }] });
    });
  });
  servers.push(s);
  await new Promise<void>((r) => s.listen(o.port ?? 0, "127.0.0.1", r));
  return { url: `http://127.0.0.1:${(s.address() as AddressInfo).port}`, asked, server: s };
}
const NOWHERE = "http://127.0.0.1:9";
const nothing: AgentConfig = { openclaw: { url: NOWHERE }, hermes: { url: NOWHERE }, ollama: { url: NOWHERE }, lmstudio: { url: NOWHERE } };
const turn = { text: "hi", thread: "t1", history: [], system: "SYS" };

describe("where a local agent is", () => {
  const put = (path: string, text: string) => (mkdirSync(join(path, ".."), { recursive: true }), writeFileSync(path, text));

  it("reads OpenClaw's own settings, but only uses them once it's linked", () => {
    const at = (env = {}, cfg = {}) => localAddress("openclaw", cfg, env, home);
    expect(at()).toEqual({ url: "http://127.0.0.1:18789", key: undefined, optIn: false });
    const file = join(home, ".openclaw", "openclaw.json");
    put(file, `{ // mine\n gateway: { port: 19001, auth: { mode: "token", token: "secret", }, }, }`);
    expect(at()).toEqual({ url: "http://127.0.0.1:19001", key: "secret", optIn: true });
    expect(at({ OPENCLAW_GATEWAY_URL: "https://claw.example/" })).toEqual({ url: "https://claw.example", key: undefined, optIn: false });
    expect(at({}, { openclaw: { token: "t" } })).toEqual({ url: "http://127.0.0.1:18789", key: "t", optIn: false });
    put(file, `{ gateway: { auth: { mode: "password", password: "pw" } } }`);
    expect(at().key).toBe("pw");
    for (const other of ['{ gateway: { auth: { token: "${TOKEN}" } } }', '{ gateway: { auth: { token: { source: "env" } } } }', "not json", "null"]) {
      put(file, other);
      expect(at(), other).toEqual({ url: "http://127.0.0.1:18789", key: undefined, optIn: false });
    }
  });

  it("reads Hermes' key and port from its .env", () => {
    put(join(home, "h", ".env"), `# API_SERVER_KEY=old\nOPENAI_API_KEY=not-ours\nexport API_SERVER_KEY="a b"  # mine\nAPI_SERVER_PORT=9000\n`);
    expect(localAddress("hermes", {}, { HERMES_HOME: join(home, "h") }, home)).toEqual({ url: "http://127.0.0.1:9000", key: "a b", optIn: true });
    expect(localAddress("hermes", {}, {}, home)).toEqual({ url: "http://127.0.0.1:8642", key: undefined, optIn: true });
    expect(hermesEnvPath({}, "/home/x", "linux")).toBe(join("/home/x", ".hermes", ".env"));
    expect(hermesEnvPath({ LOCALAPPDATA: "/local" }, "/home/x", "win32")).toBe(join("/local", "hermes", ".env"));
  });

  it("takes the address the way Ollama does", () => {
    const at = (OLLAMA_HOST?: string) => localAddress("ollama", {}, { OLLAMA_HOST }, home).url;
    expect([undefined, "0.0.0.0", "0.0.0.0:5000", "box:5000", ":5000", "https://box/v1/"].map(at)).toEqual([
      "http://127.0.0.1:11434", "http://127.0.0.1:11434", "http://127.0.0.1:5000", "http://box:5000", "http://127.0.0.1:5000", "https://box",
    ]);
  });
});

describe("what is said about it", () => {
  it("is off, refused, empty or ready", async () => {
    expect(await localStatus("ollama", nothing)).toMatchObject({ linked: false, installed: false, problem: "Ollama isn't running on this computer. Open Ollama." });
    expect(await localStatus("ollama", { ollama: { url: (await server(["nomic-embed-text"])).url } })).toMatchObject({ installed: true, problem: expect.stringContaining("no model") });
    const { url } = await server(["hermes-agent"], { key: "k" });
    expect((await localStatus("hermes", { hermes: { url, apiKey: "wrong" } })).problem).toContain("didn't accept the key");
    const ready = await localStatus("hermes", { hermes: { url, apiKey: "k" } });
    expect(ready).toMatchObject({ linked: false, installed: true });
    expect((await localStatus("openclaw", { openclaw: { url, token: "k" } })).linked).toBe(true);
  });
  it("names the address when it's on another computer", async () => {
    const nobody = async () => { throw new Error("no route"); };
    expect((await localStatus("openclaw", { openclaw: { url: "http://box:18789" } }, nobody as unknown as typeof fetch)).problem).toBe("OpenClaw isn't answering at http://box:18789.");
  });
  it("says where it really runs, or that it only answers here", async () => {
    const { url } = await server(["m"]);
    const at = async (place?: Place) => localStatus("openclaw", { openclaw: { url, token: "k" } }, fetch, async () => place);
    expect(await at({ on: "here" })).toEqual({ linked: true, installed: true, detail: "running on this computer", runs: { on: "here" } });
    expect(await at({ on: "elsewhere", name: "box" })).toMatchObject({ detail: "running on box", runs: { on: "elsewhere", name: "box" } });
    expect((await at({ on: "elsewhere" })).detail).toBe("running on another computer");
    expect(await at()).toEqual({ linked: true, installed: true, detail: "answers on this computer" });
    const nobody = (async () => { throw new Error("no route"); }) as unknown as typeof fetch;
    expect((await localStatus("openclaw", { openclaw: { url: "http://box:18789" } }, nobody)).runs).toEqual({ on: "elsewhere", name: "box" });
    expect((await localStatus("ollama", nothing, nobody)).runs).toBeUndefined();
  });
  it("fits in a note to the phone", async () => {
    for (const id of ["openclaw", "hermes", "ollama", "lmstudio"] as const) expect((await localStatus(id, nothing)).problem!.length).toBeLessThanOrEqual(200);
  });
});

describe("talking to it", () => {
  it("offers only linked ones, and keeps those while they aren't running", async () => {
    const { url, server: s } = await server(["qwen3:8b"]);
    const list = allAdapters({ ...nothing, ollama: { url }, echo: false }).filter((a) => a.auth === "local");
    const ids = async (c: Record<string, "on" | "off">) => (await linkedAdapters(list, c)).map((a) => a.id);
    expect(await ids({})).toEqual([]);
    expect(await ids({ ollama: "on" })).toEqual(["ollama"]);
    expect(await ids({ ollama: "off" })).toEqual([]);
    await new Promise((r) => (s.closeAllConnections(), s.close(r)));
    expect(await ids({ ollama: "on" })).toEqual(["ollama"]);
  });

  it("uses the first chat model until another is chosen", async () => {
    const { url, asked } = await server(["nomic-embed-text", "qwen3:8b", "gpt-oss:20b"]);
    const a = allAdapters({ ...nothing, ollama: { url } }).find((x) => x.id === "ollama")!;
    expect((await a.models!()).map((m) => [m.id, m.isDefault])).toEqual([["qwen3:8b", true], ["gpt-oss:20b", undefined]]);
    await a.send({ ...turn, history: [{ role: "user", content: "before" }] }, () => {});
    a.choice = () => ({ model: "gpt-oss:20b" });
    await a.send(turn, () => {});
    expect(asked.map((x) => x.model)).toEqual(["qwen3:8b", "gpt-oss:20b"]);
    expect(asked[0]!.messages.map((m) => m.content)).toEqual(["SYS", "before", "hi"]);
  });

  it("talks to Hermes with its own key and has no models to choose", async () => {
    const { url, asked } = await server(["hermes-agent"], { key: "k" });
    const a = allAdapters({ ...nothing, hermes: { url, apiKey: "k" } }).find((x) => x.id === "hermes")!;
    expect(await a.send(turn, () => {})).toBe("Linked to OpenComs.");
    expect(asked[0]!.model).toBe("hermes-agent");
    expect(a.models).toBeUndefined();
  });

  it("notices a new address without replacing the others", () => {
    const list = allAdapters(nothing);
    const before = [...list];
    lookAgain(list, nothing);
    expect(list).toEqual(before);
    lookAgain(list, { ...nothing, hermes: { url: "http://127.0.0.1:10" } });
    expect(list.filter((a, i) => a !== before[i]).map((a) => a.id)).toEqual(["hermes"]);
  });
});

describe("linking it", () => {
  /** from the phone, on a computer where only `cfg` is there */
  function phone(cfg: AgentConfig) {
    saveConfig({ agents: cfg });
    const choices: Record<string, "on" | "off"> = {};
    const h = new SetupHost({
      allowed: () => true,
      choices: () => choices,
      choose: (v, c) => void (choices[v] = c),
      refresh: async () => {},
      test: async () => null,
      runStep: async () => { throw new Error("nothing may run"); },
      accounts: ACCOUNTS.map((a) => (a.local ? a : { ...a, status: async () => ({ linked: false, installed: false, detail: "" }) })),
    });
    const link = (vendor: string) => new Promise<SetupState>((done) => {
      h.onChange = (s) => ["done", "failed"].includes(s.job!.step) && done(s);
      void h.do(`id-${vendor}`, { session: h.session, action: "link", vendor });
    });
    const state = (s: SetupState, id: string) => s.vendors.find((v) => v.id === id)!.state;
    return { h, choices, link, state };
  }

  it("from the phone: found, linked, and off again", async () => {
    const { url } = await server(["hermes-agent"], { key: "k" });
    const { h, choices, link, state } = phone({ ...nothing, hermes: { url, apiKey: "k" } });
    const first = await h.state();
    expect([state(first, "hermes"), state(first, "ollama")]).toEqual(["off", "not_installed"]);
    const s = await link("hermes");
    expect([s.job!.step, state(s, "hermes"), choices.hermes]).toEqual(["done", "linked", "on"]);
    expect(state(await h.do("u", { session: h.session, action: "unlink", vendor: "hermes" }), "hermes")).toBe("off");
  });

  it("from the phone: says which machine it is on", async () => {
    const { h } = phone({ ...nothing, openclaw: { url: "http://box.invalid:18789" } });
    const { vendors } = await h.state();
    expect(vendors.find((v) => v.id === "openclaw")).toEqual({ id: "openclaw", state: "not_installed", runs: { on: "elsewhere", name: "box.invalid" } });
    expect(vendors.find((v) => v.id === "ollama")).toEqual({ id: "ollama", state: "not_installed" });
  });

  it("from the phone: says what to do when it isn't there", async () => {
    const { choices, link } = phone(nothing);
    expect((await link("lmstudio")).job).toEqual({ vendor: "lmstudio", step: "failed", note: "LM Studio isn't running on this computer. Start its server: lms server start" });
    expect(choices).toEqual({});
  });

  it("counts an OpenClaw the person set up here as linked until they unlink it", async () => {
    const { url } = await server(["openclaw/main"], { key: "k" });
    const { h, choices, state } = phone({ ...nothing, openclaw: { url, token: "k" } });
    expect(state(await h.state(), "openclaw")).toBe("linked");
    expect(state(await h.do("u", { session: h.session, action: "unlink", vendor: "openclaw" }), "openclaw")).toBe("off");
    expect(choices.openclaw).toBe("off");
  });

  it("from this computer", async () => {
    const { url } = await server(["qwen3:8b"]);
    const cfg = { ...nothing, ollama: { url } };
    saveConfig({ agents: cfg });
    expect(await linkAccount("ollama", { cfg, workDir: home })).toBe(true);
    expect(await linkAccount("lmstudio", { cfg, workDir: home })).toBe(false);
  });
});
