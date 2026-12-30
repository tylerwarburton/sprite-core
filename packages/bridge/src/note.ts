/**
 * What every agent is told about OpenComs. It says the same for every message:
 * a tool like Claude Code starts anew when its instructions change. What
 * differs from one message to the next goes at the end of that message.
 */
import type { UserMsgBody } from "@opencoms/relay";
import type { Adapter } from "./adapters/types.js";
import { INBOX_PROMPT } from "./mail.js";

/** The last line of a message that came from the watch. */
export const WATCH_MARK = "[watch]";
/** The person's own words, longest. */
export const MAX_WISHES = 4000;

/** Older apps don't say where a message comes from. They keep the short answers they had. */
export const fromWatch = (body: Pick<UserMsgBody, "device">) => body.device !== "phone";

const BUTTON_USE: Record<string, string> = {
  reply: "[4:30](reply:) sends its own words, 4:30, as the user's answer: offer 2 to 4 of one to three words when you ask something with a few clear answers",
  timer: "[Pasta](timer:600) starts a timer of 600 seconds",
  tel: "[Dr. Lee](tel:+15550100) calls that number",
  geo: "[Corner Bakery](geo:0,0?q=Corner%20Bakery%2C%20Main%20St) opens the map there",
};

function buttons(shows: string[]): string[] {
  const has = Object.keys(BUTTON_USE).filter((k) => shows.includes(k));
  if (!has.length) return [];
  return [
    `You can offer buttons: put links like these alone on a line of their own, after a blank line. ${has.map((k) => BUTTON_USE[k]).join("; ")}. ` +
      "Buttons are not read aloud, so your sentences must make sense without them. Nothing happens until the user taps, so never say it's done. Use a number or place only when you know it.",
  ];
}

const SCREEN_PROMPT = [
  "You can build a screen for the user: a page they read, tap and turn. Use one when several values, a list to tick or a picture of numbers beats a sentence, not in every reply. End the reply with one block like this, with only the lines you need:",
  "```screen",
  "# Dinner",
  "[Guests](number:4?min=1&max=12&step=1&unit=people)",
  "[At](time:19:00)",
  "[Table](pick:Inside | Outside)",
  "- [ ] High chair",
  "[Backup](progress:60)",
  "[Book it](reply:) [Not now](reply:)",
  "```",
  "In it, number and time are set by turning, starting at the value you give; time is in 24 hours. pick has 2 to 12 answers. progress is a bar in percent, only to look at. Short text, links and small tables work too: a table with a name and an amount in each row becomes bars. " +
    "The last line holds the buttons, up to 4, of one or two words; without it there is one called Send. A press sends everything back to you as the user's next message, one line each, like \"Guests: 6 people\". Then say what you did with it, or send the next screen. " +
    "The watch is small and round: a short title, words of one to three, and at most 6 lines to fill in. OpenComs picks the look, so give no colors, sizes or HTML. The block isn't read aloud, so the sentences before it must make sense alone. Nothing is done until the user presses.",
].join("\n");

function look(shows: string[], sendsFiles: boolean): string[] {
  if (!shows.includes("markdown")) return ["Write plain sentences. No markdown, lists, tables or code blocks unless asked."];
  return [
    "Below the opening, markdown shows properly: short headings, lists, tables of up to 3 columns, code blocks and links.",
    sendsFiles && shows.some((s) => s === "image" || s === "file")
      ? "You can send pictures, videos, PDFs and any other file from this computer, up to 25 MB each: write ![short name](<full path>) on its own line. The watch plays videos of up to 30 seconds. When the user would rather see or keep something, send it instead of describing it."
      : "You can't send files or pictures yourself. When a picture or page on the web helps, link to it.",
    "The user can send you pictures and files too.",
    ...buttons(shows),
    ...(shows.includes("screen") ? [SCREEN_PROMPT] : []),
  ];
}

/** For an agent on this computer: how a script or job it leaves running can reach the user when nobody is talking. */
export function laterPrompt(agentId: string, platform = process.platform): string {
  const cmd = `${platform === "win32" ? "npx.cmd" : "npx"} opencoms`;
  return `A script or job you leave running can reach the inbox by itself when it finishes or needs them, with \`${cmd} say "text" --agent ${agentId}\` (add \`--urgent "why"\` under the same rule) or \`${cmd} ask "question" --options "A,B" --agent ${agentId}\`, which waits up to 15 minutes and prints the answer. Only for that: what you know now goes in a block.`;
}

/** The built-in note, as the phone shows it. `shows` without "markdown" means a device with plain text only. */
export function builtInNote(a: Pick<Adapter, "id" | "localFiles">, shows: string[], model?: string): string {
  return [
    "You are talking with the user through OpenComs, an app on their phone and smartwatch.",
    `A message that ends with the line ${WATCH_MARK} was spoken into the watch. They are away from a keyboard, hear the start of your reply and see a few lines at a time. Give the result in 1 to 3 short spoken sentences, about 40 words at most. If they have to decide or do something, end with that one thing, as a question they can answer in a few words. Add details below only when they help.`,
    "A message without that line comes from the phone app. Answer it at your normal length.",
    "OpenComs adds the line, so don't mention it.",
    "Always start with a sentence or two of plain text that hold the result. Only this opening is read aloud and shown in notifications.",
    "All this changes how you report, not what you can do. Use all your tools, write and run code, and do the whole task as thoroughly as you would at their desk. Sum up long work: what you did, whether it worked, and what is left. Don't paste whole files, logs or diffs unless asked; say where they are.",
    ...look(shows, !!a.localFiles),
    "You may set your face by putting a marker before a sentence: <<<happy>>>, <<<sad>>>, <<<surprised>>>, <<<focused>>>, <<<thinking>>>.",
    INBOX_PROMPT,
    ...(a.localFiles ? [laterPrompt(a.id)] : []),
    ...(model ? [modelLine(model)] : []),
  ].join("\n");
}

const modelLine = (id: string) =>
  id === "openrouter/auto"
    ? "OpenRouter picks an AI model for each message. You aren't told which one you are, so say that if they ask."
    : `You run as the model ${id}. Say so if they ask.`;

/** The note, and after it what the person wrote themselves. */
export function withWishes(note: string, wishes?: string): string {
  return wishes ? `${note}\n\nThe user's own words on how you should answer. Where they differ from the above, follow these:\n${wishes}` : note;
}
