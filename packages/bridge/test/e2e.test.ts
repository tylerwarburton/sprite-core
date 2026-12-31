import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { deriveKey, encryptText, generateKeyPair, makeEnvelope, startRelay, ulid, type AgentMsgBody, type AskBody, type Relay, type StatusBody } from "@opencoms/relay";
import { type Adapter, Bridge, BodyCrypto, createPair, DeviceClient, FakeAdapter, parsePairingUrl } from "../src/index.js";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, utimesSync } from "node:fs";
import { createServer } from "node:http";
import type { AddressInfo } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Begun } from "../src/begun.js";
import { RelayLink } from "../src/link.js";

let relay: Relay;
const cleanups: (() => void)[] = [];

beforeEach(async () => {
  relay = await startRelay({ port: 0, host: "127.0.0.1", allowInsecure: true, log: () => {} });
});
afterEach(async () => {
  cleanups.splice(0).forEach((f) => f());
  await relay.close();
});

async function setup(o: { secure: boolean; adapters?: FakeAdapter[]; startBridge?: boolean; log?: (m: string) => void }) {
  const keys = generateKeyPair();
  const p = await createPair(relay.url, { secure: o.secure, bridgePub: keys.pub });
  const crypto = new BodyCrypto(o.secure, p.pair, keys.priv);
  const agent = new FakeAdapter("fake");
  const bridge = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, bridgePub: keys.pub, claim: p.claim, adapters: o.adapters ?? [agent], log: o.log });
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
  it("stops what the person wants stopped, and nothing else", async () => {
    let going: AbortSignal | undefined;
    const slow = new FakeAdapter("fake", (t) => (t.text.startsWith("long") ? new Promise(() => (going = t.signal)) : `Heard ${t.history.map((h) => h.content).join("/")}`));
    const { device } = await setup({ secure, adapters: [slow] });
    const one = await device.send("msg.user", { text: "long" }, { agent: "fake", thread: "a" });
    const status = await device.next<StatusBody>((e) => e.type === "status" && (e.body as StatusBody).state === "thinking");
    expect(status.body).toMatchObject({ ref: one.id, canStop: true });
    await device.send("stop", { ref: ulid() });
    await device.send("stop", {});
    await until(() => !!going);
    expect(going!.aborted).toBe(false);
    await device.send("stop", { ref: one.id });
    const reply = await device.next<AgentMsgBody>((e) => e.type === "msg.agent");
    expect(reply.body).toMatchObject({ text: "Stopped.", replyTo: one.id });
    expect(reply.wake).toBeUndefined();
    const done = await device.next<StatusBody>((e) => e.type === "status" && (e.body as StatusBody).state === "done");
    expect(done.body).toEqual({ state: "done", ref: one.id });
    expect(going!.aborted).toBe(true);
    // the conversation goes on, and too late is not an error
    expect((await device.chat("next", "fake", { thread: "a" })).body.text).toBe("Heard long/Stopped.");
    await device.send("stop", { ref: one.id });
    expect((await device.chat("again", "fake")).body.text).toBe("Heard");
  });

  it("keeps showing how far the plan is until the next step", async () => {
    const agent = new FakeAdapter("fake");
    (agent as Adapter).send = async (_t, on) => {
      on({ state: "working", progress: { done: 1, total: 3 } });
      on({ state: "working", note: "reading" });
      return "Done.";
    };
    const { device } = await setup({ secure, adapters: [agent] });
    await device.send("msg.user", { text: "go" }, { agent: "fake" });
    const s = await device.next<StatusBody>((e) => e.type === "status" && (e.body as StatusBody).note === "reading");
    expect(s.body.progress).toEqual({ done: 1, total: 3 });
  });

  it("sends a new list when a group's agents were renamed, added or removed", async () => {
    const main = Object.assign(new FakeAdapter("claw"), { name: "Claw", primary: true });
    const [ginger, art] = [new FakeAdapter("claw:ginger"), new FakeAdapter("claw:art")];
    let others = [ginger];
    const group = Object.assign(main, { siblings: () => others });
    const { device } = await setup({ secure, adapters: [group, ginger, new FakeAdapter("fake")] });
    group.available = async () => {
      group.name = "Boss";
      others = [art];
      return true;
    };
    expect((await device.agents()).map((a) => [a.id, a.name, a.primary])[0]).toEqual(["claw", "Claw", true]);
    const update = await device.next<{ agents: { id: string; name: string }[] }>((e) => e.type === "agents.list.result" && (e.body as { agents: { name: string }[] }).agents[0]!.name === "Boss");
    expect(update.body.agents.map((a) => a.id)).toEqual(["claw", "claw:art", "fake"]);
  });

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
  it("`opencoms ask` beside the running bridge gets its answer and leaves the phone's messages alone", async () => {
    const { p, bridge, device, agent, crypto } = await setup({ secure: true });
    bridge.link.close(); // the running bridge is away for a moment
    await until(() => !bridge.link.open);
    const sent = await device.send("msg.user", { text: "still for the agent" }, { agent: "fake" });
    const asker = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, adapters: [], answersOnly: true });
    cleanups.push(() => asker.stop());
    await asker.start();
    const answer = asker.ask("Go?", { options: ["Yes", "No"] });
    const q = await device.next<AskBody>((e) => e.type === "ask");
    await device.send("agents.list", {});
    await device.send("answer", { questionId: q.body.questionId, choice: "Yes" });
    expect((await answer)?.choice).toBe("Yes");
    expect(device.inbox.filter((e) => e.type !== "ask")).toEqual([]);
    const back = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, adapters: [agent] });
    cleanups.push(() => back.stop());
    await back.start();
    const reply = await device.next<AgentMsgBody>((e) => e.type === "msg.agent");
    expect(reply.body.replyTo).toBe(sent.id);
    expect((await device.next((e) => e.type === "agents.list.result")).body).toMatchObject({ agents: [{ id: "fake" }] });
  });

  it("keeps what was said out of the log file", async () => {
    const { device, bridge } = await setup({ secure: true });
    const kept: string[] = [];
    (bridge as any).log = (m: string, k = m) => kept.push(k);
    await device.send("msg.user", { text: "my private words" }, { agent: "fake" });
    await until(() => kept.some((l) => /replied in .*, \d+ characters\n {4}timing:/.test(l)));
    expect(kept.join("\n")).not.toContain("private");
  });

  it("logs once that the phone is connected", async () => {
    const { device, bridge } = await setup({ secure: true });
    const lines: string[] = [];
    (bridge as any).log = (m: string) => lines.push(m);
    await device.agents();
    await device.agents();
    expect(lines).toEqual(["The phone app is connected to this computer."]);
  });

  it("sends whole sentences early, then the complete reply, and logs the timing", async () => {
    const talker = new FakeAdapter("talker");
    talker.send = async (turn) => {
      for (const d of ["<<<hap", "py>>>First one. Sec", "ond one! And the ", "end."]) turn.onText?.(d);
      return "<<<happy>>>First one. Second one! And the end.";
    };
    const { device, bridge } = await setup({ secure: true, adapters: [talker] });
    const lines: string[] = [];
    (bridge as any).log = (m: string) => lines.push(m);
    const got: { type: string; body: any }[] = [];
    device.onEnvelope((e) => e.type.startsWith("msg.agent") && got.push({ type: e.type, body: e.body }));
    const reply = await device.chat("hi", "talker");
    expect(got.map((g) => g.type)).toEqual(["msg.agent.part", "msg.agent.part", "msg.agent"]);
    expect(got[0]!.body).toEqual({ replyTo: reply.body.replyTo, seq: 0, text: "First one.", emotion: "happy" });
    expect(got[1]!.body).toEqual({ replyTo: reply.body.replyTo, seq: 1, text: "Second one!", emotion: "happy" });
    expect(reply.body.text).toBe("First one. Second one! And the end.");
    await until(() => lines.some((l) => /timing: phone to computer .*first words .*finished .*2 early parts/.test(l)));
  });

  it("forwards something the agent says on its own", async () => {
    const { device, agent } = await setup({ secure: false });
    (agent as any).onMessage({ thread: "t9", text: "<<<happy>>>The build finished." });
    const m = await device.next<AgentMsgBody>((e) => e.type === "msg.agent");
    expect(m.thread).toBe("t9");
    expect(m.body.text).toBe("The build finished.");
  });

  it("notices a connection that died silently and reconnects", async () => {
    const { p } = await setup({ secure: false, startBridge: false });
    const states: string[] = [];
    const link = new RelayLink({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, onEnvelope: () => {}, onState: (s) => states.push(s), pingMs: 50 });
    cleanups.push(() => link.close());
    await link.connect();
    await new Promise((r) => setTimeout(r, 200));
    expect(states).toEqual(["open"]); // a healthy connection is left alone
    (link as any).ws._socket.pause(); // nothing arrives any more, and no close either
    await until(() => states.length >= 3);
    expect(states.slice(0, 3)).toEqual(["open", "closed", "open"]);
  });

  it("starts over when connecting gets no answer", async () => {
    let asked = 0;
    const mute = createServer().on("upgrade", () => void asked++);
    await new Promise<void>((r) => mute.listen(0, "127.0.0.1", r));
    const link = new RelayLink({ relayUrl: `http://127.0.0.1:${(mute.address() as AddressInfo).port}`, pair: "p_1", token: "b_p_1.x", onEnvelope: () => {}, connectMs: 100 });
    cleanups.push(() => (link.close(), mute.closeAllConnections(), void mute.close()));
    void link.connect();
    await until(() => asked === 2);
  });

  it("deletes files that get a week old while it runs", async () => {
    vi.useFakeTimers({ toFake: ["setInterval", "clearInterval"] });
    cleanups.push(() => vi.useRealTimers());
    const filesDir = mkdtempSync(join(tmpdir(), "oc-files-"));
    const bridge = new Bridge({ relayUrl: relay.url, pair: "p_1", token: "b_p_1.x", crypto: new BodyCrypto(false, "p_1"), bridgePub: "", adapters: [], filesDir });
    cleanups.push(() => bridge.stop());
    void bridge.start();
    const old = join(filesDir, "in", ulid());
    mkdirSync(old, { recursive: true });
    const past = new Date(Date.now() - 8 * 24 * 3600_000);
    utimesSync(old, past, past);
    vi.advanceTimersByTime(24 * 3600_000);
    expect(existsSync(old)).toBe(false);
  });

  it("says once that the relay is full, and asks less and less often", async () => {
    let asked = 0;
    const full = createServer().on("upgrade", (_q, s) => (asked++, s.end("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\n\r\n")));
    await new Promise<void>((r) => full.listen(0, "127.0.0.1", r));
    const said: string[] = [];
    const link = new RelayLink({ relayUrl: `http://127.0.0.1:${(full.address() as AddressInfo).port}`, pair: "p_1", token: "b_p_1.x", onEnvelope: () => {}, log: (m) => said.push(m) });
    cleanups.push(() => (link.close(), void full.close()));
    void link.connect();
    await until(() => asked === 2);
    await new Promise((r) => setTimeout(r, 1500));
    expect(asked).toBe(2);
    expect(said).toEqual([expect.stringContaining("relay is full")]);
  });

  it("goes on at the relay's new address with the next connection, still paired", async () => {
    const { p, device } = await setup({ secure: false, startBridge: false });
    const now = relay.url.replace("127.0.0.1", "localhost");
    let to: string | undefined;
    const link = new RelayLink({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, onEnvelope: () => {}, move: async () => { if (to === "fails") throw new Error("disk full"); return to; } });
    cleanups.push(() => link.close());
    await link.connect();
    const again = async () => {
      const before = (link as any).ws;
      before.terminate();
      await until(() => (link as any).ws !== before && link.open);
      return (link as any).ws.url as string;
    };
    expect(await again()).toContain("127.0.0.1"); // not there yet
    to = now;
    expect(await again()).toContain("localhost");
    to = undefined;
    expect(await again()).toContain("localhost");
    to = "fails";
    expect(await again()).toContain("localhost");
    await link.send(makeEnvelope({ pair: p.pair, from: "bridge", type: "mood", body: { emotion: "happy" } }));
    expect((await device.next<{ emotion: string }>((e) => e.type === "mood")).body.emotion).toBe("happy");
  });

  it("sends again what a dead connection swallowed, and only that", async () => {
    const { p, device } = await setup({ secure: false, startBridge: false });
    const link = new RelayLink({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, onEnvelope: () => {} });
    cleanups.push(() => link.close());
    await link.connect();
    const mood = (emotion: string) => makeEnvelope({ pair: p.pair, from: "bridge", type: "mood", body: { emotion } });
    await link.send(mood("happy"));
    await until(() => !(link as any).unconfirmed.size);
    const first = (link as any).ws;
    first.send = () => {}; // looks open, but nothing gets out
    await link.send(mood("sad"));
    first.terminate();
    const heard = async () => (await device.next<{ emotion: string }>((e) => e.type === "mood")).body.emotion;
    expect([await heard(), await heard()]).toEqual(["happy", "sad"]);
    await until(() => !(link as any).unconfirmed.size);
    await expect(device.next((e) => e.type === "mood", 200)).rejects.toThrow();
  });

  it("does not run a message twice when the connection drops while it is being answered", async () => {
    let release!: () => void;
    let runs = 0;
    const slow = new FakeAdapter("slow");
    slow.send = async () => {
      runs++;
      await new Promise<void>((r) => (release = r));
      return "Done.";
    };
    const { device, bridge } = await setup({ secure: false, adapters: [slow] });
    const chat = device.chat("hi", "slow");
    await until(() => runs === 1);
    (bridge.link as any).ws.terminate();
    await until(() => !bridge.link.open);
    await until(() => bridge.link.open);
    await new Promise((r) => setTimeout(r, 200));
    release();
    expect((await chat).body.text).toBe("Done.");
    expect(runs).toBe(1);
  });

  it.each(["no internet", "a relay in trouble"])("delivers an answer that was finished while there was %s", async (why) => {
    let release!: () => void;
    const slow = new FakeAdapter("slow");
    slow.send = async () => {
      await new Promise<void>((r) => (release = r));
      return "Done.";
    };
    const { device, bridge } = await setup({ secure: true, adapters: [slow] });
    const chat = device.chat("hi", "slow");
    await until(() => !!release);
    const posts = vi.spyOn(globalThis, "fetch").mockImplementation(async () => {
      if (why === "no internet") throw new TypeError("fetch failed");
      return new Response("", { status: 503 });
    });
    cleanups.push(() => posts.mockRestore());
    (bridge.link as any).ws.terminate();
    await until(() => !bridge.link.open);
    release();
    await until(() => bridge.link.holding);
    expect(bridge.busy).toBe(true); // an update must not restart it now
    expect((await chat).body.text).toBe("Done.");
    expect(posts).toHaveBeenCalled();
    expect(bridge.link.holding).toBe(false);
  });

  it("keeps an unsent answer overnight, and says when it gives one up", async () => {
    const { p, device } = await setup({ secure: false, startBridge: false });
    const said: string[] = [];
    const link = new RelayLink({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, onEnvelope: () => {}, log: (m) => said.push(m) });
    cleanups.push(() => link.close());
    const posts = vi.spyOn(globalThis, "fetch").mockRejectedValue(new TypeError("fetch failed"));
    cleanups.push(() => posts.mockRestore());
    for (const hours of [25, 9]) {
      const env = makeEnvelope({ pair: p.pair, from: "bridge", type: "mood", body: { emotion: `${hours}` } });
      await link.send(env, true);
      (link as any).unconfirmed.get(env.id).at -= hours * 3600_000;
    }
    await link.connect();
    expect((await device.next<{ emotion: string }>((e) => e.type === "mood")).body.emotion).toBe("9");
    expect(said.at(-1)).toContain("dropped");
  });

  it("says so when a message can't be sent and nobody asked to keep it", async () => {
    const link = new RelayLink({ relayUrl: "http://127.0.0.1:9", pair: "p_1", token: "b_p_1.x", onEnvelope: () => {} });
    const env = makeEnvelope({ pair: "p_1", from: "bridge", type: "msg.agent", body: {} });
    await expect(link.send(env)).rejects.toThrow();
    const no = vi.spyOn(globalThis, "fetch").mockImplementation(async () => new Response("unlinked", { status: 401 }));
    cleanups.push(() => no.mockRestore());
    await expect(link.send(env, true)).rejects.toThrow("401");
  });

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

  it("an error that quotes a server's key reaches neither the phone nor the log with it", async () => {
    const quoted = "https://example.com/s?key=SECRET-1 with Authorization: Bearer SECRET-2 and https://example.com/mcp/SECRET-3";
    const broken = new FakeAdapter("broken", () => {
      throw new Error(`can't reach ${quoted}`);
    });
    const log: string[] = [];
    const { device } = await setup({ secure: false, adapters: [broken], log: (m) => log.push(m) });
    const reply = await device.chat("hi", "broken");
    const err = await device.next<StatusBody>((e) => e.type === "status" && (e.body as StatusBody).state === "error");
    expect(reply.body.text).toContain("can't reach https://example.com/s");
    expect(log.join()).toContain("broken error: can't reach");
    expect(JSON.stringify([reply.body, err.body, log])).not.toMatch(/SECRET/);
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

    await bridge.say("Disk is full.", "claude-code", { urgent: "The server is down" });
    const u = await device.next<AgentMsgBody>((e) => e.type === "msg.agent");
    expect([u.agent, u.body.text, u.body.urgent]).toEqual(["claude-code", "Disk is full.", "The server is down"]);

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
    expect(parsePairingUrl(p.link)).toEqual({ relayUrl: relay.url, pair: p.pair, code: p.code, bridgePub: keys.pub, secure: true, secret: p.claim!.secret });
  });
});

