import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { generateKeyPair, makeEnvelope, startRelay, type AgentMsgBody, type AskBody, type Relay, type StatusBody } from "@opencoms/relay";
import { Bridge, BodyCrypto, createPair, DeviceClient, FakeAdapter, parsePairingUrl } from "../src/index.js";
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

async function setup(o: { secure: boolean; adapters?: FakeAdapter[]; startBridge?: boolean }) {
  const keys = generateKeyPair();
  const p = await createPair(relay.url, { secure: o.secure, bridgePub: keys.pub });
  const crypto = new BodyCrypto(o.secure, p.pair, keys.priv);
  const agent = new FakeAdapter("fake");
  const bridge = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, bridgePub: keys.pub, claim: p.claim, adapters: o.adapters ?? [agent] });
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
