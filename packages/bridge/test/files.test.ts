import { mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, utimesSync, writeFileSync, existsSync } from "node:fs";
import { randomBytes } from "node:crypto";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { generateKeyPair, startRelay, ulid, type AgentMsgBody, type Attachment, type Envelope, type Relay, type StatusBody } from "@opencoms/relay";
import { Bridge, BodyCrypto, ChatGptAdapter, createPair, DeviceClient, FakeAdapter, openClaw, openRouter } from "../src/index.js";
import { FILE_PART_BYTES, FileBox, localFile, safeName, type ChatFile, type FilePart } from "../src/files.js";
import { builtInNote } from "../src/note.js";
import { OpeningStream, plain, toRichMsg } from "../src/rich.js";

let dir: string;
let relay: Relay;
const cleanups: (() => void)[] = [];
const SHOWS = ["markdown", "image", "video", "audio", "file"];

beforeEach(async () => {
  dir = mkdtempSync(join(tmpdir(), "oc-files-"));
  relay = await startRelay({ port: 0, host: "127.0.0.1", allowInsecure: true, log: () => {} });
});
afterEach(async () => {
  cleanups.splice(0).forEach((f) => f());
  await relay.close();
  rmSync(dir, { recursive: true, force: true });
});

async function setup(agent: FakeAdapter) {
  const keys = generateKeyPair();
  const p = await createPair(relay.url, { secure: true, bridgePub: keys.pub });
  const crypto = new BodyCrypto(true, p.pair, keys.priv);
  const bridge = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, bridgePub: keys.pub, claim: p.claim, adapters: [agent], filesDir: join(dir, "box") });
  cleanups.push(() => bridge.stop());
  await bridge.start();
  const phone = await DeviceClient.claim(p.link, "fake phone");
  cleanups.push(() => phone.close());
  while (!crypto.ready) await new Promise((r) => setTimeout(r, 10));
  return { bridge, phone };
}

/** The phone's side of a transfer: answers file.get for these files. */
function serve(phone: DeviceClient, files: Map<string, Buffer>, seen: number[] = []) {
  phone.onEnvelope((e: Envelope) => {
    if (e.type !== "file.get") return;
    const { id, part } = e.body as { id: string; part: number };
    seen.push(part);
    const data = files.get(id);
    void phone.send("file.part", data ? { id, part, parts: Math.ceil(data.length / FILE_PART_BYTES), b64: data.subarray(part * FILE_PART_BYTES, (part + 1) * FILE_PART_BYTES).toString("base64") } : { id, part, error: "gone" });
  });
}
const attach = (name: string, data: Buffer, o: Partial<Attachment> = {}): Attachment => ({ kind: "image", id: ulid(), name, mime: "image/jpeg", size: data.length, ...o });