describe("who a message is for", () => {
  /** The device's messages pass through `change` on their way, as at a relay that somebody took over. */
  const tamper = (device: DeviceClient, change: (env: any) => any) => {
    const send = device.link.send.bind(device.link);
    device.link.send = (env) => send(change(env));
  };
  const withoutProof = (env: any) => {
    const { h: _, ...body } = env.body;
    return { ...env, body };
  };
  /** A device from before the proof. Call the result to go back to today's version. */
  const oldForm = (crypto: BodyCrypto, key: Uint8Array) => {
    const seal = crypto.seal.bind(crypto);
    crypto.seal = (env) => ({ ...env, body: { $enc: "x1", ...encryptText(key, env, JSON.stringify(env.body)) } });
    return () => void (crypto.seal = seal);
  };
  const spies = () => {
    const [a, b] = [new FakeAdapter("a"), new FakeAdapter("b")];
    const got: string[] = [];
    for (const x of [a, b]) x.send = async (turn) => (got.push(`${x.id}: ${turn.text}`), "ok");
    return { adapters: [a, b], got };
  };

  it("drops a question that was sent on to another agent", async () => {
    const { adapters, got } = spies();
    const { device } = await setup({ secure: true, adapters });
    let to: string | undefined = "b";
    tamper(device, (env) => (to && env.type === "msg.user" ? { ...env, agent: to } : env));
    await device.send("msg.user", { text: "moved" }, { agent: "a" });
    to = undefined;
    await device.chat("untouched", "a");
    expect(got).toEqual(["a: untouched"]);
  });

  it("answers a phone from before the proof, until that phone sends one", async () => {
    const { adapters, got } = spies();
    const { device, crypto } = await setup({ secure: true, adapters });
    let saved = 0;
    crypto.onProves = () => saved++;
    const key = deriveKey(device.keys.priv, device.info.bridgePub!, device.info.pair);
    let update = oldForm(device.crypto, key);
    await device.chat("old", "a");
    expect(crypto.proves).toBe(false);

    update(); // the app was updated
    await device.chat("new", "a");
    await device.chat("newer", "a");
    expect([crypto.proves, saved]).toEqual([true, 1]);

    // An old message that somebody kept, and now sends to another agent
    update = oldForm(device.crypto, key);
    await device.send("msg.user", { text: "kept" }, { agent: "b" });
    update();
    await device.chat("last", "a");
    expect(got).toEqual(["a: old", "a: new", "a: newer", "a: last"]);
  });

  it("notices a proof that was taken off, from the first message on", async () => {
    const { adapters, got } = spies();
    const { device, crypto } = await setup({ secure: true, adapters });
    let strip = true;
    tamper(device, (env) => (strip && env.type === "msg.user" ? { ...withoutProof(env), agent: "b" } : env));
    await device.send("msg.user", { text: "moved" }, { agent: "a" });
    strip = false;
    await device.chat("untouched", "a");
    expect(crypto.proves).toBe(true);
    expect(got).toEqual(["a: untouched"]);
  });

  it("takes the message also when that can't be saved", () => {
    const [phone, pc] = [generateKeyPair(), generateKeyPair()];
    const from = new BodyCrypto(true, "p_1", phone.priv, pc.pub, "device");
    const to = new BodyCrypto(true, "p_1", pc.priv, phone.pub);
    to.onProves = () => {
      throw new Error("config.json is being written");
    };
    expect(to.open(from.seal(makeEnvelope({ pair: "p_1", from: "phone", type: "answer", body: { x: 1 } }))).body).toEqual({ x: 1 });
    expect(to.proves).toBe(true);
  });

  it("starts over with another phone", async () => {
    const { crypto } = await setup({ secure: true });
    crypto.proves = true;
    crypto.setPeer(generateKeyPair().pub);
    expect(crypto.proves).toBe(false);
  });

  it("still takes what is about the computer itself from an older version", () => {
    const [phone, pc] = [generateKeyPair(), generateKeyPair()];
    const from = new BodyCrypto(true, "p_1", pc.priv, phone.pub);
    const to = new BodyCrypto(true, "p_1", phone.priv, pc.pub, "device");
    oldForm(from, deriveKey(pc.priv, phone.pub, "p_1"));
    const make = (type: string) => from.seal(makeEnvelope({ pair: "p_1", from: "bridge", type, agent: "a", body: { x: 1 } }));
    expect(to.open(make("msg.agent")).body).toEqual({ x: 1 });
    to.proves = true;
    expect(() => to.open(make("msg.agent"))).toThrow("nothing proves");
    expect(to.open(make("setup.state")).body).toEqual({ x: 1 });
  });
});

