// Sends a picture and a text file to the AIs linked on this computer, and asks for formatted text and a file back.
//   npx tsx scripts/try-files.ts claude-code chatgpt
// It talks to the real services, so it uses a little of each plan. It never touches the pairing or a running bridge.
import { mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { crc32, deflateSync } from "node:zlib";
import { allAdapters } from "../src/adapters/index.js";
import { loadConfig } from "../src/config.js";
import { FileBox, type ChatFile } from "../src/files.js";
import { builtInNote } from "../src/note.js";
import { toRichMsg } from "../src/rich.js";

/** 200 x 100, red on the left and blue on the right. */
function picture(): Buffer {
  const chunk = (type: string, data: Buffer) => {
    const body = Buffer.concat([Buffer.from(type), data]);
    const out = Buffer.alloc(body.length + 8);
    out.writeUInt32BE(data.length, 0);
    body.copy(out, 4);
    out.writeUInt32BE(crc32(body), body.length + 4);
    return out;
  };
  const head = Buffer.alloc(13);
  head.writeUInt32BE(200, 0);
  head.writeUInt32BE(100, 4);
  head.set([8, 2, 0, 0, 0], 8);
  const row = Buffer.concat([Buffer.from([0]), ...Array.from({ length: 200 }, (_, x) => Buffer.from(x < 100 ? [220, 20, 20] : [20, 40, 220]))]);
  return Buffer.concat([
    Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
    chunk("IHDR", head),
    chunk("IDAT", deflateSync(Buffer.concat(Array.from({ length: 100 }, () => row)))),
    chunk("IEND", Buffer.alloc(0)),
  ]);
}

const dir = mkdtempSync(join(tmpdir(), "opencoms-try-"));
const work = join(dir, "work");
const store = join(dir, "files");
mkdirSync(work);
mkdirSync(store);
writeFileSync(join(work, "chart.png"), picture());

const put = (name: string, mime: string, data: Buffer | string): ChatFile => {
  const path = join(store, name);
  writeFileSync(path, data);
  return { kind: mime.startsWith("image/") ? "image" : "file", name, mime, size: Buffer.byteLength(data), path };
};
const files = [put("colours.png", "image/png", picture()), put("notes.md", "text/markdown", "# Notes\n\nThe secret word is **pelican**.\n")];

const wanted = process.argv.slice(2);
const adapters = allAdapters({ ...loadConfig().agents, claudeCode: { cwd: work } }, work, store).filter((a) => wanted.includes(a.id));
const box = new FileBox(store, { request: async () => {} });
let failed = 0;

for (const a of adapters) {
  const system = builtInNote(a, ["markdown", "image", "video", "audio", "file"]);
  const ask = async (name: string, text: string, sent: ChatFile[], good: (m: ReturnType<typeof toRichMsg>) => boolean) => {
    const at = Date.now();
    try {
      const raw = await a.send({ text, files: sent, thread: `try-${name}`, history: [], system, signal: AbortSignal.timeout(120_000) }, () => {});
      const m = toRichMsg(raw, { files: box, local: a.localFiles, log: console.log });
      const ok = good(m);
      if (!ok) failed++;
      console.log(`${ok ? "OK  " : "FAIL"} ${a.id} ${name} (${((Date.now() - at) / 1000).toFixed(1)} s)\n${JSON.stringify({ text: m.text, spoken: m.segments.map((s) => s.text), files: m.attachments?.map((x) => x.name), summary: m.summary }, null, 2)}`);
    } catch (e) {
      failed++;
      console.log(`FAIL ${a.id} ${name}: ${(e as Error).message}`);
    }
  };
  if (!(await a.available())) {
    failed++;
    console.log(`FAIL ${a.id}: not linked on this computer`);
    continue;
  }
  await ask("picture", "Name the colour on the left and the colour on the right.", [files[0]], (m) => /red.*blue/is.test(m.text));
  await ask("file", "What is the secret word in this file?", [files[1]], (m) => /pelican/i.test(m.text));
  await ask("table", "Compare tea and coffee in a small table with two rows.", [], (m) => /\|\s*:?-/.test(m.text) && !m.segments.some((s) => s.text.includes("|")));
  if (a.localFiles) await ask("send", "Send me the picture chart.png from the folder you're in.", [], (m) => m.attachments?.[0]?.kind === "image");
  a.close?.();
}
if (adapters.length < wanted.length) console.log(`No such AI: ${wanted.filter((w) => !adapters.some((a) => a.id === w)).join(", ")}`);
console.log(failed ? `${failed} failed` : "All good");
process.exit(failed ? 1 : 0);
