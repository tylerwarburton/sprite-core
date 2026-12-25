import type { ActionRequest } from "./types.js";

/** An action waiting for a yes, as the Agent Client Protocol describes it (`session/request_permission`). */
export interface AcpPermission {
  toolCall?: { title?: string; kind?: string; rawInput?: unknown };
  options?: { optionId: string; kind: string }[];
}

/** Said elsewhere already, or nothing a person decides on. */
const QUIET = new Set(["description", "commands"]);
const TITLE: Record<string, string> = { read: "Read a file", delete: "Delete a file", move: "Move a file", fetch: "Go online", search: "Search" };
const firstLine = (s: string) => s.split("\n")[0]!.slice(0, 200);
const str = (v: unknown) => (typeof v === "string" && v ? v : undefined);

/**
 * What the agent asks for, for a person who never saw its tools, and the answer
 * that allows exactly that, once. Undefined when it can't be shown or can't be
 * allowed just once, so the answer is no.
 * Whatever isn't known here is shown as it came.
 */
export function describeAcp(p: AcpPermission): { ask: ActionRequest; yes: string } | undefined {
  const yes = p.options?.find((o) => o.kind === "allow_once")?.optionId;
  const c = p.toolCall;
  if (!yes || !c) return;
  const raw = c.rawInput && typeof c.rawInput === "object" && !Array.isArray(c.rawInput) ? (c.rawInput as Record<string, unknown>) : {};
  const used = new Set(QUIET);
  const take = (key: string) => (used.add(key), str(raw[key]));
  /** the parts nobody has read yet, so nothing is allowed unseen */
  const rest = () => {
    const left = Object.entries(raw).filter(([k, v]) => !used.has(k) && v !== undefined && v !== null && v !== false && v !== "");
    return left.length ? JSON.stringify(Object.fromEntries(left), null, 2) : undefined;
  };
  const whole = (...parts: (string | undefined)[]) => [...parts, rest()].filter(Boolean).join("\n\n");

  if (c.kind === "execute") {
    const command = take("command");
    if (!command) return;
    return { ask: { title: "Run a command", summary: firstLine(str(raw.description) ?? command), text: whole(command) }, yes };
  }
  if (c.kind === "edit") {
    const file = take("fileName");
    const diff = take("diff")?.trim();
    // Without the change itself there is nothing to decide on.
    if (!file || !diff) return;
    return { ask: { title: "Change a file", summary: file, text: whole(file, diff) }, yes };
  }
  const name = str(c.title);
  const text = whole(name);
  if (!text) return;
  return { ask: { title: TITLE[c.kind ?? ""] ?? "Use a tool", summary: firstLine(name ?? text), text }, yes };
}
