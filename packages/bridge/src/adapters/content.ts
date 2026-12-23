import { readFileSync } from "node:fs";
import { isPicture, isText, type ChatFile } from "../files.js";
import type { ChatMsg } from "./types.js";

/** Pictures sent again with every message, for services that remember nothing. */
const KEEP_PICTURES = 6;
/** Most of a text file that goes into a message */
const MAX_TEXT = 100_000;

export const dataUrl = (f: ChatFile) => `data:${f.mime};base64,${readFileSync(f.path).toString("base64")}`;

export const readable = (f: ChatFile) => {
  try {
    readFileSync(f.path);
    return true;
  } catch {
    return false; // deleted after a week
  }
};

/** The pictures to send: every one in the latest message, then the newest earlier ones. */
export function pictures(turns: ChatMsg[]): Set<ChatFile> {
  const latest = turns.at(-1)?.files?.filter(isPicture) ?? [];
  const earlier = turns.slice(0, -1).flatMap((t) => t.files ?? []).filter(isPicture);
  const room = Math.max(0, KEEP_PICTURES - latest.length);
  return new Set([...(room ? earlier.slice(-room) : []), ...latest].filter(readable));
}

/** The message's words, with text files written out and any other file at least named. */
export function textWithFiles(m: ChatMsg, sent: (f: ChatFile) => boolean): string {
  const rest = (m.files ?? []).filter((f) => !sent(f));
  const extra = rest.map((f) => {
    if (!isText(f) || !readable(f)) return `[Attached: ${f.name}, which you can't open]`;
    const text = readFileSync(f.path, "utf8");
    return `<file name=${JSON.stringify(f.name)}>\n${text.slice(0, MAX_TEXT)}${text.length > MAX_TEXT ? "\n[cut here]" : ""}\n</file>`;
  });
  return [m.content || (m.files?.length ? "See what I sent." : ""), ...extra].filter(Boolean).join("\n\n");
}