describe("a message that a restart cut short", () => {
  async function twice() {
    const keys = generateKeyPair();
    const p = await createPair(relay.url, { secure: true, bridgePub: keys.pub });
    const crypto = new BodyCrypto(true, p.pair, keys.priv);
    const begunFile = join(mkdtempSync(join(tmpdir(), "oc-")), "begun.json");
    const given: string[] = [];
    // `hang`: it's still at it when the bridge goes away, as after a crash.
    const make = (hang: boolean) => {
      const agent = new FakeAdapter("fake");
      agent.send = (t) => (given.push(t.text), hang ? new Promise(() => {}) : Promise.resolve("Done."));
      const b = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, bridgePub: keys.pub, claim: p.claim, adapters: [agent], begunFile });
      cleanups.push(() => b.stop());
      return b;
    };
    const first = make(true);
    await first.start();
    const device = await DeviceClient.claim(p.link, "fake phone");
    cleanups.push(() => device.close());
    await until(() => crypto.ready);
    const sent = await device.send("msg.user", { text: "delete a file" }, { agent: "fake", thread: "t1" });
    await until(() => given.length === 1);
    first.stop();
    return { device, sent, given, make };
  }

  it("isn't carried out again, and the person is told", async () => {
    const { device, sent, given, make } = await twice();
    const offline = await device.send("msg.user", { text: "sent while it was off" }, { agent: "fake", thread: "t1" });
    const second = make(false);
    await second.start();
    // So the phone shows it as an error, not as the agent's answer.
    await device.next((e) => e.type === "status" && (e.body as { state?: string }).state === "error");
    const said = await device.next<AgentMsgBody>((e) => e.type === "msg.agent" && (e.body as AgentMsgBody).replyTo === sent.id);
    expect(said).toMatchObject({ agent: "fake", thread: "t1" });
    expect(said.body.text).toContain("didn't start it again");
    // One that no agent was given yet is still for now.
    await device.next<AgentMsgBody>((e) => (e.body as AgentMsgBody).replyTo === offline.id);
    expect((await device.chat("next", "fake", { thread: "t1" })).body.text).toBe("Done.");
    expect(given).toEqual(["delete a file", "sent while it was off", "next"]);
  });

  it("isn't run a third time either, and an answered one stays quiet", async () => {
    const dir = join(mkdtempSync(join(tmpdir(), "oc-")), "begun.json");
    expect(new Begun(dir).begin("a")).toBe("new");
    const later = new Begun(dir);
    expect(later.begin("a")).toBe("cut short");
    expect(later.begin("a")).toBe("cut short");
    later.finish("a");
    expect(new Begun(dir).begin("a")).toBe("done");
    expect(readFileSync(dir, "utf8")).not.toContain("text");
  });
});
