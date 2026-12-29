import { spawnSync } from "node:child_process";
import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { accountById } from "../src/accounts/index.js";
import { copilotStudio, studioAddress } from "../src/accounts/microsoft-auth.js";
import { linkedAdapters } from "../src/adapters/index.js";
import { CopilotStudioAdapter } from "../src/adapters/copilot-studio.js";
import type { AgentTurn } from "../src/adapters/types.js";

const BASE = "https://0011.ab.environment.api.powerplatform.com/copilotstudio/dataverse-backed/authenticated/bots/cr1_helper/conversations";
const URL1 = `${BASE}?api-version=2022-03-01-preview`;
const APP = "11111111-1111-1111-1111-111111111111";
const ORG = "22222222-2222-2222-2222-222222222222";
const turn = (o: Partial<AgentTurn> = {}): AgentTurn => ({ text: "Any leave left?", thread: "t1", history: [], system: "SYS", ...o });
const jwt = (c: object) => `h.${Buffer.from(JSON.stringify(c)).toString("base64url")}.s`;
const sse = (all: object[], headers: Record<string, string> = {}) =>
  new Response([...all.map((a) => `event: activity\r\ndata: ${JSON.stringify(a)}\r\n\r\n`), "event: end\r\ndata: end\r\n\r\n"].join(""), { headers });
const says = (text: string, more: object = {}) => ({ type: "message", from: { role: "bot" }, text, ...more });

let home: string;
beforeEach(() => {
  home = mkdtempSync(join(tmpdir(), "studio-"));
  vi.stubEnv("OPENCOMS_HOME", home);
});
afterEach(() => vi.unstubAllEnvs());
const configure = (o: object) => writeFileSync(join(home, "config.json"), JSON.stringify({ agents: { copilotStudio: o } }));

describe("the agent's address", () => {
  it("is taken with or without the parts that vary", () => {
    for (const t of [URL1, BASE, BASE.replace("/conversations", ""), `${BASE}/abc?api-version=2022-03-01-preview`]) expect(studioAddress(t)?.href).toBe(URL1);
  });

  it("is only ever Microsoft's, because the sign-in is sent there", () => {
    const bad = [undefined, "", "hello", URL1.replace("https", "http"), URL1.replace("powerplatform.com", "powerplatform.com.evil.example"), URL1.replace("0011.ab.environment.api", "evil-api"), URL1.replace("https://", "https://a:b@"), URL1.replace(".com/", ".com:8443/"), URL1.replace("/copilotstudio/", "/other/")];
    for (const t of bad) expect(studioAddress(t), t).toBeUndefined();
  });
});

