import { mkdtempSync, readFileSync, statSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { generateKeyPair, startRelay, type AgentMsgBody, type AskBody, type Relay } from "@opencoms/relay";
import { Bridge, BodyCrypto, createPair, DeviceClient, FakeAdapter, MailStream, takeMail } from "../src/index.js";
import { duration, mergeMail, Outbox } from "../src/mail.js";

const QUESTION = `<<<question in="5m" choices="Tea | Coffee">>>\nTea or coffee?\n<<<end>>>`;

it("never writes over the reminders that are saved already", () => {
  const file = join(mkdtempSync(join(tmpdir(), "oc-")), "outbox.json");
  const box = new Outbox({ file, send: async () => {} });
  box.add({ kind: "message", text: "One", inMs: 3_600_000 }, "fake", "t");
  const first = statSync(file, { bigint: true }).ino;
  box.add({ kind: "message", text: "Two", inMs: 3_600_000 }, "fake", "t");
  box.stop();
  expect(statSync(file, { bigint: true }).ino).not.toBe(first); // a new file took its place
  expect(JSON.parse(readFileSync(file, "utf8")).later).toHaveLength(2);
});

describe("mail in a reply", () => {
  it("is taken out, with its time, choices and urgency", () => {
    expect(takeMail(`Okay.\n\n${QUESTION}\n\n<<<message urgent="The server is down">>>\nIt stopped at 9.\n<<<end>>>`)).toEqual({
      text: "Okay.",
      mail: [
        { kind: "question", text: "Tea or coffee?", options: ["Tea", "Coffee"], inMs: 300_000 },
        { kind: "message", text: "It stopped at 9.", urgent: "The server is down" },
      ],
    });
  });

  it("forgives a wrong or missing end, and leaves faces and code alone", () => {
    expect(takeMail("<<<message>>>Hi<<</message>>> Done.")).toEqual({ text: "Done.", mail: [{ kind: "message", text: "Hi" }] });
    expect(takeMail("<<<question>>>\nWhich one?")).toEqual({ text: "", mail: [{ kind: "question", text: "Which one?" }] });
    for (const next of ["<<<message>>>", '<<<message urgent="Now">>>'])
      expect(takeMail(`<<<message>>>\nOne\n${next}\nTwo\n<<<end>>>\nDone.`)).toMatchObject({ text: "Done.", mail: [{ text: "One" }, { text: "Two" }] });
    const other = "<<<happy>>>Hi. `cat <<<x` and a << b\n";
    expect(takeMail(other)).toEqual({ text: other, mail: [] });
  });

  it("reads times", () => {
    expect(["90s", "5m", "1h 30m", "2 hours", "1 day", "soon"].map(duration)).toEqual([90_000, 300_000, 5_400_000, 7_200_000, 86_400_000, undefined]);
  });

  it("never shows a part of it while the reply is written, however it is cut", () => {
    const raw = `<<<happy>>>Sure. ${QUESTION} Bye.`;
    for (let n = 1; n < 40; n++) {
      const s = new MailStream();
      let out = "";
      for (let i = 0; i < raw.length; i += n) out += s.push(raw.slice(i, i + n));
      expect(out + s.end()).toBe("<<<happy>>>Sure.  Bye.");
      expect(s.mail).toHaveLength(1);
    }
  });

  it("counts the same block from the stream and the reply once", () => {
    const { mail } = takeMail(QUESTION);
    expect(mergeMail(mail, takeMail(QUESTION).mail)).toEqual(mail);
  });
});

describe("the inbox, end to end", () => {
  let relay: Relay;
  const cleanups: (() => void)[] = [];
  beforeEach(async () => void (relay = await startRelay({ port: 0, host: "127.0.0.1", log: () => {} })));
  afterEach(async () => {
    cleanups.splice(0).forEach((f) => f());
    await relay.close();
  });

  async function setup(reply: (text: string) => string) {
    const keys = generateKeyPair();
    const p = await createPair(relay.url, { secure: true, bridgePub: keys.pub });
    const crypto = new BodyCrypto(true, p.pair, keys.priv);
    const agent = new FakeAdapter("fake", (t) => reply(t.text));
    const outboxFile = join(mkdtempSync(join(tmpdir(), "oc-")), "outbox.json");
    const make = (claim = p.claim) => {
      const b = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, bridgePub: keys.pub, claim, adapters: [agent], outboxFile });
      cleanups.push(() => b.stop());
      return b;
    };
    const bridge = make();
    await bridge.start();
    const device = await DeviceClient.claim(p.link, "fake phone");
    cleanups.push(() => device.close());
    while (!crypto.ready) await new Promise((r) => setTimeout(r, 20));
    return { agent, bridge, device, make, outboxFile };
  }

  it("a question arrives, and the answer goes to the agent, which can go on", async () => {
    const { agent, device } = await setup((t) => (t.includes("Coffee") ? "Coffee it is." : `<<<question choices="Tea | Coffee">>>\nTea or coffee?\n<<<end>>>`));
    const reply = await device.chat("ask me in my inbox", "fake", { thread: "t1" });
    expect(reply.body.text).toBe("Sent it to your inbox.");
    const q = await device.next<AskBody>((e) => e.type === "ask");
    expect(q.agent).toBe("fake");
    expect(q.body).toMatchObject({ text: "Tea or coffee?", options: ["Tea", "Coffee"], allowFreeText: false });
    await device.send("answer", { questionId: q.body.questionId, choice: "Coffee" }, { agent: "fake" });
    const after = await device.next<AgentMsgBody>((e) => e.type === "msg.agent" && !(e.body as AgentMsgBody).replyTo);
    expect(after.body.text).toBe("Coffee it is.");
    expect(agent.turns[1]).toMatchObject({ thread: "t1", text: '[My answer to the question you put in my inbox: "Tea or coffee?"]\nCoffee' });
    expect(agent.turns[1]!.history).toHaveLength(2);
    // the same answer again isn't a new one
    await device.send("answer", { questionId: q.body.questionId, choice: "Tea" }, { agent: "fake" });
    await device.agents();
    expect(agent.turns).toHaveLength(2);
  });

  it("an urgent message keeps its reason", async () => {
    const { device } = await setup(() => `On it.\n<<<message urgent="Server down">>>\nIt stopped.\n<<<end>>>`);
    expect((await device.chat("watch it", "fake")).body.text).toBe("On it.");
    const m = await device.next<AgentMsgBody>((e) => e.type === "msg.agent" && !(e.body as AgentMsgBody).replyTo);
    expect(m.body).toMatchObject({ text: "It stopped.", urgent: "Server down" });
  });

  it("one for later survives a restart, and so does its answer", async () => {
    const { agent, bridge, device, make, outboxFile } = await setup((t) => (t.includes("Yes") ? "Good." : `<<<question in="1s">>>\nDone yet?\n<<<end>>>`));
    expect((await device.chat("later", "fake")).body.text).toBe("Okay, I'll send it to your inbox then.");
    while (!readFileSync(outboxFile, "utf8").includes("Done yet?")) await new Promise((r) => setTimeout(r, 10));
    bridge.stop();
    expect(device.inbox.some((e) => e.type === "ask")).toBe(false);
    const second = make(undefined);
    await second.start();
    const q = await device.next<AskBody>((e) => e.type === "ask");
    second.stop();
    await make(undefined).start();
    await device.send("answer", { questionId: q.body.questionId, text: "Yes" }, { agent: "fake" });
    const m = await device.next<AgentMsgBody>((e) => e.type === "msg.agent" && (e.body as AgentMsgBody).text === "Good.");
    expect(m.agent).toBe("fake");
    expect(agent.turns).toHaveLength(2);
    expect(JSON.parse(readFileSync(outboxFile, "utf8"))).toEqual({ later: [], asked: [] });
  });

  it("every agent is told how", async () => {
    const { agent, device } = await setup(() => "Hi.");
    await device.chat("hello", "fake");
    expect(agent.turns[0]!.system).toContain('<<<question in="1d" choices="Yes | No">>>');
  });
});
