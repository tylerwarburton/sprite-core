import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { MAX_CONNECTIONS, REQUEST_TTL_MS, UNUSED_CONNECTION_MS } from "../src/oauth.js";
import WebSocket from "ws";
import { generateKeyPair, MemoryPusher, startRelay, type Relay } from "../src/index.js";
import { Agent, callTools, openPage, signIn } from "./sign-in.js";

let relay: Relay;
let pusher: MemoryPusher;
beforeEach(async () => {
  pusher = new MemoryPusher();
  relay = await startRelay({ pusher, port: 0, host: "127.0.0.1", log: () => {} });
});
afterEach(async () => {
  vi.useRealTimers();
  await relay.close();
});

async function api(path: string, init: { method?: string; token?: string; body?: unknown } = {}) {
  const res = await fetch(relay.url + path, {
    method: init.method ?? (init.body !== undefined ? "POST" : "GET"),
    headers: { "content-type": "application/json", ...(init.token ? { authorization: `Bearer ${init.token}` } : {}) },
    body: init.body !== undefined ? JSON.stringify(init.body) : undefined,
  });
  return { status: res.status, json: (await res.json().catch(() => null)) as any };
}

async function pairUp() {
  const made = (await api("/v0/pairs", { body: { bridgePub: generateKeyPair().pub } })).json;
  const phone = (await api(`/v0/pairs/${made.pair}/claim`, { body: { code: made.code, deviceName: "phone", devicePub: generateKeyPair().pub } })).json;
  return { pair: made.pair as string, bridgeToken: made.bridgeToken as string, deviceToken: phone.deviceToken as string, mcpUrl: made.mcpUrl as string };
}

const form = async (url: string, fields: Record<string, string>) => {
  const res = await fetch(url, { method: "POST", body: new URLSearchParams(fields) });
  return { status: res.status, json: (await res.json()) as any };
};
const refresh = (p: { pair: string }, a: Agent, token: string) =>
  form(`${relay.url}/oauth/${p.pair}/token`, { grant_type: "refresh_token", refresh_token: token, client_id: a.info!.client_id });
/** A minute-by-minute clock isn't needed: only what the relay reads. */
const later = (ms: number) => vi.useFakeTimers({ toFake: ["Date"], now: Date.now() + ms });

