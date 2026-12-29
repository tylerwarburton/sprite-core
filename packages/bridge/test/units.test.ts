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
  it("sees an error that comes with status 200", async () => {
    const said = (answer: object) => openRouter({ apiKey: "k", fetchImpl: fakeFetch(answer, []) }).send(turn(), () => {});
    await expect(said({ error: { message: "Provider is down" } })).rejects.toThrow("OpenRouter failed: Provider is down");
    await expect(said({ choices: [{ finish_reason: "error", error: { message: "Cut off" }, message: { content: "Half an" } }] })).rejects.toThrow("OpenRouter failed: Cut off");
    // hermes-agent 0.19.0
    await expect(said({ choices: [{ finish_reason: "error", message: { content: "API call failed after 3 retries: HTTP 401" } }] })).rejects.toThrow("OpenRouter failed: API call failed after 3 retries: HTTP 401");
    expect(await said({ choices: [{ finish_reason: "length", message: { content: "Long" } }] })).toBe("Long");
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
  /** An OpenClaw gateway with these agents (id -> name). */
  function gateway(agents: Record<string, string>, calls: { url: string; init?: RequestInit }[] = [], o: { page?: boolean; main?: string } = {}) {
    const main = o.main ?? Object.keys(agents)[0]!;
    return (async (url: string, init?: RequestInit) => {
      calls.push({ url, init });
      const path = new URL(url).pathname;
      if (path === "/control-ui-config.json" && o.page === false) return new Response("<html>", { status: 200 });
      const body =
        path === "/v1/models" ? { data: ["openclaw", "openclaw/default", ...Object.keys(agents).map((id) => `openclaw/${id}`)].map((id) => ({ id })) }
        : path === "/control-ui-config.json" ? { assistantAgentId: main, assistantName: agents[main] }
        : path === "/tools/invoke" ? { ok: true, result: { details: { agents: Object.entries(agents).filter(([id]) => id !== main).map(([id, name]) => ({ id, name })) } } }
        : { choices: [{ message: { content: "ok" } }] };
      return new Response(JSON.stringify(body), { status: 200 });
    }) as unknown as typeof fetch;
  }
  const modelOf = (calls: { init?: RequestInit }[]) => JSON.parse(String(calls.at(-1)!.init!.body)).model;

  it("OpenClaw says which agents it has, what they're called and which is the main one", async () => {
    const calls: { url: string; init?: RequestInit }[] = [];
    const list = [openClaw({ token: "t", names: { main: "Old name", "1337": "Leet" }, fetchImpl: gateway({ main: "Claw", ginger: "ginger", "1337": "1337", art: "Arnie" }, calls, { main: "main" }) })];
    const first = await linkedAdapters(list);
    expect(first.map((a) => [a.id, a.name, a.vendor, !!a.primary])).toEqual([
      ["openclaw", "Claw", "openclaw", true],
      ["openclaw:1337", "Leet", "openclaw", false],
      ["openclaw:ginger", "Ginger", "openclaw", false],
      ["openclaw:art", "Arnie", "openclaw", false],
    ]);
    await first[0]!.send(turn(), () => {});
    expect(modelOf(calls)).toBe("openclaw/main");
    await first[2]!.send(turn(), () => {});
    expect(modelOf(calls)).toBe("openclaw/ginger");
    const again = await linkedAdapters(list);
    expect(again.every((a, i) => a === first[i])).toBe(true);
  });
  it("OpenClaw says which model each agent uses and how long it thinks", async () => {
    const plain = gateway({ main: "Scout", writer: "Writer" });
    const status: Record<string, string> = {
      main: "🦞 OpenClaw 2026.12.18\n\n🧠 Model: openrouter/x-ai/grok-4.7 · 🔑 api-key\n🔄 Fallback chain: a/b\n🎛️ Modes: think off (requested low; clamped) · fast off",
      writer: "🧠 Model: anthropic/claude-sonnet-5.6\n🎛️ Modes: think low · fast off · elevated",
    };
    const asked: string[] = [];
    const list = await linkedAdapters([openClaw({ token: "t", fetchImpl: (async (url: string, init?: RequestInit) => {
      const body = init?.body ? JSON.parse(String(init.body)) : {};
      if (body.tool !== "session_status") return plain(url, init);
      asked.push(body.sessionKey);
      return new Response(JSON.stringify({ ok: true, result: { details: { statusText: status[body.sessionKey.split(":")[1]] } } }));
    }) as unknown as typeof fetch })]);
    expect(await Promise.all(list.map((a) => a.models!()))).toEqual([
      [{ id: "openrouter/x-ai/grok-4.7", name: "grok-4.7", thinks: "none", isDefault: true }],
      [{ id: "anthropic/claude-sonnet-5.6", name: "claude-sonnet-5.6", thinks: "low", isDefault: true }],
    ]);
    expect(asked).toEqual(["agent:main:openai-user:opencoms:status", "agent:writer:openai-user:opencoms:status"]);
    delete status.writer;
    expect(await list[1]!.models!()).toEqual([]);
  });
  it("OpenClaw's main agent can be another one, by its choice or by ours", async () => {
    const calls: { url: string; init?: RequestInit }[] = [];
    const [theirs] = await linkedAdapters([openClaw({ token: "t", fetchImpl: gateway({ boss: "Boss", main: "main" }, calls) })]);
    await theirs!.send(turn(), () => {});
    expect([theirs!.name, modelOf(calls)]).toEqual(["Boss", "openclaw/boss"]);
    const ours = await linkedAdapters([openClaw({ token: "t", agent: "ginger", fetchImpl: gateway({ main: "Claw", ginger: "Ginny" }, calls) })]);
    expect(ours.map((a) => [a.id, a.name])).toEqual([["openclaw", "Ginny"], ["openclaw:main", "Claw"]]);
    await ours[0]!.send(turn(), () => {});
    expect(modelOf(calls)).toBe("openclaw/ginger");
  });
  it("an OpenClaw that doesn't share names still works, with ours or its ids", async () => {
    const list = await linkedAdapters([openClaw({ token: "t", agent: "main", names: { main: "Claw" }, fetchImpl: gateway({ main: "x", ginger: "ginger" }, [], { page: false }) })]);
    expect(list.map((a) => a.name)).toEqual(["Claw", "Ginger"]);
    const plain = await linkedAdapters([openClaw({ token: "t", fetchImpl: gateway({ main: "Assistant" }) })]);
    expect(plain.map((a) => [a.id, a.name])).toEqual([["openclaw", "OpenClaw"]]);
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
        { type: "item.completed", item: { type: "command_execution" } },
        { type: "item.completed", item: { type: "agent_message", text: "All tests pass." } },
        { type: "turn.completed" },
      ]) o.onLine(JSON.stringify(ev));
      return { code: 0, stdout: "", stderr: "" };
    }) as any;
    const a = new CodexAdapter({ runner, cwd: "/w" });
    expect(await a.send(turn(), (s) => states.push(s.state))).toBe("All tests pass.");
    expect(states).toEqual(["thinking", "working", "thinking"]);
    expect(calls[0]!.slice(0, 4)).toEqual(["exec", "--json", "--skip-git-repo-check", "-c"]);
    expect(calls[0]![4]).toMatch(/^developer_instructions="SYS/);
    expect(calls[0]!.slice(5)).toEqual(["-C", "/w", "--", turn().text]);
    await a.send(turn({ text: "next" }), () => {});
    expect(calls[1]!.slice(-4)).toEqual(["resume", "th-9", "--", "next"]);
  });
});

describe("character assignment", () => {
  it("maps adapters to characters by fronts, with aliases and a default", async () => {
    const { assignCharacters, FakeAdapter } = await import("../src/index.js");
    const adapters = [openRouter({ apiKey: "k" }), new ClaudeCodeAdapter(), new CodexAdapter(), grok({ apiKey: "k" }), openClaw(), new FakeAdapter("echo")];
    const chars = new Map(
      [["c-router", "openrouter"], ["c-claude", "claude"], ["c-openai", "openai"], ["c-grok", "grok"], ["c-claw", "openclaw"], ["c-any", "any"]].map(([id, fronts]) => [id!, { id: id!, name: id!, fronts }]),
    );
    assignCharacters(adapters, chars);
    expect(adapters.map((a) => a.characterId)).toEqual(["c-router", "c-claude", "c-openai", "c-grok", "c-claw", "c-any"]);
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

describe("laterPrompt", () => {
  it("gives a command that works in this computer's shell", async () => {
    const { laterPrompt } = await import("../src/emotion.js");
    expect(laterPrompt("claude-code", "win32")).toContain('`npx.cmd opencoms say "text" --agent claude-code`');
    expect(laterPrompt("claude-code", "linux")).toContain('`npx opencoms say');
  });
});
