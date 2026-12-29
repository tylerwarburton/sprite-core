import type { ActionRequest } from "./types.js";

/** What an agent says about something it does. */
export interface AcpCall { toolCallId?: string; title?: string; kind?: string; rawInput?: unknown; content?: unknown; locations?: unknown }

/** An action waiting for a yes, as the Agent Client Protocol describes it (`session/request_permission`). */
export interface AcpPermission {
  toolCall?: AcpCall;
  options?: { optionId: string; kind: string }[];
}

/** Said elsewhere already, or nothing a person decides on. */
const QUIET = new Set(["description", "commands", "toolSummary", "WaitMsBeforeAsync", "NotificationTimeoutSeconds"]);
const TITLE: Record<string, string> = { read: "Read a file", delete: "Delete a file", move: "Move a file", fetch: "Go online", search: "Search" };
const firstLine = (s: string) => s.split("\n")[0]!.slice(0, 200);
const str = (v: unknown) => (typeof v === "string" && v ? v : undefined);
type Fields = Record<string, unknown>;
const fields = (v: unknown): Fields | undefined => (v && typeof v === "object" && !Array.isArray(v) && Object.keys(v).length ? (v as Fields) : undefined);

/** Kimi Code sends what a tool was given as JSON text. Half of it doesn't parse, so it can't pass for all of it. */
function given(content: unknown): Fields | undefined {
  const text = Array.isArray(content) && content.length === 1 ? str(content[0]?.content?.text) : undefined;
  try {
    return text ? fields(JSON.parse(text)) : undefined;
  } catch {
    return undefined;
  }
}

/**
 * What the agent asks for, for a person who never saw its tools, and the answer
 * that allows exactly that, once. Undefined when it can't be shown or can't be
 * allowed just once, so the answer is no.
 * Whatever isn't known here is shown as it came. `before` is what the agent said
 * about the same action earlier, for one whose question leaves that out.
 */
export function describeAcp(p: AcpPermission, before?: AcpCall): { ask: ActionRequest; yes: string } | undefined {
  const yes = p.options?.find((o) => o.kind === "allow_once")?.optionId;
  const c = p.toolCall;
  if (!yes || !c) return;
  const own = fields(c.rawInput);
  const raw = own ?? fields(before?.rawInput) ?? given(before?.content) ?? {};
  const kind = c.kind ?? before?.kind;
  const used = new Set(QUIET);
  const take = (key: string) => (used.add(key), str(raw[key]));
  /** the parts nobody has read yet, so nothing is allowed unseen */
  const unread = () => Object.entries(raw).filter(([k, v]) => !used.has(k) && v !== undefined && v !== null && v !== false && v !== "");
  const rest = () => {
    const left = unread();
    return left.length ? JSON.stringify(Object.fromEntries(left), null, 2) : undefined;
  };
  const whole = (...parts: (string | undefined)[]) => [...parts, rest()].filter(Boolean).join("\n\n");

  if (kind === "execute") {
    const command = take("command") ?? take("CommandLine");
    // Google's tool calls a connected tool "execute" too, and names it in what it was given.
    const tool = str(raw.ToolName);
    if (!command && tool) {
      const server = str(raw.ServerName);
      const { ToolName: _t, ServerName, Arguments, ...others } = raw;
      // Only what is empty or already in the name may go unshown.
      const left = { ...(server ? {} : { ServerName }), ...(JSON.stringify(Arguments) === "{}" ? {} : { Arguments }), ...others };
      const name = server ? `${tool} (${server})` : tool;
      const more = JSON.stringify(left, null, 2);
      return { ask: { title: "Use a tool", summary: firstLine(name), text: more === "{}" ? name : `${name}\n\n${more}` }, yes };
    }
    if (!command) return;
    return { ask: { title: "Run a command", summary: firstLine(str(raw.description) ?? str(raw.toolSummary) ?? command), text: whole(command) }, yes };
  }
  if (kind === "edit") {
    const whatItWasGiven = !own || "Path" in own;
    const file = take("fileName") ?? take("filepath") ?? take("path") ?? take("Path");
    const diff = take("diff")?.trim();
    // Copilot and OpenCode send the change as a diff, Kimi Code and Antigravity as what the tool was given.
    const change = !whatItWasGiven ? [] : unread().map(([k, v]) => `${k}:\n${typeof v === "string" ? v : JSON.stringify(v, null, 2)}`);
    // Without the change itself there is nothing to decide on.
    if (!file || !(diff || change.length)) return;
    return { ask: { title: "Change a file", summary: file, text: diff ? whole(file, diff) : [file, ...change].join("\n\n") }, yes };
  }
  const name = str(c.title);
  // Named, but nothing says what it would do with it.
  if (!own && c.rawInput === undefined && !fields(raw)) return;
  const text = whole(name);
  if (!text) return;
  return { ask: { title: TITLE[kind ?? ""] ?? "Use a tool", summary: firstLine(name ?? text), text }, yes };
}
