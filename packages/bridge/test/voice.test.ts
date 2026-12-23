import { afterEach, describe, expect, it, vi } from "vitest";
import { readFileSync, readdirSync } from "node:fs";
import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import { fileURLToPath } from "node:url";
import Ajv2020 from "ajv/dist/2020.js";
import { generateKeyPair, makeEnvelope, startRelay, type Envelope } from "@opencoms/relay";
import { Bridge, BodyCrypto, createPair, DeviceClient, FakeAdapter, VoiceHost } from "../src/index.js";
import { parseVoiceGet, type VoiceState } from "../src/voice.js";
// @ts-expect-error plain JavaScript, no types
import { createHandler } from "../../../integrations/openclaw-voice/index.js";

const protocol = (p: string) => fileURLToPath(new URL(`../../protocol/${p}`, import.meta.url));
const validate = new (Ajv2020 as unknown as typeof Ajv2020.default)({ strict: false }).compile(JSON.parse(readFileSync(protocol("schema/envelope.schema.json"), "utf8")));
const valid = (s: VoiceState) => validate(makeEnvelope({ pair: "p_dev", from: "bridge", type: "voice.state", body: s }));

const KEY = "sk_secret_value";
const cleanups: (() => unknown)[] = [];
afterEach(async () => {
  for (const f of cleanups.splice(0).reverse()) await f();
});

/** The real plugin route behind a gateway-like sign-in, with a stand-in for ElevenLabs. */
async function gateway(env: Record<string, string> = { ELEVENLABS_API_KEY: KEY }) {
  let n = 0;
  const handler = createHandler({
    env,
    fetchImpl: async (url: string) => (url.includes("/v2/voices") ? Response.json({ voices: [{ voice_id: "v1", name: "Darian" }] }) : Response.json({ token: `pass_${++n}` })),
  });
  const server: Server = createServer((req, res) => {
    if (req.headers.authorization !== "Bearer gw") return void res.writeHead(401).end("{}");
    if (req.url !== "/opencoms/voice") return void res.writeHead(404).end("{}");
    void handler(req, res);
  });
  await new Promise<void>((r) => server.listen(0, "127.0.0.1", r));
  cleanups.push(() => new Promise((r) => server.close(r)));
  return `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
}

describe("speech passes", () => {
  it("fetches passes and voices from the server, in the agreed format", async () => {
    const h = new VoiceHost({ allowed: () => true, openclaw: { url: await gateway(), token: "gw" } });
    const s = await h.get("r1", { listen: 1, speak: 3, voices: true });
    expect(s).toMatchObject({ ref: "r1", available: true, expiresIn: 900, voices: [{ id: "v1", name: "Darian" }] });
    expect(s.listen).toHaveLength(1);
    expect(s.speak).toHaveLength(3);
    expect(JSON.stringify(s)).not.toContain(KEY);
    expect(valid(s), JSON.stringify(validate.errors)).toBe(true);
  });

  it("says when there is nothing to use", async () => {
    const url = await gateway({});
    expect(await new VoiceHost({ allowed: () => true, openclaw: { url, token: "gw" } }).get("r", { speak: 1 })).toEqual({ ref: "r", available: false });
    vi.stubEnv("OPENCLAW_GATEWAY_URL", undefined);
    vi.stubEnv("OPENCLAW_GATEWAY_TOKEN", undefined);
    cleanups.push(() => vi.unstubAllEnvs());
    expect(await new VoiceHost({ allowed: () => true }).get("r", { speak: 1 })).toEqual({ ref: "r", available: false });
  });

  it("explains a passing problem without calling the voices gone", async () => {
    const url = await gateway();
    const wrong = await new VoiceHost({ allowed: () => true, openclaw: { url, token: "old" } }).get("r", { speak: 1 });
    expect(wrong).toMatchObject({ available: true, note: expect.stringContaining("401") });
    const down = await new VoiceHost({ allowed: () => true, openclaw: { url: "http://127.0.0.1:1", token: "gw" } }).get("r", { speak: 1 });
    expect(down).toMatchObject({ available: true, note: expect.stringContaining("couldn't reach") });
    expect(valid(wrong) && valid(down)).toBe(true);
  });

  it("asks nothing for a phone that hasn't proved itself, or too often", async () => {
    const fetchImpl = vi.fn(async () => Response.json({ speak: ["p"], expiresIn: 900 }));
    const openclaw = { url: "http://gw", token: "gw" };
    expect((await new VoiceHost({ allowed: () => false, openclaw, fetchImpl }).get("r", { speak: 1 })).available).toBe(false);
    expect(fetchImpl).not.toHaveBeenCalled();
    const h = new VoiceHost({ allowed: () => true, openclaw, fetchImpl, now: () => 1 });
    for (let i = 0; i < 40; i++) await h.get("r", { speak: 1 });
    expect(fetchImpl).toHaveBeenCalledTimes(30);
  });

  it("agrees with the protocol's fixtures on what may be asked", () => {
    for (const dir of ["valid", "invalid"])
      for (const f of readdirSync(protocol(`fixtures/${dir}`)).filter((x) => x.startsWith("voice-get"))) {
        const body = (JSON.parse(readFileSync(protocol(`fixtures/${dir}/${f}`), "utf8")) as Envelope).body;
        expect(parseVoiceGet(body) !== null, f).toBe(dir === "valid");
      }
    for (const b of [null, [], "x", { speak: 1.5 }, { voices: 1 }]) expect(parseVoiceGet(b)).toBeNull();
  });

  it("reach a paired phone over the encrypted relay, and nobody else", async () => {
    const relay = await startRelay({ port: 0, host: "127.0.0.1", allowInsecure: true, log: () => {} });
    cleanups.push(() => relay.close());
    const voice = new VoiceHost({ allowed: () => true, openclaw: { url: await gateway(), token: "gw" } });
    const pair = async (secure: boolean) => {
      const keys = generateKeyPair();
      const p = await createPair(relay.url, { secure, bridgePub: keys.pub });
      const bridge = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto: new BodyCrypto(secure, p.pair, keys.priv), bridgePub: keys.pub, claim: p.claim, adapters: [new FakeAdapter("fake")], voice });
      cleanups.push(() => bridge.stop());
      await bridge.start();
      const d = await DeviceClient.claim(p.link, "phone");
      cleanups.push(() => d.close());
      return d;
    };
    const seen: string[] = [];
    const accept = relay.hub.accept.bind(relay.hub);
    relay.hub.accept = (p, side, env) => (seen.push(JSON.stringify(env)), accept(p, side, env));

    const d = await pair(true);
    const asked = await d.send("voice.get", { listen: 1, speak: 1 });
    const state = (await d.next<VoiceState>((e) => e.type === "voice.state")).body;
    expect(state).toMatchObject({ ref: asked.id, available: true });
    expect(seen.join()).not.toContain(state.speak![0]);

    d.from = "watch";
    await d.send("voice.get", { speak: 1 });
    await expect(d.next((e) => e.type === "voice.state", 300)).rejects.toThrow();

    const open = await pair(false);
    await open.send("voice.get", { speak: 1 });
    await expect(open.next((e) => e.type === "voice.state", 300)).rejects.toThrow();
  });
});
