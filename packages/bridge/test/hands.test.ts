import { afterEach, beforeEach, expect, it } from "vitest";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { mkdtempSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import Ajv2020 from "ajv/dist/2020.js";
import { generateKeyPair, startRelay, type Envelope, type Relay } from "@opencoms/relay";
import { type Adapter, type AgentTurn, BodyCrypto, Bridge, createPair, DeviceClient, FakeAdapter } from "../src/index.js";
import { Hands, type HandsAddress, readAnswer } from "../src/hands.js";

const schema = JSON.parse(readFileSync(fileURLToPath(new URL("../../protocol/schema/envelope.schema.json", import.meta.url)), "utf8"));
const valid = new (Ajv2020 as unknown as typeof Ajv2020.default)({ strict: false }).compile(schema);

let relay: Relay;
const cleanups: (() => unknown)[] = [];
beforeEach(async () => {
  relay = await startRelay({ port: 0, host: "127.0.0.1", allowInsecure: true, log: () => {} });
});
afterEach(async () => {
  for (const f of cleanups.splice(0).reverse()) await f();
  await relay.close();
});

/** Calls one tool, as the agent's own program does. */
async function use(at: HandsAddress, name: string, args: Record<string, unknown> = {}) {
  const c = new Client({ name: "agent", version: "1" });
  await c.connect(new StreamableHTTPClientTransport(new URL(at.url), { requestInit: { headers: { Authorization: `Bearer ${at.key}` } } }));
  const r = (await c.callTool({ name, arguments: args })) as { isError?: boolean; content: { text: string }[] };
  await c.close();
  return { error: !!r.isError, text: r.content[0]!.text };
}

/** An agent that does what `act` says while it answers. */
async function setup(act: (a: Adapter, t: AgentTurn) => Promise<string>, secure = true) {
  const keys = generateKeyPair();
  const p = await createPair(relay.url, { secure, bridgePub: keys.pub });
  const crypto = new BodyCrypto(secure, p.pair, keys.priv);
  const turns: AgentTurn[] = [];
  const agent: Adapter = Object.assign(new FakeAdapter("claude"), { usesDevice: true as const });
  agent.send = (t) => (turns.push(t), act(agent, t));
  const kept: Record<string, boolean> = {};
  const bridge = new Bridge({
    relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, bridgePub: keys.pub, claim: p.claim, adapters: [agent, new FakeAdapter("other")], filesDir: mkdtempSync(join(tmpdir(), "hands-")),
    deviceWaitMs: 300, hands: { get: (id) => !!kept[id], set: (id, on) => void (kept[id] = on) },
  });
  cleanups.push(() => bridge.stop());
  await bridge.start();
  const phone = await DeviceClient.claim(p.link, "fake phone");
  cleanups.push(() => phone.close());
  while (secure && !crypto.ready) await new Promise((r) => setTimeout(r, 10));
  const did: Envelope[] = [];
  const answers = (body: object | undefined) => phone.onEnvelope((e) => {
    if (e.type !== "device.do") return;
    did.push(e);
    if (body) void phone.send("device.did", { ref: e.id, ...body });
  });
  const say = async (can?: string[]) => {
    const sent = await phone.send("msg.user", { text: "go", shows: ["markdown", "reply", "timer", "geo"], device: "phone", ...(can ? { can } : {}) }, { agent: "claude", thread: "t" });
    const reply = await phone.next<{ text: string }>((e) => e.type === "msg.agent");
    return { id: sent.id, text: reply.body.text };
  };
  return { agent, phone, say, answers, did, kept, turns };
}

const timer = async (a: Adapter) => {
  const at = a.hands?.();
  return at ? (await use(at, "start_timer", { seconds: 600, label: "Pasta" })).text : "no tools";
};

it("does what the agent asks on the device, and tells the agent what became of it", async () => {
  const { say, answers, did, agent, phone } = await setup(timer);
  answers({ state: "done" });
  expect((await phone.agents()).map((a) => a.usesDevice)).toEqual([true, undefined]);
  const { id, text } = await say(["timer"]);
  expect(text).toBe("Done.");
  expect(did).toHaveLength(1);
  expect(did[0]).toMatchObject({ agent: "claude", thread: "t", body: { ref: id, action: "timer", seconds: 600, label: "Pasta" } });
  expect(valid(did[0]), JSON.stringify(valid.errors)).toBe(true);
  // the answer is out, so nobody is asking for anything any more
  expect((await use(agent.hands!()!, "start_timer", { seconds: 5 })).text).toContain("only do this while you answer");
  expect(did).toHaveLength(1);
});

it("offers nothing until the person allows it, and nothing again when they take it back", async () => {
  const { say, agent, kept, turns } = await setup(timer);
  expect((await say()).text).toBe("no tools");
  expect(agent.hands!()).toBeUndefined();
  await say(["look"]);
  expect(kept).toEqual({ claude: true });
  await say();
  expect(kept).toEqual({ claude: false });
  expect(agent.hands!()).toBeUndefined();
  // buttons for what the tools do are only for an agent without them
  expect(turns.map((t) => t.system.includes("(timer:"))).toEqual([true, false, true]);
});

it("fills in the page to add a connection, and never a key", async () => {
  let input: Record<string, unknown> = { url: "https://mcp.example.com/mcp", name: "notes", key: "secret" };
  const { say, answers, did } = await setup(async (a) => (await use(a.hands!()!, "add_connection", input)).text);
  answers({ state: "waiting" });
  expect((await say(["open"])).text).toContain("press the last button");
  expect(did[0]!.body).toEqual({ ref: expect.any(String), action: "open", page: "connect", url: "https://mcp.example.com/mcp", name: "notes" });
  expect(valid(did[0]), JSON.stringify(valid.errors)).toBe(true);
  input = { name: "notes" };
  await say(["open"]);
  expect(did[1]!.body).toEqual({ ref: expect.any(String), action: "open", page: "connect" });
  input = { url: "file:///bin/sh" };
  await say(["open"]);
  expect(did).toHaveLength(2);
});

it("knows that an older app opened the page empty", async () => {
  const { say, answers } = await setup(async (a) => (await use(a.hands!()!, "add_connection", { url: "https://mcp.example.com/mcp" })).text);
  answers({ state: "done" });
  expect((await say(["open"])).text).toContain("Tell them the name and address");
});

it("starts a new chat once the reply is out", async () => {
  const { say, phone, did, turns } = await setup(async (a) => (await use(a.hands!()!, "start_new_chat")).text);
  const order: string[] = [];
  phone.onEnvelope((e) => void (["msg.agent", "thread.new.result"].includes(e.type) && order.push(e.type)));
  const fresh = phone.next<{ thread: string }>((e) => e.type === "thread.new.result");
  expect((await say(["timer"])).text).toBe("Done.");
  const { thread } = (await fresh).body;
  expect(order).toEqual(["msg.agent", "thread.new.result"]);
  await say(["timer"]);
  expect(turns.map((t) => t.thread)).toEqual(["t", thread]);
  expect(turns[1]!.history).toEqual([]);
  expect(did, "nothing for the device to do").toHaveLength(0);
});

it("never uses an unencrypted pairing", async () => {
  const { say, phone } = await setup(timer, false);
  expect((await say(["timer"])).text).toBe("no tools");
  expect((await phone.agents())[0]!.usesDevice).toBeUndefined();
});

it("doesn't claim what it doesn't know", async () => {
  const { say, answers, did } = await setup(timer);
  expect((await say(["look"])).text).toContain("can't do that");
  expect(did).toHaveLength(0);
  expect((await say(["timer"])).text).toContain("didn't answer");
  answers({ state: "waiting" });
  expect((await say(["timer"])).text).toContain("don't say it is done");
});

it("shows the agent what the device knows about itself", async () => {
  const { say, answers } = await setup(async (a) => (await use(a.hands!()!, "look_at_device")).text);
  answers({ state: "done", look: { device: "phone", battery: 64, alarm: Date.UTC(2027, 0, 5, 12, 30), zone: "America/New_York", app: "bank" } });
  const { text } = await say(["look"]);
  expect(text).toContain('"battery":64');
  expect(text).toMatch(/Jan 5, 2027, 7:30/);
  expect(text).not.toContain("bank");
  expect(readAnswer({ state: "hacked", look: 5 })).toEqual({ state: "cant" });
});

it("takes only what the device can be asked for", async () => {
  const seen: unknown[] = [];
  const hands = new Hands(async (agent, a) => (seen.push([agent, a]), { state: "done" }));
  await hands.start();
  cleanups.push(() => hands.stop());
  const at = hands.for("claude")!;
  for (const [tool, args] of [
    ["start_timer", { seconds: 0 }], ["set_alarm", { time: "7 PM" }], ["open_page", { page: "https://example.com" }],
    ["write_text", { text: "hi", to: "*#06#" }], ["add_event", { title: "x", start: "tomorrow" }],
    ["play_music", { press: "stop" }], ["set_volume", { percent: 140 }], ["do_not_disturb", { on: "yes" }],
  ] as const) expect((await use(at, tool, args)).error, tool).toBe(true);
  expect(seen).toEqual([]);
  await use(hands.for("codex")!, "open_page", { page: "wifi" });
  await use(at, "play_music", { press: "play", find: "jazz" });
  await use(at, "play_music", { press: "pause", find: "jazz" });
  await use(at, "do_not_disturb", { on: true });
  expect(seen).toEqual([
    ["codex", { action: "open", page: "wifi" }], ["claude", { action: "music", press: "play", find: "jazz" }],
    ["claude", { action: "music", press: "pause" }], ["claude", { action: "quiet", on: true }],
  ]);
  // without the key, with a wrong one, and from a web page
  const status = async (headers: Record<string, string>) => (await fetch(at.url, { method: "POST", headers })).status;
  expect(await status({})).toBe(401);
  expect(await status({ authorization: "Bearer x" })).toBe(401);
  expect(await status({ authorization: `Bearer ${at.key}`, origin: "https://example.com" })).toBe(401);
});
