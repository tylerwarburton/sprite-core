import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { existsSync, mkdtempSync, readFileSync, statSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Microsoft365Adapter } from "../src/adapters/microsoft365.js";
import { linkedAdapters } from "../src/adapters/index.js";
import { accountById } from "../src/accounts/index.js";
import { GRAPH_SCOPES, microsoftAccount, microsoftProblem, microsoftToken, signInWithMicrosoft, unlinkMicrosoft } from "../src/accounts/microsoft365-auth.js";
import type { AgentTurn } from "../src/adapters/types.js";

const turn = (o: Partial<AgentTurn> = {}): AgentTurn => ({ text: "What's next today?", thread: "t1", history: [], system: "SYS", ...o });
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status });
const jwt = (c: object) => `h.${Buffer.from(JSON.stringify(c)).toString("base64url")}.s`;

let home: string;
beforeEach(() => {
  home = mkdtempSync(join(tmpdir(), "m365-"));
  vi.stubEnv("OPENCOMS_HOME", home);
  vi.stubEnv("OPENCOMS_MICROSOFT_CLIENT_ID", "app-1");
});
afterEach(() => vi.unstubAllEnvs());

/** Plays the person and their browser: Microsoft sends it back to this computer with `back`. */
const browser = (seen: { auth?: URL }, back: (auth: URL) => Record<string, string>) => (m: string) => {
  const auth = (seen.auth = new URL(m.match(/https:\/\/login\.microsoftonline\.com\S+/)![0]));
  const cb = new URL(auth.searchParams.get("redirect_uri")!);
  expect(cb.hostname).toBe("localhost");
  cb.hostname = "127.0.0.1";
  cb.search = new URLSearchParams({ state: auth.searchParams.get("state")!, ...back(auth) }).toString();
  setTimeout(() => void fetch(cb), 5);
};

