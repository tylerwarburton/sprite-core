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
    const allowed = ["db__db_search", "db__db_search_all", "db__db_get", "home-box__tools_search", "a-b__get-x"];
    const no = refused(allBut(allowed));
    for (const a of allowed) expect(no(a), a).toBe(false);
    const names = new Set(["user-Mail__send", "app__execute_tool", "bank__pay", "db__db_note", "DB__DB_SEARCH", "*", "db__*"]);
    for (const a of allowed)
      for (let i = 0; i <= a.length; i++)
        for (const c of ["", "_", "-", "s", "Z", "db", "é"]) names.add(a.slice(0, i) + c).add(a.slice(0, i) + c + a.slice(i)).add(a.slice(0, i) + c + a.slice(i + 1));
    for (const n of names) if (n && !allowed.includes(n)) expect(no(n), n).toBe(true);
  });

  it("matches what was tried on a real grok 2.0.25", () => {
    const p = allBut(["db__db_stats"]);
    expect(p).toHaveLength(24);
    expect(p.slice(0, 3)).toEqual(["[!d]*", "d[!b]*", "d"]);
  });

  it("stays closed when anything is uncertain", () => {
    const closed = ["--deny", "MCPTool(*)"];
    expect(toolRules([], "2.0.25")).toEqual({ args: closed, open: [] });
    for (const v of [undefined, "2.0.24", "2.1.0", "3.0.0", "1.0.106"]) expect(toolRules(["db__db_search"], v)).toMatchObject({ args: closed, open: [], closed: expect.any(String) });
    expect(toolRules(["*", "db__k*", "!db__*", "db", "db__a)", ""], "2.0.25").args).toEqual(closed);
    const many = Array.from({ length: 400 }, (_, i) => `server${i}__tool_with_a_long_name_${i}`);
    expect(toolRules(many, "2.0.25", [], 12_000)).toMatchObject({ args: closed, open: [], closed: expect.stringContaining("Too many") });
  });

  it("opens a whole server, and nothing that only looks like it", () => {
    const r = toolRules(["db__*", "!db__db_note", "app__list", "db__db_get"], "2.0.25");
    expect(r.open).toEqual(["all of db except db__db_note", "app__list"]);
    const patterns = r.args.filter((a) => a !== "--deny").map((a) => /^MCPTool\((.*)\)$/.exec(a)![1]!);
    const no = refused(patterns);
    for (const ok of ["db__db_get", "db__one_it_adds_later", "db__db_note2", "app__list"]) expect(no(ok), ok).toBe(false);
    for (const bad of ["db__db_note", "db", "db_", "db2__x", "db_x__y", "DB__x", "k__db_get", "adb__x", "app__list_all", "app__lis", "user-Mail__send"]) expect(no(bad), bad).toBe(true);
    expect(toolRules(["!db__db_note"], "2.0.25")).toEqual({ args: ["--deny", "MCPTool(*)"], open: [] });
    expect(toolRules(["db__*"], "2.1.0")).toMatchObject({ blocked: "version", args: ["--deny", "MCPTool(*)"] });
  });

  describe("a dash in a name", () => {
    // Read letter by letter from grok 2.0.30's own refusals on Dec 30 2026: home-box's tools_search is "home__box-tools_search" there.
    const seen = (server: string, tool: string) => `${server}-${tool}`.replace("-", "__");
    const refusal = (rules: string[], known?: string[] | null) => refused(toolRules(rules, "2.0.30", known).args.filter((a) => a !== "--deny").map((a) => a.slice(8, -1)));
    /** in the new and in the old spelling */
    const both = (server: string, tool: string) => [seen(server, tool), `${server}__${tool}`];

    it("spells the name like grok 2.0.30 does", () => {
      expect(seen("home-box", "tools_search")).toBe("home__box-tools_search");
      expect(seen("db", "db_stats")).toBe("db__db_stats");
      expect(seen("homebox_two", "x")).toBe("homebox_two__x");
    });

    it("a whole server works, and the rest stays refused", () => {
      const no = refusal(["home-box__*", "!home-box__tools_call", "!home-box__tools-do", "db__db_get"], ["home-box", "app-x", "db"]);
      for (const n of [...both("home-box", "tools_search"), ...both("home-box", "new"), "db__db_get"]) expect(no(n), n).toBe(false);
      for (const n of [...both("home-box", "tools_call"), ...both("home-box", "tools-do"), "home__box-tools_do", ...both("app-x", "list"), ...both("home", "x"), ...both("home", "air"), ...both("home-boxy", "x"), ...both("homebox", "x"), ...both("home_box", "x"), ...both("db", "db_note"), "user-Mail__send"]) expect(no(n), n).toBe(true);
    });

    it("a single tool works, and the rest stays refused", () => {
      const no = refusal(["home-box__tools_search"], ["home-box", "db"]);
      for (const n of both("home-box", "tools_search")) expect(no(n), n).toBe(false);
      for (const n of [...both("home-box", "tools_call"), ...both("home-box", "tools_search2"), ...both("home-box", "tools_searc"), ...both("home", "tools_search"), ...both("db", "x")]) expect(no(n), n).toBe(true);
    });

    it("servers that look alike to grok stay closed", () => {
      for (const known of [["home", "home-box", "db"], ["home-box", "home-box-two", "db"]]) {
        const rules = ["home-box__*", "db__*"];
        const r = toolRules(rules, "2.0.30", known);
        expect(r).toMatchObject({ open: ["all of db"], shut: [{ server: "home-box", why: "alike" }] });
        expect(toolNote(r)).toContain("home-box is off because its name is too much like another server's");
        const no = refusal(rules, known);
        for (const n of both("home-box", "x")) expect(no(n), n).toBe(true);
        expect(no("db__get")).toBe(false);
      }
      // All of "home" would open "home-box" too. One of its tools with a plain name can't.
      expect(toolRules(["home__*"], "2.0.30", ["home", "home-box"])).toMatchObject({ args: ["--deny", "MCPTool(*)"], open: [] });
      expect(toolRules(["home__box-x"], "2.0.30", ["home", "home-box"]).open).toEqual([]);
      const no = refusal(["home__get"], ["home", "home-box"]);
      expect(no("home__get")).toBe(false);
      for (const n of both("home-box", "get")) expect(no(n), n).toBe(true);
      expect(toolRules(["my-mail__*", "my_mail__*"], "2.0.30", ["my-mail", "my_mail"]).shut, "these two aren't alike").toBeUndefined();
    });

    it("stays closed with two dashes, or when grok can't list its servers", () => {
      const r = toolRules(["home-box-two__*", "home-box-two__x"], "2.0.30", ["home-box-two"]);
      expect(r).toMatchObject({ args: ["--deny", "MCPTool(*)"], open: [], shut: [{ why: "dashes" }] });
      expect(toolNote(r)).toContain("more than one dash");
      expect(toolRules(["my-mail__x", "db__*", "app__list"], "2.0.30", null)).toMatchObject({ open: ["app__list"], shut: [{ server: "db", why: "unlisted" }, { server: "my-mail", why: "unlisted" }] });
      expect(needsServers(["db__db_get", "!db__x-y"])).toBe(false);
      for (const x of ["my-mail__y", "db__*", "db__x-y"]) expect(needsServers([x]), x).toBe(true);
    });
  });

  it("sixteen whole servers fit, also in a Windows command", () => {
    const servers = ["db", "home-box", "app", "posts", "github", "gmail", "calendar", "drive", "figma", "notion", "stripe", "home-assistant", "playwright", "n8n", "chat", "crawler"];
    const r = toolRules([...servers.map((s) => `${s}__*`), ...servers.map((s) => `!${s}__delete_all`)], "2.0.25", [], 12_000);
    expect(r.blocked).toBeUndefined();
    expect(r.args.join(" ").length).toBeLessThan(12_000);
  });

  it("a realistic list fits in a Windows command", () => {
    const db = "day fact facts get guide note append queue search stats timeline who".split(" ").map((x) => `db__db_${x}`);
    const more = ["learn_tools", "list_object_metadata_names", "list_skills", "search_help_center"].map((x) => `app__${x}`).concat(["groupList", "integrationList", "postsListTool", "videoStatusTool"].map((x) => `posts__${x}`));
    const r = toolRules([...db, ...more], "2.0.30");
    expect(r.open).toHaveLength(20);
    expect(r.args.join(" ").length).toBeLessThan(12_000);
  });

  it("takes only whole tool names", () => {
    for (const ok of ["db__db_search", "home-box__tools_search", "my_server__x"]) expect(isToolName(ok), ok).toBe(true);
    for (const bad of ["db", "db__", "__x", "db__*", "db__a b", "db__[a]", 3, undefined]) expect(isToolName(bad), String(bad)).toBe(false);
  });

  it("tells Grok to say what to do about a blocked tool", () => {
    expect(toolNote({ open: [] })).toMatch(/none work here.*Turn it on in the OpenComs phone app/);
    expect(toolNote({ open: ["db__get"] })).toContain("only these work here: db__get.");
    expect(toolNote({ open: [], blocked: "version" })).toContain("until OpenComs supports this version");
  });

  it("lists the tools of every server that answers", async () => {
    const out: Record<string, { code: number; stdout: string }> = {
      "inspect --json": { code: 0, stdout: JSON.stringify({ mcpServers: [{ name: "db" }, { name: "home-box" }, { name: "app" }, { name: "a b" }, { name: "--help" }, {}] }) },
      "mcp list-tools db": { code: 0, stdout: "Tools for db (3):\r\n- db_get (ref)\r\n- db_guide ()\r\n- db_note\r\n" },
      "mcp list-tools home-box": { code: 0, stdout: "Tools for home-box (1):\n- tools_search (query)\n  - looks like one: x\n" },
      "mcp list-tools app": { code: 1, stdout: "" },
    };
    const said: string[] = [];
    const ask = async (args: string[]) => out[args.join(" ")] ?? Promise.reject(new Error(`unexpected ${args.join(" ")}`));
    expect(await listGrokTools(ask, (m) => said.push(m))).toEqual(["db__db_get", "db__db_guide", "db__db_note", "home-box__tools_search"]);
    expect(said).toEqual(["Grok: app didn't list its tools"]);
    out["inspect --json"] = { code: 0, stdout: "{}" };
    expect(await listGrokTools(ask)).toEqual([]);
    out["inspect --json"] = { code: 0, stdout: '{"mcpServers":[{"name":"app"}]}' };
    await expect(listGrokTools(ask)).rejects.toThrow("no server answered");
  });
});

