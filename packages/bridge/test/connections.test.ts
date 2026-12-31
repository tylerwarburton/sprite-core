import { mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { askClaudeConnections } from "../src/adapters/claude-code.js";
import { listGrokTools } from "../src/adapters/grok-tools.js";
import { askGemini, askLocal, claudeConnections, codexConnections, copilotConnections, geminiConnections, hermesConnections, kimiFiles, openClawConnections, openCodeConnections } from "../src/connections.js";
import { fakeCli } from "./fake-cli.js";

// The texts are what the real programs printed on Dec 30 2026 (versions in connections.ts), cut to what counts.
describe("what an agent is connected to", () => {
  const SECRET = "http://127.0.0.1:9/mcp?key=SECRET";
  /** Without what may be changed from the phone, which has a test of its own. */
  const plain = (got: unknown) => (Array.isArray(got) ? got.map(({ can: _, ...c }) => c) : got);
  const safe = (got: unknown) => (expect(JSON.stringify(got)).not.toMatch(/SECRET|127\.0\.0\.1|node|\.js/), plain(got));

  it("Claude Code: who answers, and what the person's own rules let run", () => {
    const config = { type: "http", url: SECRET };
    const status = {
      mcpServers: [
        { name: "notes", status: "connected", config, tools: [{ name: "get" }, { name: "drop" }] },
        { name: "my files", status: "failed", error: SECRET, config },
        { name: "claude.ai Gmail", status: "needs-auth", config },
        { name: "slow", status: "pending", config },
        { name: "old", status: "disabled", config },
        { name: "new kind", status: "something-else", config },
        {},
      ],
    };
    const rules = { effective: { permissions: { allow: ["mcp__notes__get", "mcp__my_files", "mcp__claude_ai_Gmail", "mcp__old__*", "Bash(ls)", 3] } } };
    expect(safe(claudeConnections(status, rules))).toEqual([
      { name: "notes", status: "ok", tools: 2, unasked: "some" },
      { name: "my files", status: "failed", unasked: "all" },
      { name: "claude.ai Gmail", status: "signin" },
      { name: "slow", status: "failed" },
      { name: "old", status: "off", unasked: "all" },
      { name: "new kind", status: "set" },
    ]);
    expect(claudeConnections(undefined, undefined)).toEqual([]);
  });

  it("Claude Code: waits for a server that is still starting, and sends no message", async () => {
    const fake = (later: string) => fakeCli(mkdtempSync(join(tmpdir(), "conn-")), "claude", `#!/usr/bin/env node
let n = 0;
require("node:readline").createInterface({ input: process.stdin }).on("line", (l) => {
  const m = JSON.parse(l);
  if (m.type !== "control_request") process.exit(4);
  const response = m.request.subtype === "mcp_status" ? { mcpServers: [{ name: "notes", status: n++ ? ${JSON.stringify(later)} : "pending" }] } : { effective: {} };
  process.stdout.write(JSON.stringify({ type: "control_response", response: { subtype: "success", request_id: m.request_id, response } }) + "\\n");
});
`);
    expect(plain(await askClaudeConnections(fake("connected")))).toEqual([{ name: "notes", status: "ok" }]);
    expect(plain(await askClaudeConnections(fake("pending"), undefined, 100))).toEqual([{ name: "notes", status: "failed" }]);
    await expect(askClaudeConnections(join(tmpdir(), "no-such-claude"))).rejects.toThrow("didn't list");
  });

  it("Codex", () => {
    const data = [
      { name: "notes", serverInfo: { name: "t" }, tools: { get: {}, drop: {} }, toolsError: null, authStatus: "unsupported" },
      { name: "broken", serverInfo: null, tools: {}, toolsError: `failed: ${SECRET}`, authStatus: "unsupported" },
      { name: "mail", serverInfo: null, tools: {}, toolsError: "401", authStatus: "notLoggedIn", httpUrl: SECRET },
      { name: "off", serverInfo: null, tools: {}, toolsError: null, authStatus: "unsupported" },
      { name: "quiet", serverInfo: null, tools: {}, toolsError: null, authStatus: "unsupported" },
      { name: "codex_apps", serverInfo: { name: "x" }, tools: { a: {} }, toolsError: null, authStatus: "bearerToken" },
    ];
    const config = { mcp_servers: { notes: { default_tools_approval_mode: "approve", tools: { drop: { approval_mode: "prompt" } } }, broken: { default_tools_approval_mode: "approve" }, mail: { tools: { read: { approval_mode: "approve" } } }, off: { enabled: false } } };
    expect(safe(codexConnections(data, config))).toEqual([
      { name: "notes", status: "ok", tools: 2, unasked: "some" },
      { name: "broken", status: "failed", unasked: "all" },
      { name: "mail", status: "signin", unasked: "some" },
      { name: "off", status: "off" },
      { name: "quiet", status: "set" },
      { name: "ChatGPT apps", status: "ok", tools: 1 },
    ]);
  });

  it("Copilot knows its servers, not whether they answer", () => {
    const text = JSON.stringify({ mcpServers: { "computer-use": { source: "builtin", enabled: false }, notes: { source: "user", url: SECRET, enabled: true }, old: { source: "user", enabled: false } } });
    expect(safe(copilotConnections(text))).toEqual([{ name: "notes", status: "set" }, { name: "old", status: "off" }]);
    expect(() => copilotConnections("Error: x")).toThrow();
  });

  it("OpenCode", () => {
    const text = `\x1b[0m\r\nT  MCP Servers\n|\n•  ✓ notes \x1b[90mconnected\n|      \x1b[90mnode /tmp/x.js\n|\n●  ✗ my files \x1b[90mfailed\n|      MCP error -32000: Connection closed\n|      \x1b[90m${SECRET}\n|\n•  ○ off \x1b[90mdisabled\n•  ⚠ mail \x1b[90mneeds authentication\n|\n—  4 server(s)\n`;
    expect(safe(openCodeConnections(text))).toEqual([{ name: "notes", status: "ok" }, { name: "my files", status: "failed" }, { name: "off", status: "off" }, { name: "mail", status: "signin" }]);
    expect(openCodeConnections("|\n!  No MCP servers configured\n|")).toEqual([]);
    expect(() => openCodeConnections("notes: fine"), "written differently one day").toThrow("isn't known");
  });

  it("Kimi Code: its own files, and nothing when there are none", () => {
    const [home, cwd] = [mkdtempSync(join(tmpdir(), "kimi-")), mkdtempSync(join(tmpdir(), "kimi-cwd-"))];
    expect(kimiFiles(cwd, home)).toEqual([]);
    writeFileSync(join(home, "mcp.json"), `\uFEFF{"mcpServers":{"notes":{"url":"${SECRET}"},"old":{"enabled":false}}}`);
    mkdirSync(join(cwd, ".kimi-code"));
    writeFileSync(join(cwd, ".kimi-code", "mcp.json"), '{"mcpServers":{"here":{"command":"node"}}}');
    expect(safe(kimiFiles(cwd, home))).toEqual([{ name: "notes", status: "set" }, { name: "old", status: "off" }, { name: "here", status: "set" }]);
    writeFileSync(join(home, "mcp.json"), "{");
    expect(() => kimiFiles(cwd, home)).toThrow();
  });

  it("Gemini", async () => {
    const text = `NAME      TYPE   STATUS    COMMAND/URL\nbroken    stdio  disabled  node /nope.js\nmy notes  http   enabled   ${SECRET}\nmail      http   enabled   ${SECRET}\n`;
    const settings = { permissions: { allow: ["mcp(my notes/get)", "mcp(mail/*)", "command(ls)"] } };
    expect(safe(geminiConnections(text, settings))).toEqual([{ name: "broken", status: "off" }, { name: "my notes", status: "set", unasked: "some" }, { name: "mail", status: "set", unasked: "all" }]);
    expect(geminiConnections("No MCP servers configured.\n", undefined)).toEqual([]);
    expect(() => geminiConnections("something else", undefined)).toThrow("isn't known");
    const runner = (async () => ({ code: 1, stdout: "", stderr: SECRET })) as any;
    const e: Error = await askGemini({ runner, settings: join(tmpdir(), "none.json") }).catch((x) => x);
    expect(safe(e.message)).toBe("agy mcp list failed (exit 1)");
  });

  it("OpenClaw and Hermes, only when they run on this computer", async () => {
    const status = JSON.stringify({ servers: [{ name: "broken", enabled: true, launch: SECRET }, { name: "notes", enabled: true }, { name: "off", enabled: false }] });
    const probe = `a line of its own\n${JSON.stringify({ servers: { notes: { launch: SECRET, tools: 2 } }, diagnostics: [{ serverName: "broken", message: SECRET }] }, null, 2)}\n`;
    expect(safe(openClawConnections(status, probe))).toEqual([{ name: "broken", status: "failed" }, { name: "notes", status: "ok", tools: 2 }, { name: "off", status: "off" }]);

    const table = `\n  MCP Servers:\n\n  Name             Transport                      Tools        Status    \n  ──────────────── ────────────────────────────── ──────────── ──────────\n  notes            node /tmp/x.js                 all          \x1b[32m✓ enabled\x1b[0m\n  a-rather-long-server-name http://127.0.0.1:9/mcp?ke...   all          ✗ disabled\n\n`;
    expect(safe(hermesConnections(table))).toEqual([{ name: "notes", status: "set" }, { name: "a-rather-long-server-name", status: "off" }]);
    expect(hermesConnections("\n  No MCP servers configured.\n")).toEqual([]);

    const ran: string[] = [];
    const runner = (async (bin: string, args: string[]) => (ran.push(`${bin} ${args.join(" ")}`), { code: args[1] === "probe" ? 1 : 0, stdout: bin === "hermes" ? table : args[1] === "probe" ? probe : status, stderr: "" })) as any;
    const here = async () => true;
    expect(await askLocal("openclaw", "http://192.0.2.5:18789", runner, here), "another computer").toBeUndefined();
    expect(await askLocal("openclaw", "https://localhost.example.com", runner, here)).toBeUndefined();
    expect(await askLocal("hermes", "http://127.0.0.1:8642/v1", runner, async () => false), "its program isn't here").toBeUndefined();
    expect(ran).toEqual([]);
    expect(await askLocal("openclaw", "http://127.0.0.1:18789", runner, here)).toHaveLength(3);
    expect(await askLocal("hermes", "http://localhost:8642/v1", runner, here)).toHaveLength(2);
    expect(ran).toEqual(["openclaw mcp status --json", "openclaw mcp probe --json", "hermes mcp list"]);
  });

  it("Grok: also the servers that don't answer, are off, or have a name it can't use", async () => {
    const out: Record<string, { code: number; stdout: string; stderr?: string }> = {
      "inspect --json": { code: 0, stdout: JSON.stringify({ mcpServers: ["notes", "broken", "off", "dot.name", "a-b-c", "my-mail"].map((name) => ({ name, target: SECRET })) }) },
      "mcp list-tools notes": { code: 0, stdout: "Tools for notes (2):\n- get ()\n- drop ()\n" },
      "mcp list-tools a-b-c": { code: 0, stdout: "Tools for a-b-c (1):\n- get ()\n" },
      "mcp list-tools my-mail": { code: 0, stdout: "Tools for my-mail (0):\n" },
      "mcp list-tools off": { code: 1, stdout: "", stderr: "Failed to list tools: MCP server 'off' is not started: disabled in config" },
    };
    let seen: unknown;
    const said: string[] = [];
    await listGrokTools(async (args) => out[args.join(" ")] ?? { code: 1, stdout: "", stderr: SECRET }, (m) => said.push(m), (c) => (seen = c));
    expect(safe(seen)).toEqual([{ name: "notes", status: "ok", tools: 2 }, { name: "broken", status: "failed" }, { name: "off", status: "off" }, { name: "dot.name", status: "name" }, { name: "a-b-c", status: "name" }, { name: "my-mail", status: "ok", tools: 0 }]);
    expect(said).toEqual(["Grok: broken didn't list its tools"]);
  });

  it("what may be changed from the phone: only what is in the person's own settings", async () => {
    const can = (list: unknown) => Object.fromEntries((list as { name: string; can?: string[] }[]).map((c) => [c.name, c.can?.join() ?? ""]));
    const claude = ["user", "local", "project", "claudeai", undefined].map((scope, i) => ({ name: `s${i}`, status: "connected", scope }));
    expect(can(claudeConnections({ mcpServers: [...claude, { name: "--all", scope: "user" }] }, {}))).toEqual({ s0: "switch,remove", s1: "switch,remove", s2: "switch", s3: "switch", s4: "switch", "--all": "" });
    expect(can(codexConnections([{ name: "notes" }, { name: "a.b" }, { name: "codex_apps" }], { mcp_servers: { notes: {}, "a.b": {} } }))).toEqual({ notes: "switch,remove", "a.b": "", "ChatGPT apps": "" });
    expect(can(copilotConnections('{"mcpServers":{"notes":{"source":"user"},"here":{"source":"workspace"}}}'))).toEqual({ notes: "switch,remove", here: "" });
    const own = join(process.env.GROK_HOME || join(homedir(), ".grok"), "config.toml");
    let grok: unknown;
    const servers = [["notes", own], ["theirs", "/somewhere/.claude.json"]].map(([name, path]) => ({ name, source: { path } }));
    await listGrokTools(async (args) => ({ code: 0, stdout: args[0] === "inspect" ? JSON.stringify({ mcpServers: servers }) : `Tools for ${args[2]} (0):\n` }), () => {}, (c) => (grok = c));
    expect(can(grok)).toEqual({ notes: "remove", theirs: "" });
  });
});