describe("files with messages, over an encrypted relay", () => {
  it("gets a picture and a larger file from the phone, whole and in order", async () => {
    const agent = new FakeAdapter("fake");
    const { phone } = await setup(agent);
    const [small, big] = [randomBytes(5000), randomBytes(FILE_PART_BYTES * 9 + 17)];
    const list = [attach("plant.jpg", small), attach("clip.mp4", big, { kind: "video", mime: "video/mp4" })];
    serve(phone, new Map([[list[0]!.id!, small], [list[1]!.id!, big]]));
    await phone.send("msg.user", { attachments: list, shows: SHOWS }, { agent: "fake" });
    const reply = await phone.next<AgentMsgBody>((e) => e.type === "msg.agent");
    expect(reply.body.summary).toBe("Got it: plant.jpg, clip.mp4.");
    const files = agent.turns[0]!.files!;
    expect(readFileSync(files[0]!.path).equals(small)).toBe(true);
    expect(readFileSync(files[1]!.path).equals(big)).toBe(true);
  });

  it("sends a file the agent names, and the phone can fetch it", async () => {
    const data = randomBytes(FILE_PART_BYTES + 5);
    writeFileSync(join(dir, "Plant care.pdf"), data);
    const agent = new FakeAdapter("fake", () => `<<<happy>>>Too much water.\n\n| Week | Water |\n|---|---|\n| 1 | None |\n\n![Plan](<${join(dir, "Plant care.pdf")}>)`);
    agent.localFiles = { cwd: dir };
    const { phone } = await setup(agent);
    await phone.send("msg.user", { text: "help", shows: SHOWS }, { agent: "fake" });
    const { body } = await phone.next<AgentMsgBody>((e) => e.type === "msg.agent");
    expect(body.text).toBe("Too much water.\n\n| Week | Water |\n|---|---|\n| 1 | None |");
    expect(body.segments).toEqual([{ text: "Too much water.", emotion: "happy" }]);
    const [a] = body.attachments!;
    expect(a).toMatchObject({ kind: "file", name: "Plant care.pdf", mime: "application/pdf", size: data.length, title: "Plan" });
    const parts: Buffer[] = [];
    for (let i = 0; i < 2; i++) {
      await phone.send("file.get", { id: a!.id, part: i });
      const p = await phone.next<FilePart>((e) => e.type === "file.part");
      expect(p.body).toMatchObject({ part: i, parts: 2 });
      parts.push(Buffer.from(p.body.b64!, "base64"));
    }
    expect(Buffer.concat(parts).equals(data)).toBe(true);
  });

  it("hands out nothing that wasn't offered", async () => {
    const { phone } = await setup(new FakeAdapter("fake"));
    for (const id of [ulid(), "../../config.json", "..", ""]) {
      await phone.send("file.get", { id, part: 0 });
      expect((await phone.next<FilePart>((e) => e.type === "file.part")).body.error).toBe("That file is gone.");
    }
  });

  it("says so when the phone no longer has the file", async () => {
    const agent = new FakeAdapter("fake");
    const { phone } = await setup(agent);
    serve(phone, new Map());
    await phone.send("msg.user", { text: "look", attachments: [attach("a.jpg", randomBytes(10))], shows: SHOWS }, { agent: "fake" });
    expect((await phone.next<AgentMsgBody>((e) => e.type === "msg.agent")).body.text).toContain("no longer has it");
    expect((await phone.next<StatusBody>((e) => e.type === "status" && (e.body as StatusBody).state === "error")).body.note).toContain("a.jpg");
    expect(agent.turns).toHaveLength(0);
  });

  it("offers attachments only for agents that take them, and refuses the rest in plain words", async () => {
    const agent = new FakeAdapter("fake");
    agent.takes = undefined;
    const { phone } = await setup(agent);
    expect((await phone.agents())[0]!.takes).toBeUndefined();
    await phone.send("msg.user", { text: "look", attachments: [attach("a.jpg", randomBytes(10))] }, { agent: "fake" });
    expect((await phone.next<AgentMsgBody>((e) => e.type === "msg.agent")).body.text).toContain("can't take pictures or files");
  });

  it("keeps plain replies for a phone app that doesn't show markdown", async () => {
    const agent = new FakeAdapter("fake", () => "Two things:\n- one\n- two");
    const { phone } = await setup(agent);
    const { body } = await phone.chat("hi", "fake");
    expect(body.text).toBe("Two things: - one - two");
    expect(agent.turns[0]!.system).toContain("No markdown");
  });

  it("streams only what is read aloud", async () => {
    const agent = new FakeAdapter("fake");
    agent.send = async (t) => {
      for (const d of ["Water it **le", "ss**. Here", "'s how:\n", "\n- ", "one. Two.\n- three."]) t.onText?.(d);
      return "Water it **less**. Here's how:\n\n- one. Two.\n- three.";
    };
    const { phone } = await setup(agent);
    await phone.send("msg.user", { text: "hi", shows: SHOWS }, { agent: "fake" });
    const { body } = await phone.next<AgentMsgBody>((e) => e.type === "msg.agent");
    expect(body.text).toContain("\n- three.");
    expect(body.segments).toEqual([{ text: "Water it less. Here's how:" }]);
    expect(phone.inbox.filter((e) => e.type === "msg.agent.part").map((e) => (e.body as { text: string }).text)).toEqual(["Water it less.", "Here's how:"]);
  });
});

