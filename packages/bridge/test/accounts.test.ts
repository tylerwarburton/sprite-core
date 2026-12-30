import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { mkdtempSync, readFileSync, rmSync, statSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { CANT_HOLD, COPILOT_BLOCKED } from "../src/adapters/cli-agents.js";
import { ChatGptAdapter, CopilotAdapter, GrokBuildAdapter, readResponseStream, allAdapters } from "../src/adapters/index.js";
import { buildAuthorizeUrl, chatGptAccessToken, chatGptLinked, loadStore, signInWithChatGpt } from "../src/accounts/chatgpt-auth.js";
import { ACCOUNTS, accountById } from "../src/accounts/index.js";
import { keepActing, saveConfig, updateConfig } from "../src/config.js";
import type { AgentTurn } from "../src/index.js";
import type { RunResult } from "../src/adapters/spawn.js";

const turn = (o: Partial<AgentTurn> = {}): AgentTurn => ({ text: "hi", thread: "t1", history: [], system: "SYS", ...o });

const sse = (events: unknown[]) =>
  new Response(new ReadableStream({
    start(c) {
      for (const e of events) c.enqueue(new TextEncoder().encode(`event: x\ndata: ${JSON.stringify(e)}\n\n`));
      c.close();
    },
  }), { headers: { "content-type": "text/event-stream" } });

const jwt = (claims: object) => `e30.${Buffer.from(JSON.stringify(claims)).toString("base64url")}.sig`;

let home: string;
beforeEach(() => {
  home = mkdtempSync(join(tmpdir(), "oc-"));
  process.env.OPENCOMS_HOME = home;
});
afterEach(() => {
  vi.unstubAllGlobals();
  rmSync(home, { recursive: true, force: true });
  delete process.env.OPENCOMS_HOME;
});

describe("Responses stream", () => {
  it("joins deltas and needs response.completed", async () => {
    const out = await readResponseStream(sse([{ type: "response.output_text.delta", delta: "Hel" }, { type: "response.output_text.delta", delta: "lo." }, { type: "response.completed", response: {} }]).body!);
    expect(out).toBe("Hello.");
    await expect(readResponseStream(sse([{ type: "response.output_text.delta", delta: "Hel" }]).body!)).rejects.toThrow(/cut off/);
  });
  it("explains plan limits in plain words", async () => {
    await expect(readResponseStream(sse([{ type: "response.failed", response: { error: { code: "subscription_sharing_usage_limit_exceeded" } } }]).body!)).rejects.toThrow(/plan's limit/);
  });
});

describe("ChatGPT plan adapter", () => {
  it("picks a listed model, sends store:false stream:true with history and instructions", async () => {
    const calls: { url: string; body?: any; auth?: string }[] = [];
    const f = (async (url: string, init: RequestInit = {}) => {
      calls.push({ url, body: init.body ? JSON.parse(String(init.body)) : undefined, auth: (init.headers as Record<string, string>)?.authorization });
      if (url.endsWith("/models")) return new Response(JSON.stringify({ data: [{ slug: "gpt-x", visibility: "list" }, { slug: "gpt-x-mini", visibility: "list" }, { slug: "hidden-mini", visibility: "hide" }] }));
      return sse([{ type: "response.output_text.delta", delta: "Hi there." }, { type: "response.completed", response: {} }]);
    }) as unknown as typeof fetch;
    const a = new ChatGptAdapter({ fetchImpl: f, token: async () => "tok", linked: () => true });
    expect(await a.available()).toBe(true);
    const out = await a.send(turn({ history: [{ role: "user", content: "a" }, { role: "assistant", content: "b" }] }), () => {});
    expect(out).toBe("Hi there.");
    const r = calls.find((c) => c.url.endsWith("/responses"))!;
    expect(r.auth).toBe("Bearer tok");
    expect(r.body).toMatchObject({ model: "gpt-x-mini", instructions: "SYS", store: false, stream: true });
    expect(r.body.input).toEqual([{ role: "user", content: "a" }, { role: "assistant", content: "b" }, { role: "user", content: "hi" }]);
    expect(r.body.previous_response_id).toBeUndefined();
  });
  it("is not available until linked", async () => {
    expect(await new ChatGptAdapter().available()).toBe(false);
  });
});

describe("Sign in with ChatGPT", () => {
  it("authorize URL has the documented params", () => {
    const u = new URL(buildAuthorizeUrl({ hostId: "urn:uuid:1", redirectUri: "http://127.0.0.1:5555/auth/callback", state: "s", nonce: "n", challenge: "c" }));
    expect(u.origin + u.pathname).toBe("https://auth.openai.com/api/accounts/authorize");
    const p = Object.fromEntries(u.searchParams);
    expect(p).toMatchObject({ client_id: "dynamic_agent_client", agent_name_hint: "OpenComs", ext_agent_host_id: "urn:uuid:1", response_type: "code", resource: "https://api.openai.com/v1", code_challenge_method: "S256" });
    expect(p.scope.split(" ")).toEqual(expect.arrayContaining(["openid", "offline_access", "resource.invoke", "chatgpt.tokens.use.direct"]));
  });

  it("loopback sign-in saves the grant (0600), then refreshes it", async () => {
    let tokenForm: URLSearchParams | undefined;
    let nonce = "";
    const realFetch = globalThis.fetch;
    vi.stubGlobal("fetch", (async (url: string, init: RequestInit = {}) => {
      if (url.startsWith("http://127.0.0.1")) return realFetch(url, init);
      tokenForm = new URLSearchParams(String(init.body));
      if (tokenForm.get("grant_type") === "refresh_token") return new Response(JSON.stringify({ access_token: "at2", refresh_token: "rt2", expires_in: 3600 }));
      return new Response(JSON.stringify({ access_token: "at1", refresh_token: "rt1", expires_in: 1, scope: "openid offline_access resource.invoke chatgpt.tokens.use.direct", id_token: jwt({ sub: "u1", aud: "cid_1", nonce, email: "a@b.c", exp: Date.now() / 1000 + 600 }) }));
    }) as typeof fetch);

    const creds = await signInWithChatGpt({
      open: false,
      log: (m) => {
        // play the browser: OpenAI redirects back to our loopback with a code
        const auth = new URL(m.match(/https:\/\/auth\.openai\.com\S+/)![0]);
        nonce = auth.searchParams.get("nonce")!;
        const cb = new URL(auth.searchParams.get("redirect_uri")!);
        expect(cb.hostname).toBe("127.0.0.1");
        cb.search = new URLSearchParams({ code: "code1", state: auth.searchParams.get("state")!, client_id: "cid_1" }).toString();
        setTimeout(() => realFetch(cb), 10);
      },
    });
    expect(creds).toMatchObject({ client_id: "cid_1", access_token: "at1", sub: "u1", email: "a@b.c" });
    expect(tokenForm?.get("code_verifier")).toBeTruthy();
    expect(tokenForm?.get("resource")).toBe("https://api.openai.com/v1");
    expect(chatGptLinked()).toBe(true);
    if (process.platform !== "win32") expect(statSync(join(home, "chatgpt.json")).mode & 0o777).toBe(0o600);
    expect(loadStore().host_id).toMatch(/^urn:uuid:/);

    // token expires in 1s, so the next call refreshes with the issued client id
    expect(await chatGptAccessToken()).toBe("at2");
    expect(Object.fromEntries(tokenForm!)).toMatchObject({ grant_type: "refresh_token", client_id: "cid_1", refresh_token: "rt1" });
    expect(loadStore().creds?.refresh_token).toBe("rt2");

    // Trouble at OpenAI doesn't mean signed out; a refusal does.
    vi.useFakeTimers({ now: Date.now() + 3_600_000, toFake: ["Date"] });
    const says = (status: number) => chatGptAccessToken((async () => new Response(JSON.stringify({ error: "invalid_grant" }), { status })) as typeof fetch);
    await expect(says(503)).rejects.toThrow("having trouble right now");
    await expect(says(400)).rejects.toThrow("ChatGPT link expired (invalid_grant)");
    vi.useRealTimers();
  });

  it("rejects a sign-in without plan usage", async () => {
    const realFetch = globalThis.fetch;
    vi.stubGlobal("fetch", (async (url: string, init?: RequestInit) =>
      url.startsWith("http://127.0.0.1") ? realFetch(url, init) : new Response(JSON.stringify({ access_token: "a", refresh_token: "r", scope: "openid profile email" }))) as typeof fetch);
    await expect(
      signInWithChatGpt({
        open: false,
        log: (m) => {
          const auth = new URL(m.match(/https:\/\/auth\.openai\.com\S+/)![0]);
          const cb = new URL(auth.searchParams.get("redirect_uri")!);
          cb.search = new URLSearchParams({ code: "c", state: auth.searchParams.get("state")!, client_id: "cid" }).toString();
          setTimeout(() => realFetch(cb), 10);
        },
      }),
    ).rejects.toThrow(/plan usage wasn't granted/);
    expect(chatGptLinked()).toBe(false);
  });
});

describe("CLI subscription agents", () => {
  const runner = (calls: string[][], out = "Done.") => (async (_cmd: string, args: string[]) => {
    calls.push(args);
    return { code: 0, stdout: out + "\n", stderr: "" } as RunResult;
  }) as any;

  it("Copilot keeps one session per thread and gets the instructions beside the message", async () => {
    const calls: string[][] = [];
    const envs: Record<string, string>[] = [];
    const run = runner(calls);
    const dir = mkdtempSync(join(tmpdir(), "copilot-"));
    vi.stubEnv("COPILOT_CUSTOM_INSTRUCTIONS_DIRS", "/their/own");
    const a = new CopilotAdapter({ instructionsDir: dir, runner: ((c: string, args: string[], o: any) => (envs.push(o.env), run(c, args, o))) as any });
    const file = () => readFileSync(join(dir, ".github", "instructions", "opencoms.instructions.md"), "utf8");
    expect(await a.send(turn(), () => {})).toBe("Done.");
    expect(file()).toBe('---\napplyTo: "**"\n---\nSYS\n');
    await a.send(turn({ text: "again", system: "NEW" }), () => {});
    vi.unstubAllEnvs();
    expect(file()).toContain("NEW");
    expect(envs.map((e) => e.COPILOT_CUSTOM_INSTRUCTIONS_DIRS)).toEqual([`/their/own,${dir}`, `/their/own,${dir}`]);
    expect(calls[0]!.slice(0, 2)).toEqual(["-p", turn().text]);
    expect(calls[1]![1]).toBe("again");
    const sid = (c: string[]) => c[c.indexOf("--session-id") + 1];
    expect(sid(calls[0]!)).toMatch(/^[0-9a-f-]{36}$/);
    expect(sid(calls[1]!)).toBe(sid(calls[0]!));
    expect(a.auth).toBe("subscription");
  });

  it("Copilot says why GitHub refuses, not the first line of its error", async () => {
    // Copilot CLI 1.0.129 on Windows, Dec 24 2026
    const stderr = "Error: Access denied by policy settings\n\nYour Copilot CLI policy setting may be preventing access. This can happen when:\n  • Your organization has restricted Copilot access\n";
    const refuse = (e: string) => new CopilotAdapter({ instructionsDir: mkdtempSync(join(tmpdir(), "copilot-")), runner: (async () => ({ code: 1, stdout: "", stderr: e })) as any }).send(turn(), () => {});
    await expect(refuse(stderr)).rejects.toThrow(COPILOT_BLOCKED);
    await expect(refuse("403 unauthorized: not authorized to use this Copilot feature")).rejects.toThrow(COPILOT_BLOCKED);
    await expect(refuse("no network")).rejects.toThrow("Copilot failed (exit 1): no network");
  });

  it("Grok skips the person's Claude Code instructions, and starts their servers only for allowed tools", async () => {
    let args: string[] = [];
    let env: Record<string, string> = {};
    const a = new GrokBuildAdapter({ version: async () => "2.0.25", runner: (async (_c: string, x: string[], o: any) => ((args = x), (env = o.env), { code: 0, stdout: "Hi", stderr: "" })) as any });
    await a.send(turn(), () => {});
    expect(env).toMatchObject({ GROK_CLAUDE_HOOKS_ENABLED: "false", GROK_CLAUDE_SKILLS_ENABLED: "false", GROK_CLAUDE_MCPS_ENABLED: "false" });
    expect(args.slice(-2)).toEqual(["--deny", "MCPTool(*)"]);
    expect(args[args.indexOf("--rules") + 1]).toMatch(/^SYS[^]*none work here/);
    a.allowedTools = () => ["kb__kb_search"];
    await a.send(turn(), () => {});
    expect(env).not.toHaveProperty("GROK_CLAUDE_MCPS_ENABLED");
    expect(args).toContain("MCPTool([!k]*)");
    expect(args).not.toContain("MCPTool(*)");
    expect(args[args.indexOf("--rules") + 1]).toContain("only these work here: kb__kb_search.");
  });

  it("Grok: a server with a dash opens only when grok's own list has no other one like it", async () => {
    let listed: string[] | null = ["my-mail", "kb"];
    let args: string[] = [];
    const runner = (async (_c: string, x: string[]) => {
      if (x[0] === "inspect") return listed ? { code: 0, stdout: JSON.stringify({ mcpServers: listed.map((name) => ({ name })) }), stderr: "" } : { code: 1, stdout: "", stderr: "broken" };
      return (args = x), { code: 0, stdout: "Hi", stderr: "" };
    }) as any;
    const said = async () => {
      const a = new GrokBuildAdapter({ version: async () => "2.0.30", runner, log: () => {} });
      a.allowedTools = () => ["my-mail__*"];
      await a.send(turn(), () => {});
      return args[args.indexOf("--rules") + 1]!;
    };
    expect(await said()).toContain("only these work here: all of my-mail");
    listed = ["my-mail", "my_mail"];
    expect(await said()).toContain("none work here");
    expect(args).toContain("MCPTool(*)");
    listed = null;
    expect(await said()).toContain("none work here");
    expect(args).toContain("MCPTool(*)");
  });

  it("Grok can't run commands or change files until the person allows it", async () => {
    const calls: string[][] = [];
    const a = new GrokBuildAdapter({ runner: runner(calls, "Sure.") });
    const said = () => calls.at(-1)![calls.at(-1)!.indexOf("--rules") + 1]!;
    await a.send(turn(), () => {});
    for (const kind of ["Bash", "Edit", "Write"]) expect(calls[0]!.join(" ")).toContain(`--deny ${kind}`);
    const after = (flag: string) => calls[0]![calls[0]!.indexOf(flag) + 1];
    expect(after("--disallowed-tools")).toBe("Execute,EditNotebook");
    expect(after("--tools")).toBe("read_file,list_dir,grep,web_search,web_fetch,todo_write");
    expect(said()).toContain("can't run commands or change files");
    a.mayAct = () => true;
    await a.send(turn(), () => {});
    expect(calls).toHaveLength(2); // nothing to check when it may act
    expect(calls[1]!.filter((x) => x === "--deny")).toHaveLength(1); // only the connected tools
    for (const flag of ["--tools", "--disallowed-tools", "--no-subagents"]) expect(calls[1]).not.toContain(flag);
    expect(said()).not.toContain("can't run commands");
  });

  it("doesn't start a Grok that could still change things while the switch is off", async () => {
    const calls: string[][] = [], said: string[] = [];
    let version = "2.1.0", got: string[] | undefined = ["Read", "Shell"], looks = 0;
    const a = new GrokBuildAdapter({ runner: runner(calls, "Sure."), version: async () => version, offers: async () => (looks++, got), log: (m) => said.push(m) });
    a.mayAct = () => false;
    await expect(a.send(turn(), () => {})).rejects.toThrow(CANT_HOLD);
    expect(said).toEqual([expect.stringContaining("Grok 2.1.0 would still have Shell")]);
    got = undefined; // it didn't get far enough to tell
    await expect(a.send(turn(), () => {})).rejects.toThrow(CANT_HOLD);
    expect(calls).toEqual([]);
    got = ["Read", "Grep", "CallMcpTool"];
    await a.send(turn(), () => {});
    await a.send(turn(), () => {});
    expect([looks, calls.length]).toEqual([3, 2]); // once is enough for one version
    version = "2.0.25"; // tried by hand
    await a.send(turn(), () => {});
    expect(looks).toBe(3);
  });

  it("an agent that was in use keeps acting after the update, decided once; a new computer starts without", () => {
    saveConfig({ pairing: { deviceName: "Phone" } as any });
    expect(keepActing(["grok-build"]).acts).toEqual(["grok-build"]);
    updateConfig((c) => (c.acts = [])); // switched off on the phone
    expect(keepActing(["grok-build"]).acts).toEqual([]);
    saveConfig({ acts: [] }); // what a first start writes
    expect(keepActing(["grok-build"]).acts).toEqual([]);
  });

  it("Grok Build puts recent turns in a headless prompt", async () => {
    const calls: string[][] = [];
    const a = new GrokBuildAdapter({ runner: runner(calls, "Sure.") });
    await a.send(turn({ history: [{ role: "user", content: "earlier" }] }), () => {});
    expect(calls[0]![0]).toBe("-p");
    expect(calls[0]![1]).toContain("User: earlier");
    expect(calls[0]![1]).toContain("User: hi");
    expect(calls[0]![1]).not.toContain("SYS");
    expect(calls[0]![calls[0]!.indexOf("--rules") + 1]).toMatch(/^SYS\n/);
  });
});

describe("why a CLI failed", () => {
  it("Grok's own reason comes without its startup lines", async () => {
    // Grok 2.0.25 on Windows, Dec 24 2026
    const stderr = "grok: still waiting for Grok's background service to start (5s)\r\nHooks loaded with 6 errors. See /hooks or grok inspect.\r\nError: You've hit your usage limit: Premium gives you more\r\n";
    const refuse = (e: string) => new GrokBuildAdapter({ runner: (async () => ({ code: 1, stdout: "", stderr: e })) as any }).send(turn(), () => {});
    await expect(refuse(stderr)).rejects.toThrow(/^Grok says: You've hit your usage limit: Premium gives you more$/);
    await expect(refuse("Hooks loaded\nno network")).rejects.toThrow("Grok failed (exit 1): Hooks loaded\nno network");
  });
});

describe("accounts", () => {
  it("lists subscriptions first and says which plans can't be linked", () => {
    expect(allAdapters({}).slice(0, 8).map((a) => a.id)).toEqual(["claude-code", "chatgpt", "codex", "grok-build", "copilot", "opencode", "kimi", "gemini"]);
    expect(allAdapters({}).slice(0, 8).every((a) => a.auth === "subscription")).toBe(true);
    expect(accountById("microsoft")?.planLink).toBe(false);
    expect(accountById("microsoft")?.why).toMatch(/Microsoft/);
    expect(accountById("openai")?.id).toBe("chatgpt");
    expect(ACCOUNTS.filter((a) => a.planLink).map((a) => a.id)).toEqual(["claude", "chatgpt", "grok", "copilot", "opencode", "kimi", "microsoft365", "copilot-studio", "gemini"]);
  });
});

describe("pairing QR page", () => {
  it("encodes the link as an SVG QR and writes a private page with the link", async () => {
    const { qrMatrix, qrSvg, writePairPage } = await import("../src/qr.js");
    const { readFileSync } = await import("node:fs");
    const link = "opencoms://pair?r=http%3A%2F%2F192.168.1.5%3A8787&p=p_abc&c=123456&e=0";
    const m = qrMatrix(link);
    expect(m.length).toBeGreaterThan(20);
    expect(m[0]!.slice(0, 7).every(Boolean)).toBe(true); // finder pattern
    expect(qrSvg(link)).toMatch(/^<svg[^>]+viewBox/);
    const file = writePairPage(link);
    const html = readFileSync(file, "utf8");
    expect(html).toContain("<svg");
    expect(html).toContain("opencoms://pair?r=http%3A%2F%2F192.168.1.5%3A8787&amp;p=p_abc");
    if (process.platform !== "win32") expect(statSync(file).mode & 0o777).toBe(0o600);
  });
});

describe("LAN address", () => {
  it("prefers the real Wi-Fi address over WSL/Hyper-V/VPN adapters", async () => {
    const { lanAddresses } = await import("../src/pairing.js");
    const a = (address: string) => [{ address, family: "IPv4", internal: false, netmask: "", mac: "", cidr: null }] as any;
    const ips = lanAddresses({
      "vEthernet (WSL)": a("172.24.48.1"),
      "Tailscale": a("100.64.0.2"),
      "Wi-Fi": a("192.168.1.42"),
      "Loopback": [{ address: "127.0.0.1", family: "IPv4", internal: true }] as any,
      "Ethernet 3": a("10.0.0.7"),
    });
    expect(ips[0]).toBe("192.168.1.42");
    expect(ips[1]).toBe("10.0.0.7");
    expect(ips.indexOf("172.24.48.1")).toBeGreaterThan(1);
    expect(ips).not.toContain("127.0.0.1");
  });

  it("skips a VPN adapter even when it is a 10.x address listed first (PIA on Windows)", async () => {
    const { lanAddresses } = await import("../src/pairing.js");
    const a = (address: string) => [{ address, family: "IPv4", internal: false, netmask: "", mac: "", cidr: null }] as any;
    expect(lanAddresses({ wgpia0: a("10.125.2.63"), "Local Area Connection (PIA)": a("10.125.2.64"), Ethernet: a("192.168.1.228") })[0]).toBe("192.168.1.228");
    expect(lanAddresses({ "PIA VPN": a("10.125.2.63"), "Ethernet 2": a("10.0.0.20") })[0]).toBe("10.0.0.20");
  });

  it("pair page includes phone-can't-connect help for LAN links", async () => {
    const { writePairPage } = await import("../src/qr.js");
    const { readFileSync } = await import("node:fs");
    const html = readFileSync(writePairPage("opencoms://pair?r=http%3A%2F%2F192.168.1.5%3A8787&p=p_a&c=1&e=0", { help: true }), "utf8");
    expect(html).toContain("http://192.168.1.5:8787/healthz");
    expect(html).toContain("localport=8787");
  });
});

describe("local relay port", () => {
  it("a second relay on a busy port rejects with EADDRINUSE instead of crashing the process", async () => {
    const { startRelay } = await import("@opencoms/relay");
    const a = await startRelay({ port: 0, host: "127.0.0.1", allowInsecure: true, log: () => {} });
    await expect(startRelay({ port: a.port, host: "127.0.0.1", allowInsecure: true, log: () => {} })).rejects.toMatchObject({ code: "EADDRINUSE" });
    await a.close?.();
  });
});
