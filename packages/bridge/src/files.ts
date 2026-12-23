import { copyFileSync, mkdirSync, readdirSync, realpathSync, rmSync, statSync, writeFileSync } from "node:fs";
import { open } from "node:fs/promises";
import { homedir } from "node:os";
import { basename, extname, isAbsolute, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { ulid, type Attachment } from "@opencoms/relay";

/** Sizes from the protocol (packages/protocol, SPEC.md §3). */
export const FILE_PART_BYTES = 128 * 1024;
export const MAX_FILE_BYTES = 25 * 1024 * 1024;
export const MAX_ATTACHMENTS = 10;

const ID = /^[0-9A-HJKMNP-TV-Z]{26}$/;
const FILE_KINDS = ["image", "video", "audio", "file"];
/** pieces of one file on their way at once, so a big file never fills the relay's mailbox */
const WINDOW = 4;

/** A file on this computer that belongs to a message. */
export interface ChatFile {
  kind: string;
  path: string;
  name: string;
  mime: string;
  size: number;
}

export interface FilePart {
  id: string;
  part: number;
  parts?: number;
  b64?: string;
  error?: string;
}

const MIME: Record<string, string> = {
  ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".png": "image/png", ".gif": "image/gif", ".webp": "image/webp",
  ".mp4": "video/mp4", ".mov": "video/quicktime", ".webm": "video/webm", ".mp3": "audio/mpeg", ".m4a": "audio/mp4",
  ".wav": "audio/wav", ".ogg": "audio/ogg", ".pdf": "application/pdf", ".md": "text/markdown", ".txt": "text/plain",
  ".csv": "text/csv", ".json": "application/json", ".html": "text/html",
};
const mimeOf = (path: string) => MIME[extname(path).toLowerCase()] ?? "application/octet-stream";
const kindOf = (mime: string) => (/^(image|video|audio)\//.exec(mime)?.[1] ?? "file") as Attachment["kind"];

/** A name from the other side, made safe to use inside our own folder on Windows, Mac and Linux. */
export function safeName(name: unknown): string {
  const last = String(name ?? "").split(/[\\/]/).pop()!;
  let clean = last.replace(/[\u0000-\u001f\u007f<>:"|?*]/g, "_").replace(/^\.+/, "").trim();
  if (clean.length > 80) {
    const ext = extname(clean).slice(0, 12);
    clean = clean.slice(0, 80 - ext.length) + ext;
  }
  clean = clean.replace(/[. ]+$/, "");
  if (/^(con|prn|aux|nul|com\d|lpt\d)(\.|$)/i.test(clean)) clean = `_${clean}`;
  return clean || "file";
}

interface Incoming {
  parts: number;
  got: Map<number, Buffer>;
  onPart: () => void;
  error?: string;
}

/**
 * Files that go with messages. Each lives in its own folder, <dir>/<id>/<name>,
 * where agents on this computer can read it, and is deleted after a week. The
 * phone can fetch only what was offered to it, by id.
 */
export class FileBox {
  private incoming = new Map<string, Incoming>();

  constructor(private dir: string, private o: { request: (id: string, part: number) => Promise<unknown>; keepMs?: number; retryMs?: number }) {}

  private folder(side: "in" | "out", id: string) {
    return join(this.dir, side, id);
  }

  /** Drop files nobody has needed for a week. */
  tidy() {
    const cutoff = Date.now() - (this.o.keepMs ?? 7 * 24 * 60 * 60_000);
    for (const side of ["in", "out"]) {
      let ids: string[] = [];
      try {
        ids = readdirSync(join(this.dir, side));
      } catch {
        // nothing was ever sent
      }
      for (const id of ids) {
        const path = join(this.dir, side, id);
        // Only folders this class made.
        if (ID.test(id) && statSync(path).mtimeMs < cutoff) rmSync(path, { recursive: true, force: true });
      }
    }
  }

  /** Get a file of ours ready for the phone. A copy, so it stays the same however long the phone takes. */
  offer(path: string, title?: string): Attachment {
    const info = statSync(path);
    if (!info.isFile()) throw new Error("it isn't a file");
    if (!info.size) throw new Error("it's empty");
    if (info.size > MAX_FILE_BYTES) throw new Error("it's larger than 25 MB");
    const id = ulid();
    const name = safeName(basename(path));
    mkdirSync(this.folder("out", id), { recursive: true, mode: 0o700 });
    copyFileSync(path, join(this.folder("out", id), name));
    const mime = mimeOf(path);
    return { kind: kindOf(mime), id, name, mime, size: info.size, ...(title && title !== name ? { title: title.slice(0, 200) } : {}) };
  }

  /** Same, for text we made ourselves. */
  offerText(name: string, text: string): Attachment {
    const id = ulid();
    mkdirSync(this.folder("out", id), { recursive: true, mode: 0o700 });
    writeFileSync(join(this.folder("out", id), name), text, { mode: 0o600 });
    return { kind: "file", id, name, mime: mimeOf(name), size: Buffer.byteLength(text) };
  }

  /** Answer to file.get. */
  async part(req: { id?: unknown; part?: unknown }): Promise<FilePart> {
    const id = String(req.id);
    const part = Number(req.part);
    const gone = { id, part: Number.isInteger(part) && part >= 0 ? part : 0, error: "That file is gone." };
    if (!ID.test(id) || !Number.isInteger(part) || part < 0) return gone;
    try {
      const [name] = readdirSync(this.folder("out", id));
      const f = await open(join(this.folder("out", id), name!), "r");
      try {
        const { size } = await f.stat();
        const parts = Math.ceil(size / FILE_PART_BYTES);
        if (part >= parts) return gone;
        const buf = Buffer.alloc(Math.min(FILE_PART_BYTES, size - part * FILE_PART_BYTES));
        await f.read(buf, 0, buf.length, part * FILE_PART_BYTES);
        return { id, part, parts, b64: buf.toString("base64") };
      } finally {
        await f.close();
      }
    } catch {
      return gone;
    }
  }

  /** A file.part arrived. Anything we didn't ask for is ignored. */
  onPart(p: FilePart) {
    const w = this.incoming.get(p?.id);
    if (!w) return;
    if (p.error) w.error = "the phone no longer has it";
    else if (Number.isInteger(p.part) && p.part >= 0 && p.part < w.parts && typeof p.b64 === "string") w.got.set(p.part, Buffer.from(p.b64, "base64"));
    w.onPart();
  }

  /** Fetch a file the phone offered. */
  async receive(a: Attachment, signal?: AbortSignal): Promise<ChatFile> {
    const { id, size } = a;
    const name = safeName(a.name);
    if (!id || !ID.test(id) || !FILE_KINDS.includes(a.kind)) throw new Error(`${name} didn't come with a file`);
    if (!Number.isInteger(size) || size! < 1 || size! > MAX_FILE_BYTES) throw new Error(`${name} is larger than 25 MB`);
    const path = join(this.folder("in", id), name);
    const file: ChatFile = { kind: a.kind, path, name, mime: typeof a.mime === "string" ? a.mime : mimeOf(name), size: size! };
    try {
      if (statSync(path).size === size) return file; // the message came twice
    } catch {
      // not here yet
    }
    if (this.incoming.has(id)) throw new Error(`${name} is already on its way`);
    const w: Incoming = { parts: Math.ceil(size! / FILE_PART_BYTES), got: new Map(), onPart: () => {} };
    this.incoming.set(id, w);
    try {
      let quiet = 0;
      const asked = new Set<number>();
      while (w.got.size < w.parts) {
        for (let i = 0; i < w.parts && asked.size - w.got.size < WINDOW; i++) {
          if (asked.has(i)) continue;
          asked.add(i);
          await this.o.request(id, i);
        }
        const before = w.got.size;
        if (!w.error && before < w.parts) {
          await new Promise<void>((done) => {
            const t = setTimeout(done, this.o.retryMs ?? 10_000);
            w.onPart = () => (clearTimeout(t), done());
          });
          w.onPart = () => {};
        }
        if (signal?.aborted) throw new Error("cancelled");
        if (w.error) throw new Error(`${name} couldn't be fetched: ${w.error}`);
        quiet = w.got.size > before ? 0 : quiet + 1;
        if (quiet >= 3) throw new Error(`${name} didn't arrive. Keep OpenComs open on the phone while it sends.`);
        // Nothing came for a while: ask again for what is missing.
        if (quiet) for (const i of [...asked]) if (!w.got.has(i)) asked.delete(i);
      }
      const data = Buffer.concat([...w.got].sort((x, y) => x[0] - y[0]).map((x) => x[1]));
      if (data.length !== size) throw new Error(`${name} arrived damaged`);
      mkdirSync(this.folder("in", id), { recursive: true, mode: 0o700 });
      writeFileSync(path, data, { mode: 0o600 });
      return file;
    } finally {
      this.incoming.delete(id);
    }
  }
}

/** The file an agent named, or undefined when there is none. */
export function localFile(ref: string, cwd: string): string | undefined {
  try {
    let p = ref;
    if (/^file:/i.test(p)) p = fileURLToPath(p);
    else if (/^[a-z][a-z0-9+.-]+:/i.test(p)) return undefined; // a web address (C: is one letter)
    if (p.startsWith("~/") || p.startsWith("~\\")) p = join(homedir(), p.slice(2));
    for (const x of [p, safeDecode(p)]) {
      try {
        const full = realpathSync(isAbsolute(x) ? x : resolve(cwd, x));
        if (statSync(full).isFile()) return full;
      } catch {
        // try it decoded
      }
    }
  } catch {
    // not an address of a file here
  }
  return undefined;
}

function safeDecode(s: string) {
  try {
    return decodeURIComponent(s);
  } catch {
    return s;
  }
}

export const isText = (f: ChatFile) => /^text\/|json|xml|yaml|javascript/.test(f.mime) || /\.(md|txt|csv|log|ya?ml|toml|ini|kt|ts|js|py|sh|sql|css)$/i.test(f.name);
/** Pictures every vision model reads. */
export const isPicture = (f: ChatFile) => /^image\/(jpeg|png|gif|webp)$/.test(f.mime);