describe("FileBox", () => {
  it("asks again for lost pieces, a few at a time, and gives up when nothing comes", async () => {
    const data = randomBytes(FILE_PART_BYTES * 6);
    const lost = new Set([2]);
    let waiting = 0;
    let most = 0;
    const box: FileBox = new FileBox(dir, {
      retryMs: 30,
      request: async (id, part) => {
        most = Math.max(most, ++waiting);
        if (lost.delete(part)) return waiting--;
        setTimeout(() => (waiting--, box.onPart({ id, part, parts: 6, b64: data.subarray(part * FILE_PART_BYTES, (part + 1) * FILE_PART_BYTES).toString("base64") })), 2);
      },
    });
    expect(readFileSync((await box.receive(attach("a.jpg", data))).path).equals(data)).toBe(true);
    expect(most).toBeLessThanOrEqual(4);
    const silent = new FileBox(dir, { retryMs: 5, request: async () => {} });
    await expect(silent.receive(attach("b.jpg", data))).rejects.toThrow("Keep OpenComs open");
  });

  it("refuses files that are too large or damaged", async () => {
    const box: FileBox = new FileBox(dir, { request: async (id, part) => box.onPart({ id, part, parts: 1, b64: "aGk=" }) });
    await expect(box.receive({ kind: "image", id: ulid(), name: "x.jpg", size: 26 * 1024 * 1024 })).rejects.toThrow("25 MB");
    await expect(box.receive({ kind: "image", id: ulid(), name: "x.jpg", size: 5 })).rejects.toThrow("damaged");
    await expect(box.receive({ kind: "image", id: "../x", name: "x.jpg", size: 5 })).rejects.toThrow("didn't come with a file");
  });

  it("deletes its own folders after a week and nothing else", () => {
    const box = new FileBox(dir, { request: async () => {} });
    const [old, fresh] = [box.offerText("a.md", "a"), box.offerText("b.md", "b")];
    mkdirSync(join(dir, "out", "someone-else"));
    const past = new Date(Date.now() - 8 * 24 * 3600_000);
    for (const d of [old.id!, "someone-else"]) utimesSync(join(dir, "out", d), past, past);
    box.tidy();
    expect([old.id!, fresh.id!, "someone-else"].map((d) => existsSync(join(dir, "out", d)))).toEqual([false, true, true]);
  });

  it("makes names safe on every system", () => {
    expect(["../../etc/passwd", "C:\\x\\a.txt", "a:b?.png", "...", "con.txt", "", undefined, "ok name.pdf"].map(safeName))
      .toEqual(["passwd", "a.txt", "a_b_.png", "file", "_con.txt", "file", "file", "ok name.pdf"]);
    expect(safeName("x".repeat(300) + ".pdf")).toMatch(/^x{76}\.pdf$/);
  });
});

