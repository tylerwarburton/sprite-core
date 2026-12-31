import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { generateKeyPair, startRelay, type AgentMsgBody, type Relay, type UserMsgBody } from "@opencoms/relay";
import { Bridge, BodyCrypto, type BridgeOptions, ChatGptAdapter, CopilotStudioAdapter, createPair, DeviceClient, FakeAdapter, grok, openClaw, openRouter } from "../src/index.js";
import { takeMail } from "../src/mail.js";
import { builtInNote, MAX_WISHES, withWishes } from "../src/note.js";

const SHOWS = ["markdown", "image", "video", "audio", "file", "reply", "timer", "tel", "geo"];
let dir: string;
let relay: Relay;
const cleanups: (() => void)[] = [];

beforeEach(async () => {
  dir = mkdtempSync(join(tmpdir(), "oc-note-"));
  relay = await startRelay({ port: 0, host: "127.0.0.1", allowInsecure: true, log: () => {} });
});
afterEach(async () => {
  cleanups.splice(0).forEach((f) => f());
  await relay.close();
  rmSync(dir, { recursive: true, force: true });
});

/** An agent that isn't the built-in test one. */
function agentCalled(id: string) {
  const a = new FakeAdapter(id);
  a.kind = id;
  return a;
}

async function setup(adapters: BridgeOptions["adapters"], o: Partial<BridgeOptions> & { secure?: boolean } = {}) {
  const { secure = true, ...rest } = o;
  const keys = generateKeyPair();
  const p = await createPair(relay.url, { secure, bridgePub: keys.pub });
  const crypto = new BodyCrypto(secure, p.pair, keys.priv);
  const bridge = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, bridgePub: keys.pub, claim: p.claim, adapters, filesDir: join(dir, "box"), ...rest });
  cleanups.push(() => bridge.stop());
  await bridge.start();
  const phone = await DeviceClient.claim(p.link, "fake phone");
  cleanups.push(() => phone.close());
  while (secure && !crypto.ready) await new Promise((r) => setTimeout(r, 10));
  const say = async (body: UserMsgBody, agent = "claude") => {
    await phone.send("msg.user", { shows: SHOWS, ...body }, { agent, thread: "t" });
    return phone.next<AgentMsgBody>((e) => e.type === "msg.agent");
  };
  return { phone, say };
}

describe("where a message comes from", () => {
  it("goes at the end of a message from the watch, and nowhere else", async () => {
    const a = agentCalled("claude");
    const { say } = await setup([a]);
    await say({ text: "/compact", device: "watch" });
    await say({ text: "hello", device: "phone" });
    await say({ text: "from an older app" });
    expect(a.turns.map((t) => t.text)).toEqual(["/compact\n\n[watch]", "hello", "from an older app\n\n[watch]"]);
    // the chat keeps the bare words, and the instructions never change
    expect(a.turns[2]!.history.filter((h) => h.role === "user").map((h) => h.content)).toEqual(["/compact", "hello"]);
    expect(new Set(a.turns.map((t) => t.system)).size).toBe(1);
  });

  it("isn't said to an agent whose maker gave it instructions", async () => {
    const a = Object.assign(agentCalled("studio"), { ownNote: true as const });
    const { phone, say } = await setup([a]);
    await say({ text: "hello", device: "watch", wishes: "Be brief" }, "studio");
    expect(a.turns[0]).toMatchObject({ text: "hello", system: "" });
    await phone.send("note.get", { agent: "studio" });
    expect((await phone.next((e) => e.type === "note.state")).body).toEqual({ agent: "studio" });
    expect(new CopilotStudioAdapter().ownNote).toBe(true);
  });
});

