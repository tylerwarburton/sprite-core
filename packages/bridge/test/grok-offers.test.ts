import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { grokOffers } from "../src/adapters/grok-offers.js";
import type { run } from "../src/adapters/spawn.js";

/** Stands in for grok: reads its settings like grok does and sends the model these requests. */
function grok(...requests: object[]) {
  const seen = { home: "", args: [] as string[] };
  const ask = (async (_bin: string, args: string[], o: { env: Record<string, string> }) => {
    Object.assign(seen, { home: o.env.GROK_HOME, args });
    const url = /base_url = "(.+)"/.exec(readFileSync(join(o.env.GROK_HOME!, "config.toml"), "utf8"))![1];
    for (const r of requests) {
      const answer = await (await fetch(`${url}/chat/completions`, { method: "POST", body: JSON.stringify(r) })).text();
      expect(answer).toContain('"content":"ok"');
    }
    return { code: 0, stdout: "ok", stderr: "" };
  }) as unknown as typeof run;
  return { ask, seen };
}
const tools = (...names: string[]) => names.map((name) => ({ type: "function", function: { name } }));

describe("what a grok offers its model", () => {
  it("comes from its own requests, and leaves nothing behind", async () => {
    const { ask, seen } = grok({ tools: tools("session_title") }, { stream: true, tools: tools("Read", "Shell") }, { tools: tools("Read", "Grep") });
    expect(await grokOffers(ask, "grok", ["--deny", "Bash"])).toEqual(["Read", "Shell", "Grep"]);
    expect(seen.args).toEqual(["-p", "Say ok", "--deny", "Bash", "--deny", "MCPTool(*)"]);
    expect(existsSync(seen.home)).toBe(false);
  });

  it("is unknown when grok never got to its model or failed", async () => {
    expect(await grokOffers(grok().ask, "grok", [])).toBeUndefined();
    expect(await grokOffers(grok({ tools: tools("session_title") }).ask, "grok", [])).toBeUndefined();
    expect(await grokOffers((async () => { throw new Error("no grok"); }) as unknown as typeof run, "grok", [])).toBeUndefined();
  });
});