describe("agents sign in instead of having a key in the address", () => {
  it("lets one in after the phone's yes, next to the old address, and removes it alone", async () => {
    const p = await pairUp();
    const a = await signIn(api, p);
    const b = await signIn(api, p, new Agent("ChatGPT", "https://chatgpt.com/connector_platform_oauth_redirect"));
    expect(await a.connections()).toMatchObject([{ name: "Claude", host: "claude.ai" }, { name: "ChatGPT", host: "chatgpt.com" }]);
    expect((await callTools(p.mcpUrl)).status).toBe(200);

    const [first] = await a.connections();
    await api(`/v0/pairs/${p.pair}/connections`, { token: p.deviceToken, body: { id: first!.id, remove: true } });
    expect((await callTools(a.url, a.agent.kept!.access_token)).status).toBe(401);
    expect((await refresh(p, a.agent, a.agent.kept!.refresh_token!)).json.error).toBe("invalid_grant");
    expect((await callTools(b.url, b.agent.kept!.access_token)).status).toBe(200);
    // Replacing the address with a key is about that one only.
    await api(`/v0/pairs/${p.pair}/mcp-url`, { method: "POST", token: p.deviceToken, body: {} });
    expect((await callTools(p.mcpUrl)).status).toBe(401);
    expect((await callTools(b.url, b.agent.kept!.access_token)).status).toBe(200);
  });

  it("keeps no token that can be read, and a wrong one leads to the sign-in", async () => {
    const p = await pairUp();
    const a = await signIn(api, p);
    const kept = JSON.stringify(relay.store.pairs.get(p.pair));
    for (const t of [a.agent.kept!.access_token, a.agent.kept!.refresh_token!]) expect(kept).not.toContain(t);
    const no = await callTools(a.url, "wrong");
    expect(no.status).toBe(401);
    expect(no.headers.get("www-authenticate")).toContain(`/.well-known/oauth-protected-resource/mcp/${p.pair}"`);
    // The address with a key never offers it.
    expect((await callTools(a.url + "/wrong")).headers.get("www-authenticate")).toBeNull();
  });

  it("gives a code out once, and only to the agent that asked", async () => {
    const p = await pairUp();
    const a = await signIn(api, p);
    const token = `${relay.url}/oauth/${p.pair}/token`;
    const again = await form(token, { grant_type: "authorization_code", code: a.code, client_id: a.agent.info!.client_id, code_verifier: a.agent.codeVerifier() });
    expect(again.json.error).toBe("invalid_grant");

    const other = new Agent();
    await expect(signInUntilCode(p, other)).resolves.toMatchObject({ error: "invalid_grant" });
  });

  /** Allowed on the phone, but swapped with the wrong secret. */
  async function signInUntilCode(p: Awaited<ReturnType<typeof pairUp>>, agent: Agent) {
    const { client_id } = (await api(`/oauth/${p.pair}/register`, { body: agent.clientMetadata })).json;
    const page = await openPage(new URL(`${relay.url}/oauth/${p.pair}/authorize?${new URLSearchParams({ response_type: "code", client_id, redirect_uri: agent.redirectUrl, code_challenge: "x".repeat(43), code_challenge_method: "S256" })}`));
    const { requests } = (await api(`/v0/pairs/${p.pair}/connections`, { token: p.deviceToken })).json;
    await api(`/v0/pairs/${p.pair}/connections`, { token: p.deviceToken, body: { id: requests[0].id, allow: true } });
    const code = new URL((await page.wait()).to!).searchParams.get("code")!;
    return (await form(`${relay.url}/oauth/${p.pair}/token`, { grant_type: "authorization_code", code, client_id, code_verifier: "not it" })).json;
  }

  it("says no when the phone does, and forgets a request nobody answered", async () => {
    const p = await pairUp();
    const agent = new Agent();
    const { client_id } = (await api(`/oauth/${p.pair}/register`, { body: agent.clientMetadata })).json;
    const ask = () => openPage(new URL(`${relay.url}/oauth/${p.pair}/authorize?${new URLSearchParams({ response_type: "code", client_id, redirect_uri: agent.redirectUrl, state: "s", code_challenge: "x".repeat(43), code_challenge_method: "S256" })}`));
    const path = `/v0/pairs/${p.pair}/connections`;
    const page = await ask();
    const [r] = (await api(path, { token: p.deviceToken })).json.requests;
    await api(path, { token: p.deviceToken, body: { id: r.id, allow: false } });
    const no = await page.wait();
    expect(no.state).toBe("denied");
    expect(no.to).toMatch(/^https:\/\/claude\.ai\/api\/mcp\/auth_callback\?error=access_denied&state=s&iss=/);

    const slow = await ask();
    const [late] = (await api(path, { token: p.deviceToken })).json.requests;
    later(REQUEST_TTL_MS + 1000);
    expect(await slow.wait()).toEqual({ state: "gone" });
    expect((await api(path, { token: p.deviceToken })).json.requests).toEqual([]);
    expect((await api(path, { token: p.deviceToken, body: { id: late.id, allow: true } })).status).toBe(404);
  });

  it("tells the phone at once, and wakes a sleeping one only for the first", async () => {
    const p = await pairUp();
    await api(`/v0/pairs/${p.pair}/push-token`, { token: p.deviceToken, body: { token: "t" } });
    const ws = new WebSocket(`${relay.wsUrl}?token=${p.deviceToken}`);
    const got: string[] = [];
    ws.on("message", (d) => got.push(String(d)));
    await new Promise((r) => ws.once("open", r));
    const { client_id } = (await api(`/oauth/${p.pair}/register`, { body: new Agent().clientMetadata })).json;
    const ask = () => openPage(new URL(`${relay.url}/oauth/${p.pair}/authorize?${new URLSearchParams({ response_type: "code", client_id, code_challenge: "x".repeat(43), code_challenge_method: "S256" })}`));
    await ask();
    await ask();
    await vi.waitFor(() => expect(got).toEqual(['{"ctl":"connect"}', '{"ctl":"connect"}']));
    expect(pusher.sent).toHaveLength(1);
    ws.close();
  });

  it("keeps an allowed request while others flood it, and takes no endless state", async () => {
    const p = await pairUp();
    const agent = new Agent();
    const { client_id } = (await api(`/oauth/${p.pair}/register`, { body: agent.clientMetadata })).json;
    const ask = (state: string) => openPage(new URL(`${relay.url}/oauth/${p.pair}/authorize?${new URLSearchParams({ response_type: "code", client_id, state, code_challenge: "x".repeat(43), code_challenge_method: "S256" })}`));
    const path = `/v0/pairs/${p.pair}/connections`;
    const page = await ask("s");
    const [r] = (await api(path, { token: p.deviceToken })).json.requests;
    await api(path, { token: p.deviceToken, body: { id: r.id, allow: true } });
    for (let i = 0; i < 12; i++) await ask("s");
    expect((await page.wait()).state).toBe("allowed");
    expect((await api(path, { token: p.deviceToken })).json.requests).toHaveLength(5);
    expect((await ask("s".repeat(4001))).res.status).toBe(400);
  });

  it("never sends the person to an address the agent didn't register", async () => {
    const p = await pairUp();
    const base = `${relay.url}/oauth/${p.pair}`;
    expect((await api(`/oauth/${p.pair}/register`, { body: { client_name: "x", redirect_uris: ["javascript:alert(1)"] } })).status).toBe(400);
    expect((await api(`/oauth/${p.pair}/register`, { body: { client_name: "x", redirect_uris: ["http://example.com/cb"] } })).status).toBe(400);
    const { client_id, client_name } = (await api(`/oauth/${p.pair}/register`, { body: { client_name: "A\u202e\nB<script>", redirect_uris: ["http://localhost:1/cb"] } })).json;
    expect(client_name).toBe("A B<script>");
    const go = (redirect_uri: string, id = client_id) =>
      openPage(new URL(`${base}/authorize?${new URLSearchParams({ response_type: "code", client_id: id, redirect_uri, code_challenge: "x".repeat(43), code_challenge_method: "S256" })}`));
    expect((await go("https://evil.example/cb")).res.status).toBe(400);
    expect((await go("http://localhost:1/cb", client_id.replace(/.$/, client_id.endsWith("A") ? "B" : "A"))).res.status).toBe(400);
    // A program on the computer takes any free port.
    const ok = await go("http://localhost:5999/cb");
    expect(ok.res.status).toBe(200);
    expect(ok.res.headers.get("content-security-policy")).toContain("frame-ancestors 'none'");
    // Another pairing's agent means nothing here.
    const q = await pairUp();
    expect((await openPage(new URL(`${relay.url}/oauth/${q.pair}/authorize?client_id=${client_id}&redirect_uri=http://localhost:1/cb`))).res.status).toBe(400);
  });

  it("renews tokens, also when the answer got lost, and ends an agent that stayed away", async () => {
    const p = await pairUp();
    const a = await signIn(api, p);
    const old = a.agent.kept!;
    later(61 * 60_000);
    expect((await callTools(a.url, old.access_token)).status).toBe(401);
    expect((await refresh(p, a.agent, old.refresh_token!)).status).toBe(200); // lost on the way
    const got = (await refresh(p, a.agent, old.refresh_token!)).json;
    expect((await callTools(a.url, got.access_token)).status).toBe(200);
    // It arrived, so the one before is over.
    expect((await refresh(p, a.agent, old.refresh_token!)).json.error).toBe("invalid_grant");
    later(UNUSED_CONNECTION_MS + 1000);
    expect((await refresh(p, a.agent, got.refresh_token)).json.error).toBe("invalid_grant");
  });

  it("has room for so many, and unlinking the phone ends them all", async () => {
    const p = await pairUp();
    const a = await signIn(api, p);
    for (let i = 0; i < MAX_CONNECTIONS; i++) await signIn(api, p);
    expect(await a.connections()).toHaveLength(MAX_CONNECTIONS);
    const last = await signIn(api, p);
    await api(`/v0/pairs/${p.pair}/leave`, { token: p.deviceToken, body: {} });
    expect((await callTools(last.url, last.agent.kept!.access_token)).status).toBe(401);
  }, 30_000);
});
