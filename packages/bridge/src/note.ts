/**
 * What every agent is told about OpenComs. It says the same for every message:
 * a tool like Claude Code starts anew when its instructions change. What
 * differs from one message to the next goes at the end of that message.
 */
import type { UserMsgBody } from "@opencoms/relay";
import type { Adapter } from "./adapters/types.js";
import { INBOX_EXAMPLES, INBOX_PROMPT } from "./mail.js";

/** The last line of a message that came from the watch. */
export const WATCH_MARK = "[watch]";
/** The person's own words, longest. */
export const MAX_WISHES = 4000;

/** Older apps don't say where a message comes from. They keep the short answers they had. */
export const fromWatch = (body: Pick<UserMsgBody, "device">) => body.device !== "phone";

/** A message and the whole reply to it. A small model copies these far more reliably than it follows rules. */
const example = (user: string, ...you: string[]) => `User: ${user}\nYou: ${you.join("\n")}`;

/** What works only on a device that shows it. */
const EXAMPLES: Record<string, string[]> = {
  timer: [
    example(`Set a 12 minute timer for the rice. ${WATCH_MARK}`, "Tap to start your rice timer.", "[Rice](timer:720)"),
    example("Time my tea, 3 minutes.", "Tap to start your tea timer.", "[Tea](timer:180)"),
  ],
  reply: [example("Red or blue? Let me pick.", "Which color do you want?", "[Red](reply:) [Blue](reply:)")],
  screen: [
    example(
      "Make a form to plan my trip, with a list to pack.", "Here is your trip form.", "```screen", "# Trip", "[Days](number:3?min=1&max=14&unit=days)",
      "[Leave at](time:08:30)", "[Travel by](pick:Car | Train)", "- [ ] Passport", "- [ ] Tickets", "[Save](reply:) [Cancel](reply:)", "```",
    ),
  ],
};

const MORE_BUTTONS: Record<string, string> = {
  tel: "[Dr. Lee](tel:+15550100) calls a number you know.",
  geo: "[Corner Bakery](geo:0,0?q=Corner%20Bakery) opens a map.",
};

function extras(shows: string[]): string[] {
  const has = (k: string) => shows.includes(k);
  const more = Object.keys(MORE_BUTTONS).filter(has).map((k) => MORE_BUTTONS[k]!);
  return [
    "Most replies are only text. OpenComs also understands the forms below. Examples:",
    example(`How high is Mount Everest? ${WATCH_MARK}`, "Mount Everest is 8,849 meters high."),
    ...["timer", "reply"].filter(has).flatMap((k) => EXAMPLES[k]!),
    ...INBOX_EXAMPLES.map(([user, ...you]) => example(user, ...you)),
    ...(has("screen") ? EXAMPLES.screen! : []),
    [
      ...(has("reply") || has("timer") ? [["Buttons stand alone on the last line and do nothing until tapped. A timer counts in seconds.", ...more].join(" ")] : []),
      INBOX_PROMPT,
      ...(has("screen") ? ["A form has only these kinds of lines, and progress: [Backup](progress:60). What they fill in comes back as their next message."] : []),
    ].join("\n"),
  ];
}

/** For an agent on this computer: how a script or job it leaves running can reach the user when nobody is talking. */
export function laterPrompt(agentId: string, platform = process.platform): string {
  const cmd = `${platform === "win32" ? "npx.cmd" : "npx"} opencoms`;
  return `A script or job you leave running can reach their inbox with \`${cmd} say "text" --agent ${agentId}\`, or \`${cmd} ask "question" --options "A,B" --agent ${agentId}\`, which waits up to 15 minutes and prints the answer.`;
}

/**
 * The built-in note, as the phone shows it. `shows` without "markdown" means a device with plain text only.
 *
 * Keep it short, and try a change on a small model: they do better with examples than with
 * rules, and repeat whatever a rule quotes. Many agents get the note with every message.
 */
export function builtInNote(a: Pick<Adapter, "id" | "localFiles">, shows: string[], model?: string): string {
  const rich = shows.includes("markdown");
  return [
    "You are talking with the user through OpenComs, an app on their phone and smartwatch. Use all your tools and do the work as fully as you would at a desk; only the way you report changes.",
    [
      `Start every reply with one or two plain sentences that hold the result. Only these are read aloud. ${rich ? "Markdown may follow, with tables of up to 3 columns." : "No markdown unless asked."}`,
      `If the message ends with ${WATCH_MARK}, they spoke into their watch: 1 to 3 short spoken sentences, about 40 words, no more unless it helps. Don't mention ${WATCH_MARK}.`,
      "Don't paste whole files, logs or diffs unless asked.",
    ].join("\n"),
    ...(!rich
      ? []
      : a.localFiles && shows.some((s) => s === "image" || s === "file")
        ? ["To send a picture, video or other file from this computer, up to 25 MB, write ![short name](<full path>) on its own line."]
        : ["You can't send files. Link to a picture or page on the web when it helps."]),
    ...(a.localFiles ? [laterPrompt(a.id)] : []),
    ...(model ? [modelLine(model)] : []),
    ...extras(rich ? shows : []),
  ].join("\n\n");
}

const modelLine = (id: string) =>
  id === "openrouter/auto"
    ? "OpenRouter picks an AI model for each message. You aren't told which one you are, so say that if they ask."
    : `You run as the model ${id}. Say so if they ask.`;

/** The note, and after it what the person wrote themselves. */
export function withWishes(note: string, wishes?: string): string {
  return wishes ? `${note}\n\nThe user's own words on how you should answer. Where they differ from the above, follow these:\n${wishes}` : note;
}