describe("switching tools and whole servers", () => {
  const known = ["db__a", "db__b", "app__x"];
  const go = (rules: string[], ...steps: [string, boolean][]) => steps.reduce((r, [what, on]) => switched(r, what, on, known), rules);

  it("a server's switch takes its single tools with it", () => {
    expect(go(["db__a", "app__x"], ["db__*", true])).toEqual(["app__x", "db__*"]);
    expect(go(["db__*", "!db__a", "app__x"], ["db__*", false])).toEqual(["app__x"]);
    expect(go(["db__*", "!db__a"], ["db__*", true])).toEqual(["db__*"]);
  });

  it("one tool can stay off inside a server that is on", () => {
    expect(go(["db__*"], ["db__a", false])).toEqual(["!db__a", "db__*"]);
    expect(go(["db__*"], ["db__a", false], ["db__a", true])).toEqual(["db__*"]);
    expect(go(["db__*"], ["db__a", false], ["db__b", false]), "nothing left, so a new tool must not be on by itself").toEqual([]);
    expect(go([], ["db__a", true], ["db__b", true], ["db__a", false])).toEqual(["db__b"]);
  });

  it("reads only rules it knows", () => {
    for (const ok of ["db__*", "home-box__*", "!db__a"]) expect(isRule(ok), ok).toBe(true);
    for (const bad of ["*", "__*", "db*", "db_*", "db__a*", "!db__*", "!", "db__x__*", "[a]__*"]) expect(isRule(bad), bad).toBe(false);
    expect(isWhole("db__db_get")).toBe(false);
  });
});
