import { expect, it, onTestFinished, vi } from "vitest";
import { openPage, pageAddress, reachTools, type ReachWorld, setReach } from "../src/reach.js";

const URL = "https://relay.example/mcp/p_1/secret";

function world(here: string[], fail: string[] = [], files: Record<string, string> = {}) {
  const ran: string[] = [];
  const w: ReachWorld = {
    has: async (c) => here.includes(c),
    run: async (cmd, args, input) => {
      ran.push([cmd, ...args].join(" "));
      if (cmd === "hermes") return { code: 0, stderr: "", stdout: hermes(args, input) };
      return args.includes("add") && fail.includes(cmd) ? { code: 1, stdout: "", stderr: `bad server ${URL}\nmore` } : { code: 0, stdout: "", stderr: "" };
    },
    read: async (f) => Object.entries(files).find(([name]) => f.endsWith(name))?.[1],
    write: (f, text) => void (files[f.includes("opencode") ? "opencode.jsonc" : "mcp.json"] = text),
    copy: async (text) => (ran.push(`copy ${text}`), !fail.includes("copy")),
    open: (url) => void ran.push(`open ${url}`),
    noDesktop: () => fail.includes("desktop"),
  };
  // What Hermes 0.19.0 printed. It ends with 0 whatever happens.
  let known = false;
  function hermes(args: string[], input?: string) {
    const answers = (input ?? "").split("\n");
    if (args[1] === "remove") return known && answers[0] === "" ? ((known = false), "  Remove server 'opencoms'? [Y/n]:   \x1b[32m✓ Removed 'opencoms' from config\x1b[0m\n") : "  \x1b[31m✗ Server 'opencoms' not found in config.\x1b[0m\n";
    if (answers[0] !== "n") return "  API key / Bearer token: ";
    if (fail.includes("hermes")) return `\n  \x1b[31m✗ Failed to connect: ${args.at(-1)} refused\x1b[0m\n  Save config anyway (you can test later)? [y/N]: `;
    known = answers[1] === "";
    return "  ✓ Connected! Found 6 tool(s) from 'opencoms':\n  Enable all 6 tools? [Y/n/select]: \n  \x1b[32m✓ Saved 'opencoms' to /h/.hermes/config.yaml (6/6 tools enabled)\x1b[0m\n";
  }
  return { w, ran, files };
}

it("answers Hermes' questions, and believes what it says over how it ends", async () => {
  const { w, ran } = world(["claude", "hermes"]);
  expect(await reachTools(w)).toEqual([{ vendor: "claude", name: "Claude Code" }, { vendor: "hermes", name: "Hermes Agent" }]);
  const lines = async (url?: string) => (await setReach(url, w, "hermes")).map((l) => l.line);
  expect(await lines()).toEqual(["Hermes Agent: wasn't connected"]);
  expect(await lines(URL)).toEqual(["Hermes Agent: connected"]);
  expect(await lines()).toEqual(["Hermes Agent: removed"]);
  expect(ran.filter((r) => r.startsWith("claude"))).toEqual([]);
  expect(ran).toContain(`hermes mcp add opencoms --url ${URL}`);
  expect(await setReach(URL, world(["hermes"], ["hermes"]).w)).toEqual([{ name: "Hermes Agent", ok: false, line: "Hermes Agent: couldn't connect (Failed to connect: <address> refused)" }]);
});

it("connects the tools that are here, replacing an older address", async () => {
  const { w, ran } = world(["claude", "codex", "grok"]);
  expect((await setReach(URL, w)).map((l) => l.ok)).toEqual([true, true, true]);
  expect(ran).toEqual([
    "claude mcp remove --scope user opencoms", `claude mcp add --transport http --scope user opencoms ${URL}`,
    "codex mcp remove opencoms", `codex mcp add opencoms --url ${URL}`,
    "grok mcp remove opencoms", `grok mcp add --transport http opencoms ${URL}`,
  ]);
});

it("says what failed without the address", async () => {
  const { w } = world(["claude", "codex"], ["codex"]);
  const lines = await setReach(URL, w);
  expect(lines[1]).toEqual({ name: "Codex and the ChatGPT desktop app", ok: false, line: "Codex and the ChatGPT desktop app: couldn't connect (bad server <address>)" });
  expect(JSON.stringify(lines)).not.toContain("secret");
});

it("takes it back, and leaves tools alone that aren't here", async () => {
  const { w, ran } = world(["grok"]);
  expect(await setReach(undefined, w)).toEqual([{ name: "Grok Build", ok: true, line: "Grok Build: removed" }]);
  expect(ran).toEqual(["grok mcp remove opencoms"]);
  expect(await setReach(URL, world([]).w)).toEqual([]);
});

it("knows each tool's own command", async () => {
  const { w, ran } = world(["copilot", "agy", "openclaw"]);
  await setReach(URL, w);
  expect(ran.filter((r) => r.includes("add"))).toEqual([
    `copilot mcp add --transport http opencoms ${URL}`,
    `agy mcp add --type http opencoms ${URL}`,
    `openclaw mcp add opencoms --transport streamable-http --url ${URL}`,
  ]);
});

