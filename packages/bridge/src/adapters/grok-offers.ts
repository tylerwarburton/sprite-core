import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import http from "node:http";
import type { AddressInfo } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { GROK_ENV, GROK_NO_MCP } from "../usage.js";
import type { run } from "./spawn.js";

/** Tried by hand, tool by tool, December 25, 2026. Any other version is asked what it offers before it's relied on. */
const TRIED = ["1.0.120", "2.0.25"];

/** Grok's tools that only look things up. Using a connected tool has rules of its own (grok-tools.ts). */
const LOOKING = new Set([
  "read_file", "list_dir", "grep", "web_search", "web_fetch", "todo_write", "search_tool", "use_tool",
  "Read", "Glob", "Grep", "WebSearch", "WebFetch", "TodoWrite", "GetMcpTools", "ListMcpResources", "FetchMcpResource", "CallMcpTool",
]);

/**
 * The tools this grok gives its model when it's started with `args`. grok can't list them, so for one message it talks
 * to a stand-in on this computer that only notes them: no account, no plan, nothing of the person's, and an empty
 * folder of its own. Undefined when it didn't get that far.
 */
export async function grokOffers(ask: typeof run, bin: string, args: string[], timeoutMs = 60_000): Promise<string[] | undefined> {
  const names = new Set<string>();
  let asked = false;
  const server = http.createServer((q, r) => {
    let body = "";
    q.on("data", (d: Buffer) => (body += d.toString())).on("end", () => {
      if (q.method === "GET") return void r.setHeader("content-type", "application/json").end(JSON.stringify({ object: "list", data: [{ id: "check", object: "model" }] }));
      let j: { stream?: boolean; tools?: { name?: string; function?: { name?: string } }[] } = {};
      try {
        j = JSON.parse(body);
      } catch {
        // not a question to the model
      }
      const tools = (j.tools ?? []).map((t) => t.function?.name ?? t.name ?? "?");
      // A request on the side, to name the conversation, has only this one.
      if (tools.length && String(tools) !== "session_title") {
        asked = true;
        for (const t of tools) names.add(t);
      }
      const base = { id: "check", created: 1, model: "check", usage: { prompt_tokens: 1, completion_tokens: 1, total_tokens: 2 } };
      const said = { role: "assistant", content: "ok" };
      if (!j.stream) return void r.setHeader("content-type", "application/json").end(JSON.stringify({ ...base, object: "chat.completion", choices: [{ index: 0, message: said, finish_reason: "stop" }] }));
      r.setHeader("content-type", "text/event-stream");
      r.end(`data: ${JSON.stringify({ ...base, object: "chat.completion.chunk", choices: [{ index: 0, delta: said, finish_reason: "stop" }] })}\n\ndata: [DONE]\n\n`);
    });
  });
  const root = mkdtempSync(join(tmpdir(), "opencoms-grok-"));
  try {
    await new Promise<void>((ok, no) => server.once("error", no).listen(0, "127.0.0.1", ok));
    const home = join(root, "home"), cwd = join(root, "work");
    for (const d of [home, cwd]) mkdirSync(d);
    const url = `http://127.0.0.1:${(server.address() as AddressInfo).port}/v1`;
    writeFileSync(join(home, "config.toml"), `[models]\ndefault = "check"\n\n[model.check]\nmodel = "check"\nname = "Check"\nbase_url = "${url}"\napi_key = "none"\napi_backend = "chat_completions"\n`);
    await ask(bin, ["-p", "Say ok", ...args, "--deny", "MCPTool(*)"], { cwd, env: { ...GROK_ENV, ...GROK_NO_MCP, GROK_HOME: home, GROK_DISABLE_AUTO_UPDATE: "1" }, timeoutMs });
  } catch {
    // whatever it said before that still counts
  } finally {
    server.closeAllConnections();
    server.close();
    try {
      rmSync(root, { recursive: true, force: true, maxRetries: 3 });
    } catch {
      // Windows: something still has it open. It holds nothing of the person's.
    }
  }
  return asked ? [...names] : undefined;
}

/** Does this grok, started with `args`, get only tools that look things up? No means: don't start it. */
export async function onlyLooks(version: string | undefined, offers: () => Promise<string[] | undefined>, log: (m: string) => void = () => {}): Promise<boolean> {
  if (version && TRIED.includes(version)) return true;
  const got = await offers();
  const more = got?.filter((t) => !LOOKING.has(t));
  if (got && !more!.length) return true;
  log(`Grok ${version ?? "(unknown version)"} ${got ? `would still have ${more!.join(", ")}` : "couldn't be checked"}, so it isn't started while it may not change things`);
  return false;
}