describe("the person's own words", () => {
  it("come after the note, count from the next message, and stay until they are cleared", async () => {
    const a = agentCalled("claude");
    const kept: Record<string, string> = {};
    const { say } = await setup([a], { wishes: { get: (id) => kept[id], set: (id, w) => void (kept[id] = w) } });
    await say({ text: "one", device: "phone" });
    await say({ text: "two", device: "phone", wishes: " Answer in German. " });
    await say({ text: "three", device: "phone" }); // an older app says nothing about it
    expect(kept).toEqual({ claude: "Answer in German." });
    await say({ text: "four", device: "phone", wishes: "" });
    const [one, two, three, four] = a.turns.map((t) => t.system);
    expect(two).toBe(withWishes(one!, "Answer in German."));
    expect(two).toMatch(/follow these:\nAnswer in German\.$/);
    expect(three).toBe(two);
    expect(four).toBe(one);
    expect(kept).toEqual({ claude: "" });
  });

  it("are there again after a restart, and never get too long", async () => {
    const a = Object.assign(agentCalled("claude"), { warmed: [] as string[], warm: (s: string) => void a.warmed.push(s) });
    const { say } = await setup([a], { wishes: { get: () => "Call me Sam.", set: () => {} } });
    expect(a.warmed[0]).toContain("Call me Sam.");
    await say({ text: "hi", device: "phone" });
    expect(a.turns[0]!.system).toBe(a.warmed[0]); // or the one kept ready would be of no use
    await say({ text: "hi", device: "phone", wishes: "x".repeat(MAX_WISHES + 50) });
    expect(a.turns[1]!.system.split("follow these:\n")[1]).toHaveLength(MAX_WISHES);
  });
});

describe("note.get", () => {
  it("gives the phone the note as the agent gets it, without the person's own words", async () => {
    const a = Object.assign(agentCalled("claude"), { runs: async () => "some-model-5" });
    const { phone, say } = await setup([a]);
    await say({ text: "hi", device: "phone", wishes: "Be brief" });
    await phone.send("note.get", { agent: "claude" });
    const { body } = await phone.next<{ agent: string; note?: string }>((e) => e.type === "note.state");
    expect(withWishes(body.note!, "Be brief")).toBe(a.turns[0]!.system);
    expect(body.note).toContain("some-model-5");
    await phone.send("note.get", { agent: "gone" });
    expect((await phone.next((e) => e.type === "note.state")).body).toEqual({ agent: "gone" });
  });

  it("isn't answered without encryption", async () => {
    const { phone } = await setup([agentCalled("claude")], { secure: false });
    await phone.send("note.get", { agent: "claude" });
    await phone.agents();
    expect(phone.inbox.some((e) => e.type === "note.state")).toBe(false);
  });
});

describe("which model it is", () => {
  it("is known for agents that can't tell by themselves", async () => {
    const choice = () => ({ model: "picked" });
    expect(await grok({ apiKey: "k", model: "grok-4.7" }).runs!()).toBe("grok-4.7");
    expect(await Object.assign(grok({ apiKey: "k" }), { choice }).runs!()).toBe("picked");
    expect(await new ChatGptAdapter({ model: "gpt-x" }).runs()).toBe("gpt-x");
    expect(openClaw().runs).toBeUndefined();
    const auto = await openRouter({ apiKey: "k" }).runs!();
    expect(builtInNote({ id: "openrouter" }, SHOWS, auto)).toContain("OpenRouter picks an AI model for each message");
  });

  it("never holds up a message", async () => {
    const a = Object.assign(agentCalled("ollama"), { runs: () => Promise.reject(new Error("off")) });
    const { say } = await setup([a]);
    await say({ text: "hi", device: "phone" }, "ollama");
    expect(a.turns[0]!.system).toBe(builtInNote(a, SHOWS));
  });
});

describe("the built-in note", () => {
  const all = [...SHOWS, "screen"];

  it("stays short, or small models lose track of it", () => {
    expect(builtInNote({ id: "x" }, all).length).toBeLessThan(2600);
    expect(builtInNote({ id: "x", localFiles: { cwd: "/" } }, all).length).toBeLessThan(3000);
  });

  it("shows only examples that OpenComs itself understands", () => {
    const { mail, text } = takeMail(builtInNote({ id: "x" }, all));
    expect(mail).toEqual([
      { kind: "message", text: "Call the bank.", inMs: 7_200_000 },
      { kind: "question", text: "Do you want to go running?", options: ["Yes", "No"], inMs: 86_400_000 },
    ]);
    expect(text).not.toContain("<<<");
  });
});
