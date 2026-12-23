import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import Ajv2020 from "ajv/dist/2020.js";
import { generateKeyPair, startRelay, type Envelope, type Relay } from "@opencoms/relay";
import { BodyCrypto, Bridge, createPair, DeviceClient, FakeAdapter } from "../src/index.js";

// Every envelope the bridge and relay emit on the device link must satisfy
// packages/protocol/schema/envelope.schema.json (the W0 contract).
const schema = JSON.parse(readFileSync(fileURLToPath(new URL("../../protocol/schema/envelope.schema.json", import.meta.url)), "utf8"));
const validate = new (Ajv2020 as unknown as typeof Ajv2020.default)({ strict: false }).compile(schema);

let relay: Relay;
const seen: { side: string; env: Envelope }[] = [];
beforeAll(async () => {
  relay = await startRelay({ port: 0, host: "127.0.0.1", allowInsecure: true, log: () => {} });
  const orig = relay.hub.deliver.bind(relay.hub);
  relay.hub.deliver = (pair, side, env) => {
    seen.push({ side, env });
    return orig(pair, side, env);
  };
});
afterAll(async () => relay.close());

describe.each([false, true])("protocol schema parity (e2e=%s)", (secure) => {
  it("all routed envelopes validate", async () => {
    seen.length = 0;
    const keys = generateKeyPair();
    const p = await createPair(relay.url, { secure, bridgePub: keys.pub });
    const crypto = new BodyCrypto(secure, p.pair, keys.priv);
    const talker = new FakeAdapter("talker");
    talker.send = async (turn) => {
      turn.onText?.("<<<very-happy>>>One. Two");
      return "<<<very-happy>>>One. Two";
    };
    const bridge = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, bridgePub: keys.pub, claim: p.claim, adapters: [new FakeAdapter("echo"), talker] });
    await bridge.start();
    const device = await DeviceClient.claim(p.link, "phone");
    while (!crypto.ready) await new Promise((r) => setTimeout(r, 10));
    await device.agents();
    await device.chat("hello", "echo", { thread: "t1" });
    await device.chat("hello", "talker");
    expect(seen.map(({ env }) => env.type)).toContain("msg.agent.part");
    await device.send("thread.new", { agent: "echo" });
    await device.next((e) => e.type === "thread.new.result");
    await bridge.say("<<<very-happy>>>Done.");
    await device.next((e) => e.type === "msg.agent");
    const bad = seen.map(({ env }) => ({ type: env.type, ok: validate(env), errors: validate.errors })).filter((r) => !r.ok);
    expect(bad).toEqual([]);
    expect(seen.length).toBeGreaterThan(6);
    bridge.stop();
    device.close();
  });
});
