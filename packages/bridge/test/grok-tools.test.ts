import { describe, expect, it } from "vitest";
import { allBut, listGrokTools, needsServers, toolNote, toolRules } from "../src/adapters/grok-tools.js";
import { isRule, isToolName, isWhole, switched } from "../src/tool-rules.js";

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
    expect(toolRules(["*", "kb__k*", "!kb__*", "kb", "kb__a)", ""], "2.0.25").args).toEqual(closed);
    const many = Array.from({ length: 400 }, (_, i) => `server${i}__tool_with_a_long_name_${i}`);
    expect(toolRules(many, "2.0.25", [], 12_000)).toMatchObject({ args: closed, open: [], closed: expect.stringContaining("Too many") });
  });

  it("opens a whole server, and nothing that only looks like it", () => {
    const r = toolRules(["kb__*", "!kb__kb_note", "crm__list", "kb__kb_get"], "2.0.25");
    expect(r.open).toEqual(["all of kb except kb__kb_note", "crm__list"]);
    const patterns = r.args.filter((a) => a !== "--deny").map((a) => /^MCPTool\((.*)\)$/.exec(a)![1]!);
    const no = refused(patterns);
    for (const ok of ["kb__kb_get", "kb__one_it_adds_later", "kb__kb_note2", "crm__list"]) expect(no(ok), ok).toBe(false);
    for (const bad of ["kb__kb_note", "kb", "kb_", "kb2__x", "kb_x__y", "KB__x", "k__kb_get", "akb__x", "crm__list_all", "crm__lis", "user-Quo__send"]) expect(no(bad), bad).toBe(true);
    expect(toolRules(["!kb__kb_note"], "2.0.25")).toEqual({ args: ["--deny", "MCPTool(*)"], open: [] });
    expect(toolRules(["kb__*"], "2.1.0")).toMatchObject({ blocked: "version", args: ["--deny", "MCPTool(*)"] });
  });

  describe("a dash in a name", () => {
    // Read letter by letter from grok 2.0.30's own refusals on Dec 30 2026: mobile-ai's hub_search is "mobile__ai-hub_search" there.
    const seen = (server: string, tool: string) => `${server}-${tool}`.replace("-", "__");
    const refusal = (rules: string[], known?: string[] | null) => refused(toolRules(rules, "2.0.30", known).args.filter((a) => a !== "--deny").map((a) => a.slice(8, -1)));
    /** in the new and in the old spelling */
    const both = (server: string, tool: string) => [seen(server, tool), `${server}__${tool}`];

    it("spells the name like grok 2.0.30 does", () => {
      expect(seen("mobile-ai", "hub_search")).toBe("mobile__ai-hub_search");
      expect(seen("kb", "kb_stats")).toBe("kb__kb_stats");
      expect(seen("mobileai_grok", "x")).toBe("mobileai_grok__x");
    });

    it("a whole server works, and the rest stays refused", () => {
      const no = refusal(["mobile-ai__*", "!mobile-ai__hub_call", "!mobile-ai__hub-do", "kb__kb_get"], ["mobile-ai", "crm-x", "kb"]);
      for (const n of [...both("mobile-ai", "hub_search"), ...both("mobile-ai", "new"), "kb__kb_get"]) expect(no(n), n).toBe(false);
      for (const n of [...both("mobile-ai", "hub_call"), ...both("mobile-ai", "hub-do"), "mobile__ai-hub_do", ...both("crm-x", "list"), ...both("mobile", "x"), ...both("mobile", "air"), ...both("mobile-air", "x"), ...both("mobileai", "x"), ...both("mobile_ai", "x"), ...both("kb", "kb_note"), "user-Quo__send"]) expect(no(n), n).toBe(true);
    });

    it("a single tool works, and the rest stays refused", () => {
      const no = refusal(["mobile-ai__hub_search"], ["mobile-ai", "kb"]);
      for (const n of both("mobile-ai", "hub_search")) expect(no(n), n).toBe(false);
      for (const n of [...both("mobile-ai", "hub_call"), ...both("mobile-ai", "hub_search2"), ...both("mobile-ai", "hub_searc"), ...both("mobile", "hub_search"), ...both("kb", "x")]) expect(no(n), n).toBe(true);
    });

    it("servers that look alike to grok stay closed", () => {
      for (const known of [["mobile", "mobile-ai", "kb"], ["mobile-ai", "mobile-ai-two", "kb"]]) {
        const rules = ["mobile-ai__*", "kb__*"];
        const r = toolRules(rules, "2.0.30", known);
        expect(r).toMatchObject({ open: ["all of kb"], shut: [{ server: "mobile-ai", why: "alike" }] });
        expect(toolNote(r)).toContain("mobile-ai is off because its name is too much like another server's");
        const no = refusal(rules, known);
        for (const n of both("mobile-ai", "x")) expect(no(n), n).toBe(true);
        expect(no("kb__get")).toBe(false);
      }
      // All of "mobile" would open "mobile-ai" too. One of its tools with a plain name can't.
      expect(toolRules(["mobile__*"], "2.0.30", ["mobile", "mobile-ai"])).toMatchObject({ args: ["--deny", "MCPTool(*)"], open: [] });
      expect(toolRules(["mobile__ai-x"], "2.0.30", ["mobile", "mobile-ai"]).open).toEqual([]);
      const no = refusal(["mobile__get"], ["mobile", "mobile-ai"]);
      expect(no("mobile__get")).toBe(false);
      for (const n of both("mobile-ai", "get")) expect(no(n), n).toBe(true);
      expect(toolRules(["my-mail__*", "my_mail__*"], "2.0.30", ["my-mail", "my_mail"]).shut, "these two aren't alike").toBeUndefined();
    });

    it("stays closed with two dashes, or when grok can't list its servers", () => {
      const r = toolRules(["mobile-ai-grok__*", "mobile-ai-grok__x"], "2.0.30", ["mobile-ai-grok"]);
      expect(r).toMatchObject({ args: ["--deny", "MCPTool(*)"], open: [], shut: [{ why: "dashes" }] });
      expect(toolNote(r)).toContain("more than one dash");
      expect(toolRules(["my-mail__x", "kb__*", "crm__list"], "2.0.30", null)).toMatchObject({ open: ["crm__list"], shut: [{ server: "kb", why: "unlisted" }, { server: "my-mail", why: "unlisted" }] });
      expect(needsServers(["kb__kb_get", "!kb__x-y"])).toBe(false);
      for (const x of ["my-mail__y", "kb__*", "kb__x-y"]) expect(needsServers([x]), x).toBe(true);
    });
  });

  it("sixteen whole servers fit, also in a Windows command", () => {
    const servers = ["kb", "mobile-ai", "crm", "postiz", "github", "gmail", "calendar", "drive", "figma", "notion", "stripe", "home-assistant", "playwright", "n8n", "beeper", "firecrawl"];
    const r = toolRules([...servers.map((s) => `${s}__*`), ...servers.map((s) => `!${s}__delete_all`)], "2.0.25", [], 12_000);
    expect(r.blocked).toBeUndefined();
    expect(r.args.join(" ").length).toBeLessThan(12_000);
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

describe("switching tools and whole servers", () => {
  const known = ["kb__a", "kb__b", "crm__x"];
  const go = (rules: string[], ...steps: [string, boolean][]) => steps.reduce((r, [what, on]) => switched(r, what, on, known), rules);

  it("a server's switch takes its single tools with it", () => {
    expect(go(["kb__a", "crm__x"], ["kb__*", true])).toEqual(["crm__x", "kb__*"]);
    expect(go(["kb__*", "!kb__a", "crm__x"], ["kb__*", false])).toEqual(["crm__x"]);
    expect(go(["kb__*", "!kb__a"], ["kb__*", true])).toEqual(["kb__*"]);
  });

  it("one tool can stay off inside a server that is on", () => {
    expect(go(["kb__*"], ["kb__a", false])).toEqual(["!kb__a", "kb__*"]);
    expect(go(["kb__*"], ["kb__a", false], ["kb__a", true])).toEqual(["kb__*"]);
    expect(go(["kb__*"], ["kb__a", false], ["kb__b", false]), "nothing left, so a new tool must not be on by itself").toEqual([]);
    expect(go([], ["kb__a", true], ["kb__b", true], ["kb__a", false])).toEqual(["kb__b"]);
  });

  it("reads only rules it knows", () => {
    for (const ok of ["kb__*", "mobile-ai__*", "!kb__a"]) expect(isRule(ok), ok).toBe(true);
    for (const bad of ["*", "__*", "kb*", "kb_*", "kb__a*", "!kb__*", "!", "kb__x__*", "[a]__*"]) expect(isRule(bad), bad).toBe(false);
    expect(isWhole("kb__kb_get")).toBe(false);
  });
});
