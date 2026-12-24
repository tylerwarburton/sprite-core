import type { ActionRequest } from "./types.js";

export interface FileChange { path: string; kind?: { type?: string; move_path?: string | null }; diff?: string }

const CHANGE: Record<string, string> = { add: "New file", delete: "Delete", update: "Change" };
const firstLine = (s: string) => s.split("\n")[0]!.slice(0, 200);

/**
 * What Codex asks for, for a person who never saw its tools, and the answer
 * that allows exactly that, once. Undefined when the request can't be shown
 * whole, so it can't be allowed either.
 */
export function describeCodex(method: string, p: any, changes?: FileChange[]): { ask: ActionRequest; yes: object } | undefined {
  const reason = typeof p.reason === "string" ? p.reason : "";
  if (method === "item/commandExecution/requestApproval") {
    if (p.kind && p.kind !== "command") return;
    const net = p.networkApprovalContext;
    const parts = [p.command, net && `Connects to ${net.host} (${net.protocol})`, p.cwd && `In ${p.cwd}`, p.additionalPermissions && `Extra access: ${JSON.stringify(p.additionalPermissions)}`];
    if (!p.command && !net) return;
    return { ask: { title: net ? "Go online" : "Run a command", summary: reason || (net ? net.host : firstLine(p.command)), text: parts.filter(Boolean).join("\n\n") }, yes: { decision: "accept" } };
  }
  if (method === "item/fileChange/requestApproval") {
    if (!changes?.length) return;
    const text = changes.map((c) => `${CHANGE[c.kind?.type ?? ""] ?? "Change"}: ${c.path}${c.kind?.move_path ? ` → ${c.kind.move_path}` : ""}\n${c.diff ?? ""}`).join("\n\n");
    return {
      ask: { title: changes.length > 1 ? `Change ${changes.length} files` : "Change a file", summary: reason || changes[0]!.path, text: text + (p.grantRoot ? `\n\nMay also change everything in ${p.grantRoot}` : "") },
      yes: { decision: "accept" },
    };
  }
  if (method === "item/permissions/requestApproval") {
    const permissions = Object.fromEntries(Object.entries(p.permissions ?? {}).filter(([, v]) => v !== null));
    if (!Object.keys(permissions).length) return;
    return { ask: { title: "Get more access", summary: reason || "For this task", text: JSON.stringify(permissions, null, 2) }, yes: { permissions, scope: "turn" } };
  }
  if (method === "mcpServer/elicitation/request") {
    // Only "may I use this tool?". A form or a sign-in page needs more than a yes.
    if (p._meta?.codex_approval_kind !== "mcp_tool_call" || p.mode === "url" || Object.keys(p.requestedSchema?.properties ?? {}).length) return;
    const text = [p.message, p._meta.tool_params && JSON.stringify(p._meta.tool_params, null, 2)].filter(Boolean).join("\n\n");
    return { ask: { title: `Use ${p.serverName}`, summary: firstLine(String(p.message ?? "")), text }, yes: { action: "accept", content: null, _meta: null } };
  }
}
