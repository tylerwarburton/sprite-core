import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { generateKeyPair, startRelay, type AgentMsgBody, type AskBody, type Relay, type StatusBody } from "@opencoms/relay";
import { Bridge, BodyCrypto, createPair, DeviceClient, FakeAdapter, parsePairingUrl } from "../src/index.js";

let relay: Relay;
const cleanups: (() => void)[] = [];

beforeEach(async () => {
  relay = await startRelay({ port: 0, host: "127.0.0.1", allowInsecure: true, log: () => {} });
});
afterEach(async () => {
  cleanups.splice(0).forEach((f) => f());
  await relay.close();
});

async function setup(o: { secure: boolean; adapters?: FakeAdapter[]; startBridge?: boolean }) {
  const keys = generateKeyPair();
  const p = await createPair(relay.url, { secure: o.secure, bridgePub: keys.pub });
  const crypto = new BodyCrypto(o.secure, p.pair, keys.priv);
  const agent = new FakeAdapter("fake");
  const bridge = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, adapters: o.adapters ?? [agent] });
  cleanups.push(() => bridge.stop());
  if (o.startBridge !== false) await bridge.start();
  const device = await DeviceClient.claim(p.link, "fake phone");
  cleanups.push(() => device.close());
  if (o.startBridge !== false) await until(() => crypto.ready);
  return { p, bridge, device, agent, crypto };
}

async function until(f: () => boolean, ms = 3000) {
  const end = Date.now() + ms;
  while (!f()) {
    if (Date.now() > end) throw new Error("condition not met");
    await new Promise((r) => setTimeout(r, 20));
  }
}

describe.each([false, true])("fake device <-> relay <-> bridge <-> fake agent (e2e=%s)", (secure) => {
  it("lists agents, acks within 1 s, and returns a parsed reply", async () => {
    const { device, agent } = await setup({ secure });
    expect((await device.agents()).map((a) => a.id)).toEqual(["fake"]);

    const t0 = Date.now();
    const sent = await device.send("msg.user", { text: "turn on the lights" }, { agent: "fake", thread: "t1" });
    const ack = await device.next<StatusBody>((e) => e.type === "status" && (e.body as StatusBody).state === "received");
    expect(Date.now() - t0).toBeLessThan(1000);
    expect(ack.agent).toBe("fake");

    const reply = await device.next<AgentMsgBody>((e) => e.type === "msg.agent");
    expect(reply.body.replyTo).toBe(sent.id);
    expect(reply.body.segments).toEqual([
      { text: "Got it: turn on the lights.", emotion: "happy" },
      { text: "Turn 1.", emotion: "focused" },
    ]);
    expect(reply.body.text).not.toContain("<<<");
    expect(reply.body.summary).toBe("Got it: turn on the lights.");
    expect(agent.turns[0]!.system).toContain("smartwatch");
  });

  it("keeps per-thread history", async () => {
    const { device, agent } = await setup({ secure });
    await device.chat("one", "fake", { thread: "a" });
    const r = await device.chat("two", "fake", { thread: "a" });
    await device.chat("other", "fake", { thread: "b" });
    expect(r.body.segments[1]!.text).toBe("Turn 2.");
    expect(agent.turns[1]!.history.map((h) => h.content)).toEqual(["one", "Got it: one. Turn 1."]);
    expect(agent.turns[2]!.history).toEqual([]);
  });
});

describe("bridge behaviour", () => {
  it("relay holds messages while the bridge is offline and delivers on connect", async () => {
    const { device, bridge } = await setup({ secure: false, startBridge: false });
    const sent = await device.send("msg.user", { text: "queued hello" }, { agent: "fake" });
    await bridge.start();
    const reply = await device.next<AgentMsgBody>((e) => e.type === "msg.agent");
    expect(reply.body.replyTo).toBe(sent.id);
  });

  it("reports agent errors as a status and a readable message", async () => {
    const broken = new FakeAdapter("broken", () => {
      throw new Error("API key rejected");
    });
    const { device } = await setup({ secure: false, adapters: [broken] });
    const reply = await device.chat("hi", "broken");
    expect(reply.body.text).toContain("API key rejected");
    expect(reply.body.segments[0]!.emotion).toBe("sad");
    const err = await device.next<StatusBody>((e) => e.type === "status" && (e.body as StatusBody).state === "error");
    expect(err.body.note).toContain("API key rejected");
  });

  it("unknown agent gets a friendly error", async () => {
    const { device } = await setup({ secure: false });
    const reply = await device.chat("hi", "nope");
    expect(reply.body.text).toContain(`"nope" isn't set up`);
  });

  it("say and ask reach the device; answers come back", async () => {
    const { device, bridge } = await setup({ secure: true });
    await bridge.say("<<<surprised>>>Your build is done.");
    const m = await device.next<AgentMsgBody>((e) => e.type === "msg.agent");
    expect(m.body.segments[0]).toEqual({ text: "Your build is done.", emotion: "surprised" });

    device.onEnvelope((e) => {
      if (e.type === "ask") void device.send("answer", { questionId: (e.body as AskBody).questionId, choice: "Yes" });
    });
    expect(await bridge.ask("Deploy?", { options: ["Yes", "No"], timeoutMs: 3000 })).toMatchObject({ choice: "Yes" });
  });

  it("secure pairing: relay only ever sees ciphertext", async () => {
    const seen: unknown[] = [];
    const orig = relay.hub.deliver.bind(relay.hub);
    relay.hub.deliver = (pair, side, env) => {
      seen.push(env.body);
      return orig(pair, side, env);
    };
    const { device } = await setup({ secure: true });
    await device.chat("my secret plan", "fake");
    const leaked = seen.filter((b) => JSON.stringify(b).includes("secret plan"));
    expect(leaked).toEqual([]);
    expect(seen.some((b) => (b as { $enc?: string })?.$enc === "x1")).toBe(true);
  });

  it("secure bridge drops plaintext from a device", async () => {
    const { device, agent } = await setup({ secure: true });
    device.crypto.secure = false; // misbehaving client
    await device.send("msg.user", { text: "plain" }, { agent: "fake" });
    await new Promise((r) => setTimeout(r, 300));
    expect(agent.turns).toHaveLength(0);
  });

  it("pairing link round-trips", async () => {
    const keys = generateKeyPair();
    const p = await createPair(relay.url, { secure: true, bridgePub: keys.pub });
    expect(parsePairingUrl(p.link)).toEqual({ relayUrl: relay.url, pair: p.pair, code: p.code, bridgePub: keys.pub, secure: true });
  });
});
