import { describe, expect, it } from "vitest";
import { allBut, isToolName, listGrokTools, toolNote, toolRules } from "../src/adapters/grok-tools.js";

/** Grok's pattern language, as far as we use it: *, ? and [!abc]. */
const glob = (p: string) => new RegExp("^" + p.replace(/\[!([^\]]+)\]|\*|\?|[^]/g, (c, not?: string) => (not ? `[^${not}]` : c === "*" ? "[^]*" : c === "?" ? "[^]" : c.replace(/[^\w]/g, "\\$&"))) + "$");
const refused = (patterns: string[]) => {
  const all = patterns.map(glob);
  return (name: string) => all.some((r) => r.test(name));
};

describe("which connected tools Grok may use", () => {
  it("refuses every name but the allowed ones, also of servers nobody listed", () => {
    const allowed = ["kb__kb_search", "kb__kb_search_all", "kb__kb_get", "mobile-ai__hub_search", "a-b__get-x"];
    const no = refused(allBut(allowed));
    for (const a of allowed) expect(no(a), a).toBe(false);
    const names = new Set(["user-Quo__send", "crm__execute_tool", "paralith__wallet", "kb__kb_note", "KB__KB_SEARCH", "*", "kb__*"]);
    for (const a of allowed)
      for (let i = 0; i <= a.length; i++)
        for (const c of ["", "_", "-", "s", "Z", "kb", "é"]) names.add(a.slice(0, i) + c).add(a.slice(0, i) + c + a.slice(i)).add(a.slice(0, i) + c + a.slice(i + 1));
    for (const n of names) if (n && !allowed.includes(n)) expect(no(n), n).toBe(true);
  });

  it("matches what was tried on a real grok 2.0.25", () => {
    const p = allBut(["kb__kb_stats"]);
    expect(p).toHaveLength(24);
    expect(p.slice(0, 3)).toEqual(["[!k]*", "k[!b]*", "k"]);
  });

  it("stays closed when anything is uncertain", () => {
    const closed = ["--deny", "MCPTool(*)"];
    expect(toolRules([], "2.0.25")).toEqual({ args: closed, open: [] });
    for (const v of [undefined, "2.0.24", "2.1.0", "3.0.0", "1.0.106"]) expect(toolRules(["kb__kb_search"], v)).toMatchObject({ args: closed, open: [], closed: expect.any(String) });
    expect(toolRules(["*", "kb__*", "kb", "kb__a)", ""], "2.0.25").args).toEqual(closed);
    const many = Array.from({ length: 400 }, (_, i) => `server${i}__tool_with_a_long_name_${i}`);
    expect(toolRules(many, "2.0.25")).toMatchObject({ args: closed, open: [], closed: expect.stringContaining("Too many") });
  });

  it("a realistic list fits in a Windows command", () => {
    const kb = "day fact facts get guide note append queue search stats timeline who".split(" ").map((x) => `kb__kb_${x}`);
    const more = ["learn_tools", "list_object_metadata_names", "list_skills", "search_help_center"].map((x) => `crm__${x}`).concat(["groupList", "integrationList", "postsListTool", "videoStatusTool"].map((x) => `postiz__${x}`));
    const r = toolRules([...kb, ...more], "2.0.30");
    expect(r.open).toHaveLength(20);
    expect(r.args.join(" ").length).toBeLessThan(12_000);
  });

  it("takes only whole tool names", () => {
    for (const ok of ["kb__kb_search", "mobile-ai__hub_search", "my_server__x"]) expect(isToolName(ok), ok).toBe(true);
    for (const bad of ["kb", "kb__", "__x", "kb__*", "kb__a b", "kb__[a]", 3, undefined]) expect(isToolName(bad), String(bad)).toBe(false);
  });

  it("tells Grok to say what to do about a blocked tool", () => {
    expect(toolNote({ open: [] })).toMatch(/none work here.*Turn it on in the OpenComs phone app/);
    expect(toolNote({ open: ["kb__get"] })).toContain("only these work here: kb__get.");
    expect(toolNote({ open: [], blocked: "version" })).toContain("until OpenComs supports this version");
  });

  it("lists the tools of every server that answers", async () => {
    const out: Record<string, { code: number; stdout: string }> = {
      "inspect --json": { code: 0, stdout: JSON.stringify({ mcpServers: [{ name: "kb" }, { name: "mobile-ai" }, { name: "crm" }, { name: "a b" }, { name: "--help" }, {}] }) },
      "mcp list-tools kb": { code: 0, stdout: "Tools for kb (3):\r\n- kb_get (ref)\r\n- kb_guide ()\r\n- kb_note\r\n" },
      "mcp list-tools mobile-ai": { code: 0, stdout: "Tools for mobile-ai (1):\n- hub_search (query)\n  - looks like one: x\n" },
      "mcp list-tools crm": { code: 1, stdout: "" },
    };
    const said: string[] = [];
    const ask = async (args: string[]) => out[args.join(" ")] ?? Promise.reject(new Error(`unexpected ${args.join(" ")}`));
    expect(await listGrokTools(ask, (m) => said.push(m))).toEqual(["kb__kb_get", "kb__kb_guide", "kb__kb_note", "mobile-ai__hub_search"]);
    expect(said).toEqual(["Grok: crm didn't list its tools"]);
    out["inspect --json"] = { code: 0, stdout: "{}" };
    expect(await listGrokTools(ask)).toEqual([]);
    out["inspect --json"] = { code: 0, stdout: '{"mcpServers":[{"name":"crm"}]}' };
    await expect(listGrokTools(ask)).rejects.toThrow("no server answered");
  });
});