it("edits a settings file where there is no command, and keeps the rest of it", async () => {
  const { w, ran, files } = world(["kimi", "opencode"], [], {
    "mcp.json": '{"mcpServers":{"mine":{"url":"https://a.example"}},"other":1}',
    "opencode.jsonc": `{"theme":"x","mcp":{"opencoms":{"type":"remote","url":"${URL}"},"mine":{}}}`,
  });
  expect((await setReach(URL, w)).map((l) => l.ok)).toEqual([true, true]);
  expect(JSON.parse(files["mcp.json"]!)).toEqual({ mcpServers: { mine: { url: "https://a.example" }, opencoms: { url: URL } }, other: 1 });
  expect(ran).toEqual([`opencode mcp add opencoms --url ${URL}`]);
  expect((await setReach(undefined, w)).map((l) => l.line)).toEqual(["OpenCode: removed", "Kimi Code: removed"]);
  expect(JSON.parse(files["mcp.json"]!)).toEqual({ mcpServers: { mine: { url: "https://a.example" } }, other: 1 });
  expect(JSON.parse(files["opencode.jsonc"]!)).toEqual({ theme: "x", mcp: { mine: {} } });
  expect((await setReach(undefined, w)).map((l) => l.line)).toEqual(["OpenCode: wasn't connected", "Kimi Code: wasn't connected"]);
});

it("doesn't touch a settings file it can't read whole", async () => {
  const text = `{ // mine\n "mcp": {"opencoms": {}} }`;
  const { w, files } = world(["opencode"], [], { "opencode.jsonc": text });
  expect((await setReach(undefined, w))[0]).toMatchObject({ ok: false, line: expect.stringMatching(/yourself/) });
  expect(files["opencode.jsonc"]).toBe(text);
});

it("opens the vendor's page with the address ready to paste, once for several taps", async () => {
  const { w, ran } = world([]);
  vi.useFakeTimers({ toFake: ["Date"] });
  onTestFinished(() => void vi.useRealTimers());
  expect(await openPage("gemini", URL, world([], ["desktop"]).w)).toMatch(/no desktop/);
  for (let i = 0; i < 5; i++) expect(await openPage("chatgpt", URL, w)).toBeUndefined();
  expect(await openPage("grok", URL, w)).toBeUndefined();
  expect(await openPage("claude", URL, w)).toBeUndefined();
  expect(ran).toEqual([
    `copy ${URL}`, "open https://chatgpt.com/plugins", `copy ${URL}`,
    `open https://claude.ai/customize/connectors?modal=add-custom-connector&connectorName=OpenComs&connectorUrl=${encodeURIComponent(URL)}`,
  ]);
  vi.setSystemTime(Date.now() + 20_000);
  await openPage("chatgpt", URL, w);
  expect(ran.filter((r) => r.startsWith("open https://chatgpt"))).toHaveLength(2);
  const none = world([], ["copy"]);
  expect(await openPage("gemini", URL, none.w)).toMatch(/couldn't copy/);
  expect(none.ran).toEqual([`copy ${URL}`]);
});

it("hands on nothing that isn't an address", async () => {
  const { w, ran } = world(["claude"]);
  for (const bad of ["--help", "https://x.example/a b", "https://x.example/a&calc", "file:///etc/passwd"]) {
    await expect(setReach(bad, w)).rejects.toThrow("isn't an address");
    await expect(openPage("chatgpt", bad, w)).rejects.toThrow("isn't an address");
  }
  expect(ran).toEqual([]);
});

it("says so when one may still have the address", async () => {
  const { w } = world(["claude", "codex", "grok"]);
  const said: Record<string, string> = { claude: "No user-scoped MCP server found with name: opencoms", codex: "config.toml is locked", grok: "" };
  w.run = async (cmd) => ({ code: 1, stdout: "", stderr: said[cmd]! });
  expect(await setReach(undefined, w)).toEqual([
    { name: "Claude Code", ok: true, line: "Claude Code: wasn't connected" },
    { name: "Codex and the ChatGPT desktop app", ok: false, line: "Codex and the ChatGPT desktop app: couldn't remove it (config.toml is locked)" },
    { name: "Grok Build", ok: false, line: "Grok Build: couldn't remove it" },
  ]);
});

it("leaves the key out for agents that can sign in, when the relay lets them", async () => {
  const asked: string[] = [];
  const relay = (status: number) => (async (u: string) => {
    asked.push(u);
    return new Response(null, { status });
  }) as unknown as typeof fetch;
  expect(await pageAddress("claude", URL, relay(200))).toBe("https://relay.example/mcp/p_1");
  expect(asked).toEqual(["https://relay.example/.well-known/oauth-protected-resource/mcp/p_1"]);
  expect(await pageAddress("chatgpt", URL, relay(404))).toBe(URL);
  expect(await pageAddress("gemini", URL, relay(200))).toBe(URL);
  expect(asked).toHaveLength(2);
});
