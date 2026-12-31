import { chmodSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ClaudeCodeAdapter } from "../src/adapters/claude-code.js";
import { changeCopilot, changeGrok, changeHermes, changeKimi, changeOpenClaw, changeOpenCode, serversIn } from "../src/connect.js";
import { fakeCli } from "./fake-cli.js";

// What each real program does with these commands was tried on Dec 30 2026 (versions in connections.ts).
const KEY = 'SECRET"1\\2';
const add = { action: "add", name: "notes", url: "https://example.com/s/SECRET2/mcp?k=SECRET3", key: KEY } as const;

describe("changing an agent's own settings", () => {
  let dir: string;
  beforeEach(() => void (dir = mkdtempSync(join(tmpdir(), "connect-"))));
  afterEach(() => void vi.unstubAllEnvs());

  /** A program that writes what it gets into `file`, as the real ones do. */
  const program = (file: string, text: (args: string[]) => string, code: (args: string[]) => number = () => 0) => {
    const ran: string[] = [];
    const runner = (async (bin: string, args: string[], o: { input?: string }) => {
      ran.push([bin, ...args].join(" ") + (o.input ? ` < ${o.input.trim()}` : ""));
      if (args.includes("add") && code(args) === 0) {
        mkdirSync(dirname(file), { recursive: true });
        writeFileSync(file, text(args), { mode: 0o600 });
      }
      return { code: code(args), stdout: "", stderr: "SECRET" };
    }) as any;
    return { ran, runner };
  };
  const json = (args: string[]) => JSON.stringify({ mcpServers: { [args.at(-2)!]: { url: args.at(-1), headers: Object.fromEntries([args[args.indexOf("--header") + 1]!.split(": ")]) } } });

  it("keeps key and address out of the command, and puts them in the file", async () => {
    vi.stubEnv("COPILOT_HOME", dir);
    const file = join(dir, "mcp-config.json");
    const { ran, runner } = program(file, json);
    const change = changeCopilot({ runner });
    await change(add);
    expect(ran.join()).not.toMatch(/SECRET/);
    expect(ran[0]).toMatch(/^copilot mcp add --transport http --header Authorization: opencoms\w+ notes https:\/\/example\.com\/opencoms\w+$/);
    expect(serversIn(file, "mcpServers").notes).toEqual({ url: add.url, headers: { Authorization: `Bearer ${KEY}` } });
    if (process.platform !== "win32") expect(statSync(file).mode & 0o777).toBe(0o600);
    expect(readdirSync(dir), "nothing left lying around").toEqual(["mcp-config.json"]);
    await change({ action: "switch", name: "notes", on: false });
    await change({ action: "remove", name: "notes" });
    expect(ran.slice(1)).toEqual(["copilot mcp disable notes", "copilot mcp remove notes"]);
  });

  it("takes it out again when its settings aren't where they were expected", async () => {
    vi.stubEnv("COPILOT_HOME", join(dir, "elsewhere"));
    const { ran, runner } = program(join(dir, "mcp-config.json"), json);
    await expect(changeCopilot({ runner })(add)).rejects.toThrow("aren't where");
    expect(ran.at(-1)).toBe("copilot mcp remove notes");
  });

  it("an error says nothing of what the program printed or was given", async () => {
    const { runner } = program(join(dir, "x"), json, () => 1);
    await expect(changeCopilot({ runner })(add)).rejects.toThrow(/^copilot refused it$/);
  });

  it("Grok's TOML, and a key in a header of its own", async () => {
    vi.stubEnv("GROK_HOME", dir);
    const file = join(dir, "config.toml");
    const { ran, runner } = program(file, (a) => `[mcp_servers.${a.at(-2)}]\nurl = "${a.at(-1)}"\n\n[mcp_servers.notes.headers]\n${a[a.indexOf("--header") + 1]!.replace(": ", ' = "')}"\n`);
    await changeGrok({ runner })({ ...add, header: "X-Api-Key" });
    expect(readFileSync(file, "utf8")).toContain(`X-Api-Key = ${JSON.stringify(KEY)}`);
    await changeGrok({ runner })({ action: "remove", name: "notes" });
    expect(ran.at(-1)).toBe("grok mcp remove --scope user notes");
    await expect(changeGrok({ runner })({ action: "switch", name: "notes", on: true })).rejects.toThrow("no switch");
  });

  it("OpenClaw reads its settings again after each change", async () => {
    const { ran, runner } = program(join(dir, "x"), json);
    await changeOpenClaw(runner)({ action: "switch", name: "notes", on: true });
    expect(ran).toEqual(["openclaw mcp configure notes --enable", "openclaw mcp reload"]);
  });

  it("Hermes: one setting after the other, and a yes to its question", async () => {
    vi.stubEnv("HERMES_HOME", dir);
    const file = join(dir, "config.yaml");
    writeFileSync(file, "mcp_servers:\n");
    const ran: string[] = [];
    const runner = (async (bin: string, args: string[], o: { input?: string }) => {
      ran.push([bin, ...args].join(" ") + (o.input ? ` < ${o.input.trim()}` : ""));
      if (args[1] === "set") writeFileSync(file, `${readFileSync(file, "utf8")}${args[2]}: ${args[3]}\n`);
      return { code: 0, stdout: "", stderr: "" };
    }) as any;
    await changeHermes(runner)(add);
    expect(readFileSync(file, "utf8")).toBe(`mcp_servers:\nmcp_servers.notes.url: ${add.url}\nmcp_servers.notes.headers.Authorization: Bearer ${KEY}\n`);
    await changeHermes(runner)({ action: "remove", name: "notes" });
    expect(ran.join()).not.toMatch(/SECRET/);
    expect(ran.at(-1)).toBe("hermes mcp remove notes < y");
    await expect(changeHermes(runner)({ ...add, key: "a #b" })).rejects.toThrow("can't hold");
  });

  it("Kimi Code and OpenCode: only that one entry changes, comments stay", async () => {
    const kimi = join(dir, "kimi", "mcp.json");
    await changeKimi(kimi)(add);
    expect(serversIn(kimi, "mcpServers")).toEqual({ notes: { url: add.url, headers: { Authorization: `Bearer ${KEY}` } } });
    if (process.platform !== "win32") expect(statSync(kimi).mode & 0o777).toBe(0o600);
    await changeKimi(kimi)({ action: "switch", name: "notes", on: false });
    expect(serversIn(kimi, "mcpServers").notes.enabled).toBe(false);
    await changeKimi(kimi)({ action: "remove", name: "notes" });
    expect(serversIn(kimi, "mcpServers")).toEqual({});
    await expect(changeKimi(kimi)({ action: "remove", name: "notes" })).rejects.toThrow("isn't in");

    const files = ["opencode.jsonc", "opencode.json"].map((f) => join(dir, f));
    writeFileSync(files[0]!, '{\n  // mine\n  "model": "x",\n  "mcp": { "old": { "type": "local", "disabled": true } }, // both\n}\n');
    if (process.platform !== "win32") chmodSync(files[0]!, 0o640);
    const change = changeOpenCode(files);
    await change(add);
    await change({ action: "switch", name: "old", on: true });
    expect(serversIn(files[0]!, "mcp")).toEqual({ old: { type: "local", enabled: true }, notes: { type: "remote", url: add.url, headers: { Authorization: `Bearer ${KEY}` } } });
    await change({ action: "remove", name: "old" });
    const text = readFileSync(files[0]!, "utf8");
    expect(text).toContain("// mine");
    expect(text).toContain("// both");
    expect(Object.keys(serversIn(files[0]!, "mcp"))).toEqual(["notes"]);
    if (process.platform !== "win32") expect(statSync(files[0]!).mode & 0o777).toBe(0o640);
    expect(existsSync(files[1]!)).toBe(false);
    writeFileSync(files[0]!, "{ broken");
    await expect(change(add)).rejects.toThrow("can't be read");
    expect(readFileSync(files[0]!, "utf8"), "left as it was").toBe("{ broken");
  });

  it("Claude Code gets the key on its input, and its switch as its own menu does it", async () => {
    const said = join(dir, "said");
    const bin = fakeCli(dir, "claude", `#!/usr/bin/env node
const fs = require("node:fs");
const say = (x) => fs.appendFileSync(${JSON.stringify(said)}, JSON.stringify(x) + "\\n");
if (process.argv[2] === "mcp") {
  say(process.argv.slice(2));
  if (process.argv[3] === "add-json") say(JSON.parse(fs.readFileSync(0, "utf8")));
} else require("node:readline").createInterface({ input: process.stdin }).on("line", (l) => {
  const m = JSON.parse(l);
  if (m.request.subtype === "mcp_toggle") say(m.request);
  process.stdout.write(JSON.stringify({ type: "control_response", response: { subtype: "success", request_id: m.request_id, response: { mcpServers: [], effective: {} } } }) + "\\n");
});
`);
    const a = new ClaudeCodeAdapter({ bin });
    await a.changeConnection(add);
    await a.changeConnection({ action: "switch", name: "notes", on: false });
    await a.changeConnection({ action: "remove", name: "notes" });
    expect(readFileSync(said, "utf8").trim().split("\n").map((l) => JSON.parse(l))).toEqual([
      ["mcp", "add-json", "-s", "user", "notes", "-"],
      { type: "http", url: add.url, headers: { Authorization: `Bearer ${KEY}` } },
      { subtype: "mcp_toggle", serverName: "notes", enabled: false },
      ["mcp", "remove", "notes"],
    ]);
  });
});
