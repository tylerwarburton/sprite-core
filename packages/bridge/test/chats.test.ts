import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { generateKeyPair, startRelay, type AgentMsgBody, type Relay } from "@opencoms/relay";
import { type Adapter, Bridge, BodyCrypto, createPair, DeviceClient, FakeAdapter } from "../src/index.js";
import { Chats, wantsNewChat } from "../src/chats.js";

const words = JSON.parse(readFileSync(new URL("../../protocol/fixtures/new-chat.json", import.meta.url), "utf8")) as { yes: string[]; no: string[] };

describe("asking for a new chat", () => {
  it.each(words.yes)("hears it in: %s", (s) => expect(wantsNewChat(s)).toBe(true));
  it.each(words.no)("leaves to the agent: %s", (s) => expect(wantsNewChat(s)).toBe(false));
});

describe("a new chat", () => {
  let relay: Relay;
  const cleanups: (() => void)[] = [];
  beforeEach(async () => void (relay = await startRelay({ port: 0, host: "127.0.0.1", allowInsecure: true, log: () => {} })));
  afterEach(async () => {
    cleanups.splice(0).forEach((f) => f());
    await relay.close();
  });

  async function setup(adapters: Adapter[]) {
    const keys = generateKeyPair();
    const p = await createPair(relay.url, { secure: true, bridgePub: keys.pub });
    const crypto = new BodyCrypto(true, p.pair, keys.priv);
    const chatsFile = join(mkdtempSync(join(tmpdir(), "oc-")), "chats.json");
    const make = async () => {
      const b = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, bridgePub: keys.pub, claim: p.claim, adapters, chatsFile });
      cleanups.push(() => b.stop());
      await b.start();
      return b;
    };
    const bridge = await make();
    const device = await DeviceClient.claim(p.link, "fake phone");
    cleanups.push(() => device.close());
    while (!crypto.ready) await new Promise((r) => setTimeout(r, 10));
    return { bridge, device, make };
  }

  const heard = () => {
    const turns: { text: string; thread: string; before: string }[] = [];
    const make = (id: string) => new FakeAdapter(id, (t) => (turns.push({ text: t.text, thread: t.thread, before: t.history.map((h) => h.content).join("/") }), `Re ${t.text}`));
    return { turns, make };
  };

  it("starts one agent over, never asks it, and tells the phone where", async () => {
    const { turns, make } = heard();
    const { device } = await setup([make("a"), make("b")]);
    await device.chat("my cat is Tom", "a");
    await device.chat("hi b", "b");
    expect((await device.chat("Hey Claude, start a new chat.", "a")).body.text).toBe("New chat started.");
    const told = await device.next<{ thread: string; agent: string }>((e) => e.type === "thread.new.result");
    expect(told.body.agent).toBe("a");
    await device.chat("what is my cat called?", "a");
    await device.chat("and you?", "b");
    expect(turns.map((t) => t.text)).toEqual(["my cat is Tom", "hi b", "what is my cat called?", "and you?"]);
    expect(turns[2]).toMatchObject({ before: "", thread: told.body.thread });
    expect(turns[3]!.before).toBe("hi b/Re hi b");
    // an app that still names the old one
    await device.chat("still new?", "a", { thread: turns[0]!.thread });
    expect(turns[4]!.before).toBe("what is my cat called?/Re what is my cat called?");
  });

  it("is still the new one after a restart", async () => {
    const { turns, make } = heard();
    const { bridge, device, make: again } = await setup([make("a")]);
    await device.send("thread.new", { agent: "a" });
    const { body } = await device.next<{ thread: string }>((e) => e.type === "thread.new.result");
    bridge.stop();
    await again();
    await device.chat("hello", "a");
    expect(turns[0]!.thread).toBe(body.thread);
  });

  it("leaves what the agent is doing alone", async () => {
    let finish = (_: string) => {};
    const slow = new FakeAdapter("a", (t) => (t.text === "long" ? new Promise((r) => (finish = r)) : `Heard ${t.history.length}`));
    const { device } = await setup([slow]);
    const long = await device.send("msg.user", { text: "long" }, { agent: "a" });
    await device.next((e) => e.type === "status" && (e.body as { state?: string }).state === "thinking");
    expect((await device.chat("new chat", "a")).body.text).toBe("New chat started. I'll still finish what I'm working on.");
    expect((await device.chat("hi", "a")).body.text).toBe("Heard 0");
    finish("Long one done.");
    expect((await device.next<AgentMsgBody>((e) => e.type === "msg.agent" && (e.body as AgentMsgBody).replyTo === long.id)).body.text).toBe("Long one done.");
    expect((await device.chat("hi again", "a")).body.text).toBe("Heard 2");
  });

  it("survives a file it can't read", () => {
    const file = join(mkdtempSync(join(tmpdir(), "oc-")), "chats.json");
    writeFileSync(file, "{broken");
    const said: string[] = [];
    const c = new Chats(file, (m) => said.push(m));
    expect(c.current("a")).toBeUndefined();
    expect(said).toHaveLength(1);
    expect(new Chats(file).current("a")).toBeUndefined();
    const t = c.start("a");
    expect(new Chats(file).current("a")).toBe(t);
  });
});
