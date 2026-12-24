import { summarize, type AgentMsgBody, type Attachment } from "@opencoms/relay";
import { localFile, MAX_ATTACHMENTS, type ChatFile, type FileBox } from "./files.js";
import { ON_THE_WATCH, parseEmotions, SentenceStream, type ReplyPart } from "./emotion.js";

const MARKER = /<<<\s*[a-zA-Z][\w-]*?\s*>>>[ \t]*/g;
/** A line that starts something to look at instead of listen to. */
const BLOCK = /^(?:<<<[^>\n]*>>>|[ \t])*(?:#{1,6}[ \t]|[-*+][ \t]|\d+[.)][ \t]|\||`{3}|~{3}|>|!\[|(?:-{3,}|\*{3,}|_{3,})[ \t]*$)/m;
/** ![name](path) or ![name](<path with spaces>) */
const PICTURE = /!\[([^\]\n]*)\]\((?:<([^>\n]+)>|((?:[^()\s]|\([^()\s]*\))+))\)/g;
/** Text beyond this goes along as a file, because one message holds 256 KB encrypted. */
const MAX_TEXT = 100_000;

/** Markdown inside a sentence, as it would be said. */
export function plain(md: string): string {
  return md
    .replace(PICTURE, "$1")
    .replace(/\[([^\]\n]+)\]\([^)\n]*\)/g, "$1")
    .replace(/`([^`\n]+)`/g, "$1")
    .replace(/(\*\*|__)(?=\S)(.+?)\1/g, "$2")
    .replace(/(?<![\w*])\*(?=\S)([^*\n]+)\*(?!\w)/g, "$1")
    .replace(/~~(.+?)~~/g, "$1");
}

/** The opening that is read aloud: everything before the first heading, list, table, code block or picture. */
function opening(md: string): string {
  const at = md.search(BLOCK);
  return at < 0 ? md : md.slice(0, at);
}

const COUNTED: Record<string, [string, string]> = { image: ["a picture", "pictures"], video: ["a video", "videos"], audio: ["a recording", "recordings"], file: ["a file", "files"] };

function sentWhat(files: Attachment[]): string {
  const kinds = new Set(files.map((f) => f.kind));
  const [one, many] = COUNTED[kinds.size === 1 ? files[0]!.kind : "file"] ?? COUNTED.file!;
  return files.length === 1 ? `Sent ${one}` : `Sent ${files.length} ${many}`;
}

export interface RichOptions {
  files: FileBox;
  /** the agent runs on this computer, so ![name](path) means one of its files */
  local?: { cwd: string };
  log?: (m: string) => void;
}

/** A reply for a device that shows markdown and files. */
export function toRichMsg(raw: string, o: RichOptions, replyTo?: string): AgentMsgBody {
  const attachments: Attachment[] = [];
  const attached = eachOutsideCode(raw, (part) =>
    part.replace(PICTURE, (_all, name: string, spaced: string | undefined, bare: string | undefined) => {
      const ref = (spaced ?? bare)!;
      // A picture on the web becomes a link to tap: loading it by itself would let a reply send text away in the address.
      if (/^https?:/i.test(ref)) return `[${name || "Picture"}](${ref})`;
      const path = o.local && localFile(ref, o.local.cwd);
      if (!path) return name;
      try {
        if (attachments.length >= MAX_ATTACHMENTS) throw new Error("a message holds 10 files");
        attachments.push(o.files.offer(path, name));
        return "";
      } catch (e) {
        o.log?.(`couldn't send ${path}: ${(e as Error).message}`);
        return `${name || "A file"} (couldn't be sent: ${(e as Error).message})`;
      }
    }),
  );
  let text = attached.replace(MARKER, "").replace(/[ \t]+$/gm, "").replace(/\n{3,}/g, "\n\n").trim();
  const spoken = parseEmotions(plain(opening(raw)));
  let segments = spoken.segments.filter((s) => s.text);
  if (!segments.length) {
    // Nothing to say before the first list or picture: say what there is.
    const first = text.split("\n").map((l) => plain(l.replace(/^[\s#>*+|-]+/, "").replace(/\|/g, " ")).trim()).find((l) => /[\p{L}\p{N}]/u.test(l) && !/^[`~]{3}/.test(l));
    segments = [{ text: first && text ? summarize(first) : attachments.length ? sentWhat(attachments) : "Here it is" }];
  }
  if (Buffer.byteLength(text) > MAX_TEXT) {
    attachments.splice(MAX_ATTACHMENTS - 1);
    attachments.push(o.files.offerText("Full answer.md", text));
    text = opening(text).trim().slice(0, 2000) || segments.map((s) => s.text).join(" ");
  }
  const body: AgentMsgBody = { text, segments, summary: summarize(segments.map((s) => s.text).join(" ")) };
  if (attachments.length) body.attachments = attachments;
  if (replyTo) body.replyTo = replyTo;
  return body;
}

/** Leaves ``` blocks and `code` alone, so an example of markdown stays an example. */
function eachOutsideCode(md: string, f: (part: string) => string): string {
  return md.split(/(^[ \t]*```[\s\S]*?(?:^[ \t]*```[ \t]*$|(?![\s\S]))|`[^`\n]+`)/m).map((p, i) => (i % 2 ? p : f(p))).join("");
}

/** Sentences of the opening while it is being written. Stops at the first thing that isn't read aloud. */
export class OpeningStream {
  private sentences = new SentenceStream();
  private line = "";
  private over = false;

  push(delta: string): ReplyPart[] {
    if (this.over) return [];
    const out: ReplyPart[] = [];
    // Hold back the start of a line until it can't be a list, table or heading any more.
    this.line += delta;
    for (;;) {
      const nl = this.line.indexOf("\n");
      const whole = nl >= 0 ? this.line.slice(0, nl + 1) : this.line;
      if (this.held !== "mid") {
        if (BLOCK.test(whole)) {
          this.over = true;
          return [...out, ...this.say(this.sentences.flush())];
        }
        if (nl < 0 && !/^\s*(?:<<<[^>]*>>>\s*)*[^\s<][\s\S]{5,}/.test(whole)) return out;
      }
      out.push(...this.say(this.sentences.push(whole)));
      this.line = this.line.slice(whole.length);
      this.held = nl >= 0 ? "start" : "mid";
      if (!this.line) return out;
    }
  }

  private held: "start" | "mid" = "start";

  /** Everything left, at the end of a block of text. */
  flush(): ReplyPart[] {
    if (this.over) return [];
    const out = [...this.sentences.push(this.line), ...this.sentences.flush()];
    this.line = "";
    this.held = "start";
    return this.say(out);
  }

  private say(parts: ReplyPart[]) {
    return parts.map((p) => ({ ...p, text: plain(p.text) })).filter((p) => p.text.trim());
  }
}

/** What the agent is told about where its replies are shown. */
export function richPrompt(shows: string[], canSendFiles: boolean): string {
  const files = canSendFiles && shows.some((s) => s === "image" || s === "file");
  return [
    ...ON_THE_WATCH,
    "Start with the result in 1 to 3 short spoken sentences of plain text, about 40 words at most. Only this opening is read aloud and shown first on the watch.",
    "If they have to decide or do something, end the opening with that one thing, as a question they can answer in a few spoken words.",
    "Often the opening is the whole reply. When details help, add them below it in markdown: short headings, lists, tables of up to 3 columns, code blocks and links all show properly. Keep them to about one phone screen.",
    "Sum up long work: what you did, whether it worked, and what is left. Don't paste whole files, logs or diffs; say where they are, and give more when they ask.",
    files
      ? "You can send pictures, videos, PDFs and any other file from this computer, up to 25 MB each: write ![short name](<full path>) on its own line. When the user would rather see or keep something, send it instead of describing it."
      : "You can't send files or pictures yourself. When a picture or page on the web helps, link to it.",
    "The user can send you pictures and files too.",
    "You may set your face by putting a marker before a sentence: <<<happy>>>, <<<sad>>>, <<<surprised>>>, <<<focused>>>, <<<thinking>>>.",
  ].join("\n");
}

/** Tells an agent that reads files itself where they are. */
export function withPaths(text: string, files: ChatFile[]): string {
  if (!files.length) return text;
  const list = files.map((f) => `- ${f.name}: ${f.path}`).join("\n");
  return `${text || "See what I sent."}\n\nThe user attached:\n${list}`;
}