describe("linking Copilot Studio", () => {
  it("is offered once the agent and its app registration are there", async () => {
    const a = accountById("copilot-studio")!;
    expect(a.ready!()).toBe(false);
    for (const part of [{ url: URL1 }, { url: URL1, clientId: APP }, { url: "https://evil.example/", clientId: APP, tenant: ORG }]) {
      configure(part);
      expect(a.ready!()).toBe(false);
    }
    await expect(copilotStudio.signIn({ open: false, log: () => {} })).rejects.toThrow("Copilot Studio can't be linked yet: add your agent on the computer first.");
    configure({ url: URL1, clientId: APP, tenant: ORG });
    expect(a.ready!()).toBe(true);
    expect((await a.status()).signedOut).toBe(true);
  });

  it("signs in at the organization's own address, in a file of its own", async () => {
    configure({ url: URL1, clientId: APP, tenant: ORG });
    let auth!: URL;
    const fetchImpl = (async (url: string) => {
      expect(url).toBe(`https://login.microsoftonline.com/${ORG}/oauth2/v2.0/token`);
      return Response.json({ access_token: "at", refresh_token: "rt", expires_in: 3600, id_token: jwt({ aud: APP, nonce: auth.searchParams.get("nonce"), preferred_username: "ada@example.com" }) });
    }) as typeof fetch;
    await copilotStudio.signIn({
      open: false, fetchImpl,
      log: (m) => {
        auth = new URL(m.match(/https:\/\/login\S+/)![0]);
        const back = new URL(auth.searchParams.get("redirect_uri")!);
        back.hostname = "127.0.0.1";
        back.search = new URLSearchParams({ state: auth.searchParams.get("state")!, code: "c" }).toString();
        setTimeout(() => void fetch(back), 5);
      },
    });
    expect(auth.searchParams.get("scope")).toBe("openid profile email offline_access https://api.powerplatform.com/.default");
    expect(JSON.parse(readFileSync(join(home, "copilot-studio.json"), "utf8")).refreshToken).toBe("rt");
    const list = [new CopilotStudioAdapter()];
    expect(await linkedAdapters(list, {})).toEqual([]); // only after it answered a test message
    expect(await linkedAdapters(list, { "copilot-studio": "on" })).toEqual(list);
    copilotStudio.unlink();
    expect(await list[0]!.available()).toBe(false);
  });

  it("keeps what the person typed, and refuses what can't be right", () => {
    const link = (...args: string[]) =>
      spawnSync(process.execPath, ["--import", "tsx", join(import.meta.dirname, "../src/cli.ts"), "link", ...args], { encoding: "utf8", env: { ...process.env, OPENCOMS_HOME: home, OPENCOMS_NO_UPDATE: "1" } });
    const config = () => JSON.parse(readFileSync(join(home, "config.json"), "utf8")).agents;
    expect(link("copilot-studio", "--url", "https://evil.example/copilotstudio/x").stdout).toMatch(/isn't a Copilot Studio connection string/);
    expect(link("microsoft365", "--client", "nope").stdout).toMatch(/Application \(client\) ID/);
    expect(config()).toBeUndefined();
    // Without the tenant it isn't complete, so nobody is sent to sign in.
    const r = link("copilot-studio", "--url", URL1, "--client", APP);
    expect(r.status).toBe(1);
    expect(r.stdout).toMatch(/no agent added yet/);
    expect(config()).toEqual({ copilotStudio: { url: URL1, clientId: APP } });
  }, 60_000);
});

describe("asking a Copilot Studio agent", () => {
  /** Microsoft's side, in the shape its own client reads. */
  function studio(reply: (n: number) => Response, start = () => sse([], { "x-ms-conversationid": "c 1" })) {
    const calls: { url: string; body: any }[] = [];
    const fetchImpl = (async (url: string, init: RequestInit) => {
      expect((init.headers as Record<string, string>).authorization).toBe("Bearer tok");
      expect(init.redirect).toBe("error");
      calls.push({ url, body: JSON.parse(String(init.body)) });
      return url === URL1 ? start() : reply(calls.length);
    }) as typeof fetch;
    return { calls, a: new CopilotStudioAdapter({ fetchImpl, token: async () => "tok", linked: () => true, url: URL1 }) };
  }

  it("keeps one conversation per thread and shows all it said", async () => {
    const { a, calls } = studio(() => sse([{ type: "typing", text: "You" }, says("You have **9 days**."), { type: "event" }, says("Book some?", { suggestedActions: { actions: [{ title: "Yes" }, { title: "No" }] } })]));
    expect(await a.send(turn(), () => {})).toBe("You have **9 days**.\n\nBook some?\n- Yes\n- No");
    await a.send(turn({ text: "Yes" }), () => {});
    const there = `${BASE}/c%201?api-version=2022-03-01-preview`;
    expect(calls.map((c) => c.url)).toEqual([URL1, there, there]);
    expect(calls[0]!.body).toEqual({ emitStartConversationEvent: false });
    expect(calls[2]!.body).toEqual({ activity: { type: "message", text: "Yes", conversation: { id: "c 1" } } });
  });

  it("finds the conversation in the first message when the header is missing", async () => {
    const { a } = studio(() => sse([says("Hi")]), () => sse([says("Welcome", { conversation: { id: "c2" } })]));
    expect(await a.send(turn(), () => {})).toBe("Hi");
    expect(a.sessions.get("t1")).toBe("c2");
  });

  it("starts over only when Microsoft no longer knows the conversation", async () => {
    const { a, calls } = studio((n) => (n === 1 ? new Response("", { status: 404 }) : sse([says("Hi")])));
    a.sessions.set("t1", "old");
    expect(await a.send(turn(), () => {})).toBe("Hi");
    expect(calls).toHaveLength(3);
    const broken = studio(() => new Response("", { status: 500 }));
    broken.a.sessions.set("t1", "old");
    await expect(broken.a.send(turn(), () => {})).rejects.toThrow("Copilot Studio returned 500");
    expect(broken.calls).toHaveLength(1); // the agent may have acted already
  });

  it("says what is wrong", async () => {
    const fails = (r: Response) => expect(studio(() => r).a.send(turn(), () => {})).rejects;
    await fails(new Response("", { status: 401 })).toThrow(/Link Copilot Studio again/);
    await fails(new Response("", { status: 403 })).toThrow(/share it with you/);
    await fails(new Response("", { status: 402 })).toThrow(/Copilot Credits/);
    await fails(new Response("", { status: 429 })).toThrow(/Wait a minute/);
    await fails(sse([])).toThrow(/empty reply/);
    await fails(sse([says("", { attachments: [{ contentType: "application/vnd.microsoft.card.adaptive" }] })])).toThrow(/a card/);
    await fails(sse([says("Sign in", { attachments: [{ contentType: "application/vnd.microsoft.card.oauth" }] })])).toThrow(/sign in to another service/);
    await fails(sse([says("Sorry, something went wrong. Error code: OverLimit. Conversation ID: x, Time (UTC): y")])).toThrow(/failed \(OverLimit\)/);
    await expect(studio(() => sse([]), () => new Response("", { status: 404 })).a.send(turn(), () => {})).rejects.toThrow(/it is published/);
  });
});
