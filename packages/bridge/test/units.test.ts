import { describe, expect, it } from "vitest";
import { ClaudeCodeAdapter, CodexAdapter, grok, linkedAdapters, openClaw, openRouter, parseEmotions } from "../src/index.js";
import type { AgentTurn } from "../src/index.js";

const turn = (o: Partial<AgentTurn> = {}): AgentTurn => ({ text: "hi", thread: "t1", history: [], system: "SYS", ...o });

describe("parseEmotions", () => {
  it("splits on markers, keeps intensity-free emotion names, strips markers", () => {
    expect(parseEmotions("Hello. <<<happy-2>>> Great news! <<< sad >>>But late.")).toEqual({
      text: "Hello. Great news! But late.",
      segments: [{ text: "Hello." }, { text: "Great news!", emotion: "happy" }, { text: "But late.", emotion: "sad" }],
    });
  });
  it("handles text without markers", () => {
    expect(parseEmotions("Plain reply.").segments).toEqual([{ text: "Plain reply." }]);
  });
});

function fakeFetch(reply: unknown, capture: { url?: string; init?: RequestInit }[] = [], status = 200): typeof fetch {
  return (async (url: string, init: RequestInit) => {
    capture.push({ url, init });
    return new Response(JSON.stringify(reply), { status, headers: { "content-type": "application/json" } });
  }) as unknown as typeof fetch;
}

describe("OpenAI-compatible adapters", () => {
  it("OpenRouter sends system + history + message and reads the reply", async () => {
    const calls: { url?: string; init?: RequestInit }[] = [];
    const a = openRouter({ apiKey: "k", fetchImpl: fakeFetch({ choices: [{ message: { content: "Yo." } }] }, calls) });
    const out = await a.send(turn({ history: [{ role: "user", content: "a" }, { role: "assistant", content: "b" }] }), () => {});
    expect(out).toBe("Yo.");
    expect(calls[0]!.url).toBe("https://openrouter.ai/api/v1/chat/completions");
    const body = JSON.parse(String(calls[0]!.init!.body));
    expect(body.model).toBe("openrouter/auto");
    expect(body.messages.map((m: any) => m.role)).toEqual(["system", "user", "assistant", "user"]);
    expect((calls[0]!.init!.headers as any).authorization).toBe("Bearer k");
  });
  it("surfaces HTTP errors", async () => {
    const a = grok({ apiKey: "k", fetchImpl: fakeFetch({ error: "bad key" }, [], 401) });
    await expect(a.send(turn(), () => {})).rejects.toThrow(/Grok \(API key\) returned 401/);
  });
  it("OpenClaw is stateful per thread via the user field and targets the agent", async () => {
    const calls: { url?: string; init?: RequestInit }[] = [];
    const a = openClaw({ url: "http://gw:18789", token: "t", fetchImpl: fakeFetch({ choices: [{ message: { content: "ok" } }] }, calls) });
    await a.send(turn({ history: [{ role: "user", content: "old" }] }), () => {});
    const body = JSON.parse(String(calls[0]!.init!.body));
    expect(calls[0]!.url).toBe("http://gw:18789/v1/chat/completions");
    expect(body).toMatchObject({ model: "openclaw/default", user: "opencoms:t1" });
    expect(body.messages).toHaveLength(2);
  });
  it("OpenClaw offers every agent on the gateway, and keeps the same ones between checks", async () => {
    const models = { data: ["openclaw", "openclaw/default", "openclaw/main", "openclaw/ginger", "openclaw/1337"].map((id) => ({ id })) };
    const calls: { url?: string; init?: RequestInit }[] = [];
    const list = [openClaw({ token: "t", agent: "main", names: { main: "Boss" }, fetchImpl: fakeFetch({ ...models, choices: [{ message: { content: "ok" } }] }, calls) })];
    const first = await linkedAdapters(list);
    expect(first.map((a) => [a.id, a.name, a.vendor])).toEqual([
      ["openclaw", "Boss", "openclaw"],
      ["openclaw:ginger", "Ginger", "openclaw"],
      ["openclaw:1337", "1337", "openclaw"],
    ]);
    await first[1]!.send(turn(), () => {});
    expect(JSON.parse(String(calls.at(-1)!.init!.body)).model).toBe("openclaw/ginger");
    const again = await linkedAdapters(list);
    expect(again.every((a, i) => a === first[i])).toBe(true);
  });
  it("OpenClaw without a chosen agent doesn't list the default one twice", async () => {
    const a = openClaw({ token: "t", fetchImpl: fakeFetch({ data: [{ id: "openclaw/default" }, { id: "openclaw/main" }] }, []) });
    expect((await linkedAdapters([a])).map((x) => x.id)).toEqual(["openclaw"]);
  });
  it("availability depends on a key", async () => {
    expect(await openRouter({ apiKey: "" }).available()).toBe(false);
    expect(await openRouter({ apiKey: "x" }).available()).toBe(true);
  });
});

describe("CLI adapters (fake runner)", () => {
  it("Codex: reads the JSONL stream, reports work, resumes the thread", async () => {
    const calls: string[][] = [];
    const states: string[] = [];
    const runner = (async (_cmd: string, args: string[], o: { onLine: (l: string) => void }) => {
      calls.push(args);
      for (const ev of [
        { type: "thread.started", thread_id: "th-9" },
        { type: "item.started", item: { type: "command_execution" } },
        { type: "item.completed", item: { type: "agent_message", text: "All tests pass." } },
        { type: "turn.completed" },
      ]) o.onLine(JSON.stringify(ev));
      return { code: 0, stdout: "", stderr: "" };
    }) as any;
    const a = new CodexAdapter({ runner, cwd: "/w" });
    expect(await a.send(turn(), (s) => states.push(s.state))).toBe("All tests pass.");
    expect(states).toEqual(["thinking", "working"]);
    expect(calls[0]!.slice(0, 5)).toEqual(["exec", "--json", "--skip-git-repo-check", "-C", "/w"]);
    expect(calls[0]!.at(-1)).toContain("SYS");
    await a.send(turn({ text: "next" }), () => {});
    expect(calls[1]!.slice(-3)).toEqual(["resume", "th-9", "next"]);
  });
});

describe("character assignment", () => {
  it("maps adapters to the starter cast by fronts, with aliases and a default", async () => {
    const { assignCharacters, FakeAdapter } = await import("../src/index.js");
    const adapters = [openRouter({ apiKey: "k" }), new ClaudeCodeAdapter(), new CodexAdapter(), grok({ apiKey: "k" }), openClaw(), new FakeAdapter("echo")];
    const chars = new Map(
      [["atlas", "openrouter"], ["sage", "claude"], ["spark", "openai"], ["jinx", "grok"], ["pinch", "openclaw"], ["pip", "any"]].map(([id, fronts]) => [id!, { id: id!, name: id!, fronts }]),
    );
    assignCharacters(adapters, chars);
    expect(adapters.map((a) => a.characterId)).toEqual(["atlas", "sage", "spark", "jinx", "pinch", "pip"]);
  });
});

describe("defaultCharactersDir", () => {
  it("finds the repo characters when run from source outside the repo", async () => {
    const { defaultCharactersDir, loadCharacters } = await import("../src/characters.js");
    const dir = defaultCharactersDir("/definitely/not/a/repo");
    expect(dir).toBeDefined();
    expect(loadCharacters(dir).get("claude")?.behavior).toBeTruthy();
  });
});