describe("rich replies", () => {
  const rich = (raw: string, local = true) => toRichMsg(raw, { files: new FileBox(join(dir, "box"), { request: async () => {} }), ...(local ? { local: { cwd: dir } } : {}) });

  it("turns only real files into attachments", () => {
    writeFileSync(join(dir, "a.png"), "x");
    symlinkSync(join(dir, "a.png"), join(dir, "l.png"));
    expect(rich("![Chart](a.png)")).toMatchObject({ text: "", summary: "Sent a picture", attachments: [{ kind: "image", name: "a.png", title: "Chart" }] });
    expect(rich("Here: ![Chart](missing.png)")).toEqual({ text: "Here: Chart", segments: [{ text: "Here: Chart" }], summary: "Here: Chart" });
    expect(rich("![Chart](a.png)", false).attachments).toBeUndefined();
    expect(rich("See `![x](a.png)`.\n```\n![x](a.png)\n```").attachments).toBeUndefined();
    writeFileSync(join(dir, "empty.png"), "");
    expect(rich("![E](empty.png)").text).toContain("couldn't be sent");
  });

  it("makes pictures on the web a link, so nothing loads by itself", () => {
    const m = rich("Look.\n\n![Leaf](https://example.com/a.png?q=1)");
    expect(m).toMatchObject({ text: "Look.\n\n[Leaf](https://example.com/a.png?q=1)", summary: "Look." });
    expect(m.attachments).toBeUndefined();
  });

  it("always has something to say", () => {
    expect(rich("# Plan\n\n- one").segments).toEqual([{ text: "Plan" }]);
    expect(rich("| Day | Water |\n|---|---|").summary).toBe("Day Water");
    expect(rich("```\ncode\n```").summary).toBe("code");
    expect(rich("First.\n\n<<<happy>>>Then **this**.\n\n> quote").segments).toEqual([{ text: "First." }, { text: "Then this.", emotion: "happy" }]);
  });

  it("sends a very long answer as a file", () => {
    const m = rich("Short.\n\n# Long\n" + "word ".repeat(30_000));
    expect(m.text).toBe("Short.");
    expect(m.attachments).toMatchObject([{ kind: "file", name: "Full answer.md", mime: "text/markdown" }]);
  });

  it("reads markdown the way it's said", () => {
    expect(plain("Use **bold**, *this* and `code_x` in [the docs](https://x.y), 2 * 3 * 4, snake_case_name")).toBe("Use bold, this and code_x in the docs, 2 * 3 * 4, snake_case_name");
  });

  it("holds a line back until it can't be a list", () => {
    const s = new OpeningStream();
    const said = (d: string) => s.push(d).map((p) => p.text);
    expect(said("<<<hap")).toEqual([]);
    expect(said("py>>>It is - I think - fine. ")).toEqual(["It is - I think - fine."]);
    expect(said("- not a list, mid line. ")).toEqual(["- not a list, mid line."]);
    expect(said("\n1")).toEqual([]);
    expect(said(". First thing. ")).toEqual([]);
    expect(s.flush()).toEqual([]);
  });

  it("keeps buttons out of what is said", () => {
    const md = "Friday at 3:00 or 4:30. Which one?\n\n[3:00](reply:) [4:30](reply:)\n[Dr. Lee](tel:+15550100)";
    const b = toRichMsg(md, { files: undefined as never });
    expect(b.text).toBe(md);
    expect(b.segments.map((s) => s.text).join(" ")).toBe("Friday at 3:00 or 4:30. Which one?");
    // the same while it is being written, one letter at a time
    const s = new OpeningStream();
    const said = [...md].flatMap((c) => s.push(c)).concat(s.flush()).map((p) => p.text).join(" ");
    expect(said).toBe("Friday at 3:00 or 4:30. Which one?");
    // and when the buttons are the last thing written
    const t = new OpeningStream();
    expect([...t.push("Which one?\n[3:00](reply:)"), ...t.flush()].map((p) => p.text)).toEqual(["Which one?"]);
    // an ordinary link that starts a line is still said
    const u = new OpeningStream();
    expect([...u.push("[The docs](https://x.y) say so."), ...u.flush()].map((p) => p.text)).toEqual(["The docs say so."]);
  });

  it("sends a screen as it is, with the pictures it names", () => {
    writeFileSync(join(dir, "front.png"), "PNG");
    const md = "How many are coming?\n\n```screen\n# Dinner\n[Guests](number:4)\n![Front](front.png)\n![Menu](https://x.y/a.png)\n```";
    const b = rich(md);
    const id = b.attachments![0]!.id;
    expect(b.text).toBe(`How many are coming?\n\n\`\`\`screen\n# Dinner\n[Guests](number:4)\n![Front](file:${id})\n[Menu](https://x.y/a.png)\n\`\`\``);
    expect(b.segments.map((s) => s.text)).toEqual(["How many are coming?"]);
    // other code stays as it was written
    expect(rich("See:\n```\n![Front](front.png)\n```").attachments).toBeUndefined();
  });

  const remote = { id: "chatgpt" };
  const local = { id: "claude-code", localFiles: { cwd: "/" } };

  it("tells an agent only about buttons the device has", () => {
    expect(builtInNote(remote, SHOWS)).not.toContain("buttons");
    expect(builtInNote(remote, [...SHOWS, "reply"])).toContain("(reply:)");
    expect(builtInNote(remote, [...SHOWS, "reply"])).not.toContain("tel:");
  });

  it("tells an agent about screens only when the person wants them", () => {
    expect(builtInNote(remote, [...SHOWS, "reply"])).not.toContain("```screen");
    expect(builtInNote(remote, [...SHOWS, "reply", "screen"])).toContain("```screen");
  });

  it("tells an agent it can send files only when it can", () => {
    expect(builtInNote(local, SHOWS)).toContain("![short name](<full path>)");
    expect(builtInNote(remote, SHOWS)).toContain("You can't send files");
    for (const p of [builtInNote(local, SHOWS), builtInNote(remote, [])]) {
      expect(p).toContain("on their phone and smartwatch");
      expect(p).toContain("Use all your tools");
      expect(p).toContain("1 to 3 short spoken sentences");
    }
    expect(builtInNote(local, ["markdown"])).toContain("You can't send files");
  });

  it("finds files by the ways agents write them", () => {
    writeFileSync(join(dir, "my file.txt"), "x");
    expect(["my%20file.txt", join(dir, "my file.txt"), new URL(`file://${dir}/my%20file.txt`).href].every((r) => localFile(r, dir)?.endsWith("my file.txt"))).toBe(true);
    expect([localFile("https://x.y/my file.txt", dir), localFile(".", dir)]).toEqual([undefined, undefined]);
  });
});