describe("signing in with Microsoft", () => {
  async function signIn(expiresIn = 3600) {
    const seen: { auth?: URL } = {};
    const forms: URLSearchParams[] = [];
    const fetchImpl = (async (url: string, init: RequestInit) => {
      expect(url).toBe("https://login.microsoftonline.com/organizations/oauth2/v2.0/token");
      const f = new URLSearchParams(String(init.body));
      forms.push(f);
      if (f.get("grant_type") === "refresh_token") return json({ access_token: "at2", refresh_token: "rt2", expires_in: 3600 });
      return json({ access_token: "at1", refresh_token: "rt1", expires_in: expiresIn, id_token: jwt({ aud: "app-1", nonce: seen.auth!.searchParams.get("nonce"), preferred_username: "ada@example.com" }) });
    }) as typeof fetch;
    await signInWithMicrosoft({ open: false, fetchImpl, log: browser(seen, () => ({ code: "c1" })) });
    return { seen, forms, fetchImpl };
  }

  it("asks for what the Chat API needs, keeps the sign-in private and renews it", async () => {
    const { seen, forms, fetchImpl } = await signIn(1);
    const scope = seen.auth!.searchParams.get("scope")!;
    for (const s of [...GRAPH_SCOPES, "offline_access"]) expect(scope).toContain(s);
    expect(seen.auth!.searchParams.get("code_challenge_method")).toBe("S256");
    expect(forms[0]!.get("code_verifier")).toBeTruthy();
    expect(forms[0]!.has("client_secret")).toBe(false);
    if (process.platform !== "win32") expect(statSync(join(home, "microsoft365.json")).mode & 0o777).toBe(0o600);
    expect(microsoftAccount()?.email).toBe("ada@example.com");
    expect(await Promise.all([microsoftToken(fetchImpl), microsoftToken(fetchImpl)])).toEqual(["at2", "at2"]);
    expect(forms).toHaveLength(2);
    expect(JSON.parse(readFileSync(join(home, "microsoft365.json"), "utf8")).refreshToken).toBe("rt2");
    unlinkMicrosoft();
    expect(existsSync(join(home, "microsoft365.json"))).toBe(false);
  });

  it("says when an admin has to approve, and keeps nothing", async () => {
    const refuse = signInWithMicrosoft({ open: false, log: browser({}, () => ({ error: "access_denied", error_description: "AADSTS90094: needs admin" })) });
    await expect(refuse).rejects.toThrow("Your organization's Microsoft admin has to approve OpenComs first.");
    expect(microsoftAccount()).toBeUndefined();
    expect(microsoftProblem("invalid_request AADSTS50020: user account from identity provider")).toMatch(/not a personal one/);
    expect(microsoftProblem("x AADSTS12345: secret details")).toBe("Microsoft refused the sign-in (AADSTS12345).");
  });

  it("refuses an answer meant for another sign-in", async () => {
    const fetchImpl = (async () => json({ access_token: "a", refresh_token: "r", id_token: jwt({ aud: "app-1", nonce: "other" }) })) as unknown as typeof fetch;
    await expect(signInWithMicrosoft({ open: false, fetchImpl, log: browser({}, () => ({ code: "c" })) })).rejects.toThrow(/check failed/);
    expect(microsoftAccount()).toBeUndefined();
  });

  it("isn't offered while OpenComs has no registration at Microsoft", async () => {
    vi.stubEnv("OPENCOMS_MICROSOFT_CLIENT_ID", "");
    const a = accountById("microsoft365")!;
    expect(a.ready!()).toBe(false);
    expect((await a.status()).detail).toContain("isn't registered with Microsoft");
    expect(await new Microsoft365Adapter().available()).toBe(false);
    await expect(signInWithMicrosoft({ open: false, log: () => {} })).rejects.toThrow(/can't be linked yet/);
  });

  it("is offered only after it answered a test message", async () => {
    await signIn();
    const list = [new Microsoft365Adapter()];
    expect(await linkedAdapters(list, {})).toEqual([]);
    expect(await linkedAdapters(list, { microsoft365: "on" })).toEqual(list);
  });
});

describe("Microsoft 365 Copilot", () => {
  /** Microsoft's side, answering in the shape its documentation shows. */
  function graph(answer: (n: number) => Response) {
    const calls: { path: string; body: any }[] = [];
    let made = 0;
    const fetchImpl = (async (url: string, init: RequestInit) => {
      expect((init.headers as Record<string, string>).authorization).toBe("Bearer tok");
      const path = url.replace("https://graph.microsoft.com/beta/copilot/conversations", "");
      calls.push({ path, body: JSON.parse(String(init.body)) });
      return path === "" ? json({ id: `conv${++made}` }, 201) : answer(calls.length);
    }) as typeof fetch;
    return { calls, a: new Microsoft365Adapter({ fetchImpl, token: async () => "tok", linked: () => true, timeZone: "America/New_York" }) };
  }
  const said = (text: string) => json({ state: "active", messages: [{ text: "What's next today?" }, { text }] });

  it("keeps one conversation per thread and leaves out Microsoft's marks", async () => {
    const { a, calls } = graph(() => said("Lunch with <Person>Ada</Person>[^1^] at **noon**."));
    expect(await a.send(turn({ history: [{ role: "user", content: "Hi" }] }), () => {})).toBe("Lunch with Ada at **noon**.");
    await a.send(turn({ text: "And then?", history: [{ role: "user", content: "Hi" }] }), () => {});
    expect(calls.map((c) => c.path)).toEqual(["", "/conv1/chat", "/conv1/chat"]);
    expect(calls[1]!.body).toEqual({ message: { text: "What's next today?" }, locationHint: { timeZone: "America/New_York" }, additionalContext: [{ text: "SYS" }, { text: "Earlier in this chat, the user said: Hi" }] });
    expect(calls[2]!.body.additionalContext).toEqual([{ text: "SYS" }]);
  });

  it("starts over when Microsoft no longer knows the conversation", async () => {
    const { a, calls } = graph((n) => (n === 1 ? json({}, 404) : said("Hello")));
    a.sessions.set("t1", "old");
    expect(await a.send(turn(), () => {})).toBe("Hello");
    expect(calls.map((c) => c.path)).toEqual(["/old/chat", "", "/conv1/chat"]);
  });

  it("says what is wrong", async () => {
    const fails = (r: Response) => graph(() => r).a.send(turn(), () => {});
    await expect(fails(json({ error: { message: "no" } }, 403))).rejects.toThrow(/Copilot license/);
    await expect(fails(json({}, 401))).rejects.toThrow(/Link Microsoft 365 Copilot again/);
    await expect(fails(json({}, 429))).rejects.toThrow(/Wait a minute/);
    await expect(fails(json({ error: { message: "Boom" } }, 500))).rejects.toThrow("Microsoft 365 Copilot returned 500: Boom");
    await expect(fails(json({ state: "active", messages: [{ text: "What's next today?" }] }))).rejects.toThrow(/empty reply/);
    await expect(fails(json({ state: "disengagedForRai", messages: [] }))).rejects.toThrow(/ended this conversation/);
  });
});
