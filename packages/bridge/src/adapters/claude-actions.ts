import type { ActionRequest } from "./types.js";

/** What Claude Code is about to do, for a person who never saw its tools. Nothing it was given is left out. */
export function describeAction(tool: string, input: Record<string, unknown>, about?: string): ActionRequest {
  const str = (k: string) => (typeof input[k] === "string" ? (input[k] as string) : "");
  /** the parts of the input that the text doesn't show yet */
  const rest = (...known: string[]) =>
    Object.entries(input)
      .filter(([k, v]) => !known.includes(k) && v !== undefined && v !== false)
      .map(([k, v]) => `\n${k}: ${typeof v === "string" ? v : JSON.stringify(v)}`)
      .join("");
  switch (tool) {
    case "Bash":
    case "PowerShell":
      return { title: "Run a command", summary: str("description") || firstLine(str("command")), text: str("command") + rest("command", "description") };
    case "Write":
      return { title: "Write a file", summary: str("file_path"), text: `${str("file_path")}\n\n${str("content")}${rest("file_path", "content")}` };
    case "Edit":
      return {
        title: "Change a file",
        summary: str("file_path"),
        text: `${str("file_path")}\n\nOld:\n${str("old_string")}\n\nNew:\n${str("new_string")}${rest("file_path", "old_string", "new_string")}`,
      };
    case "Read":
      return { title: "Read a file", summary: str("file_path"), text: str("file_path") + rest("file_path") };
    case "WebFetch":
      return { title: "Open a web page", summary: str("url"), text: str("url") + rest("url") };
    default: {
      const mcp = /^mcp__(.+?)__(.+)$/.exec(tool);
      const name = mcp ? `${words(mcp[2]!)} (${words(mcp[1]!.replace(/^claude_ai_/, ""))})` : tool;
      return { title: `Use ${name}`, summary: about || name, text: rest().trim() || name };
    }
  }
}

const firstLine = (s: string) => s.split("\n")[0]!.slice(0, 200);
const words = (s: string) => s.replace(/_/g, " ").trim();

/**
 * Connectors from the person's Claude account reach their mail, calendar and files. This rule makes Claude Code ask
 * before each use, whatever the mode: an ask rule also counts in its auto and bypassPermissions modes (tried with
 * 2.1.358). OpenComs then allows by itself what only reads.
 */
export const ASK_CONNECTORS = JSON.stringify({ permissions: { ask: ["mcp__claude_ai_*"] } });

/** As Claude Code writes a server's or tool's name inside a tool name, give or take repeated underscores. */
const inToolName = (s: unknown) => String(s).replace(/[^A-Za-z0-9-]+/g, "_");

/** Does the connector itself say that this tool only reads? `status` is claude's answer to `mcp_status`. No clear yes is a no. */
export function onlyReads(tool: string, status: unknown): boolean {
  if (!tool.startsWith("mcp__claude_ai_")) return false;
  const servers = (status as { mcpServers?: { name?: unknown; tools?: { name?: unknown; annotations?: { readOnly?: unknown } }[] }[] } | undefined)?.mcpServers;
  if (!Array.isArray(servers)) return false;
  const same = servers.flatMap((s) => (Array.isArray(s.tools) ? s.tools : []).filter((t) => inToolName(`mcp__${s.name}__${t.name}`) === inToolName(tool)));
  return same.length > 0 && same.every((t) => t.annotations?.readOnly === true);
}