describe("what each service gets", () => {
  const file = (name: string, mime: string, kind = "file"): ChatFile => {
    writeFileSync(join(dir, name), "DATA");
    return { kind, name, mime, path: join(dir, name), size: 4 };
  };
  const none = () => {};
  const b64 = Buffer.from("DATA").toString("base64");

  it("OpenRouter: pictures, videos, PDFs and text, and earlier pictures again", async () => {
    let sent: any;
    const a = openRouter({ apiKey: "k", fetchImpl: (async (_u: string, i: RequestInit) => ((sent = JSON.parse(String(i.body))), Response.json({ choices: [{ message: { content: "ok" } }] }))) as typeof fetch });
    const [pic, vid, pdf, md] = [file("a.jpg", "image/jpeg", "image"), file("v.mp4", "video/mp4", "video"), file("d.pdf", "application/pdf"), file("n.md", "text/markdown")];
    await a.send({ text: "and now?", thread: "t", system: "S", files: [vid, pdf, md], history: [{ role: "user", content: "", files: [pic] }, { role: "assistant", content: "A plant" }] }, none);
    expect(sent.messages[1].content).toEqual([{ type: "text", text: "See what I sent." }, { type: "image_url", image_url: { url: `data:image/jpeg;base64,${b64}` } }]);
    expect(sent.messages[2].content).toBe("A plant");
    expect(sent.messages[3].content).toEqual([
      { type: "text", text: 'and now?\n\n<file name="n.md">\nDATA\n</file>' },
      { type: "video_url", video_url: { url: `data:video/mp4;base64,${b64}` } },
      { type: "file", file: { filename: "d.pdf", file_data: `data:application/pdf;base64,${b64}` } },
    ]);
    rmSync(pic.path);
    await a.send({ text: "x", thread: "t", system: "S", history: [{ role: "user", content: "see", files: [pic] }] }, none);
    expect(sent.messages[1].content).toBe("see\n\n[Attached: a.jpg, which you can't open]");
  });

  it("OpenClaw: pictures, and a word about what it can't open", async () => {
    let sent: any;
    const a = openClaw({ token: "k", fetchImpl: (async (_u: string, i: RequestInit) => ((sent = JSON.parse(String(i.body))), Response.json({ choices: [{ message: { content: "ok" } }] }))) as typeof fetch });
    expect(a.takes).toEqual(["image", "file"]);
    await a.send({ text: "hi", thread: "t", system: "S", history: [], files: [file("a.png", "image/png", "image"), file("d.pdf", "application/pdf")] }, none);
    expect(sent.messages.at(-1).content).toEqual([{ type: "text", text: "hi\n\n[Attached: d.pdf, which you can't open]" }, { type: "image_url", image_url: { url: `data:image/png;base64,${b64}` } }]);
  });

  it("ChatGPT: pictures and PDFs in the Responses format", async () => {
    let sent: any;
    const sse = 'data: {"type":"response.output_text.delta","delta":"ok"}\n\ndata: {"type":"response.completed"}\n\n';
    const a = new ChatGptAdapter({ model: "m", token: async () => "t", fetchImpl: (async (_u: string, i: RequestInit) => ((sent = JSON.parse(String(i.body))), new Response(sse))) as typeof fetch });
    await a.send({ text: "hi", thread: "t", system: "S", history: [{ role: "assistant", content: "Hello" }], files: [file("a.png", "image/png", "image"), file("d.pdf", "application/pdf")] }, none);
    expect(sent.input).toEqual([
      { role: "assistant", content: "Hello" },
      { role: "user", content: [{ type: "input_image", image_url: `data:image/png;base64,${b64}` }, { type: "input_file", filename: "d.pdf", file_data: `data:application/pdf;base64,${b64}` }, { type: "input_text", text: "hi" }] },
    ]);
  });
});
