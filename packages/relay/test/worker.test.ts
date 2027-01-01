/**
 * The Cloudflare Workers relay (worker/worker.ts), run in the real Workers
 * runtime (workerd, via wrangler) and driven over HTTP + WebSocket exactly
 * like phones and bridges drive it.
 */
import { createHmac } from "node:crypto";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import WebSocket from "ws";
import { unstable_dev, type Unstable_DevWorker } from "wrangler";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { Agent, callTools, signIn } from "./sign-in.js";
import { b64u } from "../src/crypto.js";
import { hash } from "../src/lock.js";
import { makeToken, type OldPairRecord } from "../src/store.js";
import { generateKeyPair, makeEnvelope, openSealed, pairIdFromToken, type Envelope } from "../src/index.js";

let worker: Unstable_DevWorker;
let base = "";

beforeAll(async () => {
  process.env.WRANGLER_SEND_METRICS = "false";
  worker = await unstable_dev("test/old-record.ts", {
    config: "worker/wrangler.toml",
    vars: { ALLOW_INSECURE: "1", REPORTS_TOKEN: "owner-token", ASK_WAIT_MS: "1500", WAITING_MS: "4000" },
    persist: false,
    logLevel: "error",
    experimental: { disableExperimentalWarning: true },
  } as Parameters<typeof unstable_dev>[1]);
  base = `http://${worker.address}:${worker.port}`;
}, 120_000);
afterAll(async () => worker?.stop());

/** Every pairing comes from another address here, or the limit would stop the tests. */
let address = 0;
async function api(path: string, init: { method?: string; token?: string; body?: unknown; from?: string } = {}) {
  const res = await fetch(base + path, {
    method: init.method ?? (init.body !== undefined ? "POST" : "GET"),
    headers: { "content-type": "application/json", "cf-connecting-ip": init.from ?? `10.0.0.${++address}`, ...(init.token ? { authorization: `Bearer ${init.token}` } : {}) },
    body: init.body !== undefined ? JSON.stringify(init.body) : undefined,
  });
  return { status: res.status, json: (await res.json().catch(() => null)) as any };
}

async function pairUp(secure = false) {
  const bridgeKeys = generateKeyPair();
  const deviceKeys = generateKeyPair();
  const created = await api("/v0/pairs", { body: secure ? { bridgePub: bridgeKeys.pub } : { secure: false } });
  expect(created.status).toBe(201);
  const claim = await api(`/v0/pairs/${created.json.pair}/claim`, { body: { code: created.json.code, deviceName: "test phone", devicePub: deviceKeys.pub } });
  expect(claim.status).toBe(200);
  return { pair: created.json.pair as string, bridgeToken: created.json.bridgeToken as string, deviceToken: claim.json.deviceToken as string, mcpUrl: created.json.mcpUrl as string, deviceKeys };
}

function openWs(token: string) {
  const ws = new WebSocket(`${base.replace(/^http/, "ws")}/v0/ws?token=${token}`);
  const inbox: any[] = [];
  const waiters: (() => void)[] = [];
  ws.on("message", (d) => {
    inbox.push(JSON.parse(String(d)));
    waiters.splice(0).forEach((w) => w());
  });
  const next = async (pred: (m: any) => boolean, ms = 5000) => {
    const deadline = Date.now() + ms;
    for (;;) {
      const i = inbox.findIndex(pred);
      if (i >= 0) return inbox.splice(i, 1)[0];
      if (Date.now() > deadline) throw new Error("timeout waiting for frame");
      await new Promise<void>((r) => { waiters.push(r); setTimeout(r, 50); });
    }
  };
  return { ws, next, ready: new Promise((r, j) => { ws.once("open", r); ws.once("error", j); }) };
}

async function mcpClient(url: string) {
  const client = new Client({ name: "test-agent", version: "1.0.0" });
  await client.connect(new StreamableHTTPClientTransport(new URL(url)));
  return client;
}
const parse = (r: any) => JSON.parse(r.content[0].text);

describe("hosted relay on Cloudflare Workers", () => {
  it("answers health checks and advertises its own https origin for MCP", async () => {
    expect((await api("/healthz")).json).toMatchObject({ ok: true, service: "opencoms-relay", host: "cloudflare" });
    const p = await pairUp();
    expect(p.mcpUrl.startsWith(base + "/mcp/" + p.pair + "/")).toBe(true);
    expect(pairIdFromToken(p.bridgeToken)).toBe(p.pair);
    expect(pairIdFromToken(p.deviceToken)).toBe(p.pair);
  });

  it("pairing codes work once, and secure pairs need keys", async () => {
    const created = await api("/v0/pairs", { body: { secure: false } });
    expect((await api(`/v0/pairs/${created.json.pair}/claim`, { body: { code: "nope" } })).status).toBe(403);
    expect((await api(`/v0/pairs/${created.json.pair}/claim`, { body: { code: created.json.code } })).status).toBe(200);
    expect((await api(`/v0/pairs/${created.json.pair}/claim`, { body: { code: created.json.code } })).status).toBe(403);
    expect((await api("/v0/pairs", { body: {} })).status).toBe(400);
    expect((await api("/v0/pairs/p_doesnotexist/claim", { body: { code: "x" } })).status).toBe(404);
  });

  it("tells the bridge when a device joins and routes device -> bridge live", async () => {
    const p = await pairUp();
    const b = openWs(p.bridgeToken);
    expect((await b.next((m) => m.type === "pair.done")).body.deviceName).toBe("phone");
    const env = makeEnvelope({ pair: p.pair, from: "phone", type: "msg.user", agent: "claude-code", body: { text: "hello" } });
    const r = await api(`/v0/pairs/${p.pair}/envelopes`, { token: p.deviceToken, body: env });
    expect(r.json).toMatchObject({ accepted: [env.id], bridgeOnline: true });
    expect((await b.next((m) => m.type === "msg.user")).body.text).toBe("hello");
    b.ws.close();
  });

  it("phone long-poll gets bridge replies as they arrive, and ack clears them", async () => {
    const p = await pairUp();
    const b = openWs(p.bridgeToken);
    await b.ready;
    const start = Date.now();
    const poll = api(`/v0/pairs/${p.pair}/envelopes?wait=10`, { token: p.deviceToken });
    const reply = makeEnvelope({ pair: p.pair, from: "bridge", type: "msg.agent", agent: "claude-code", body: { text: "Hi.", segments: [{ text: "Hi." }], summary: "Hi." } });
    setTimeout(() => b.ws.send(JSON.stringify(reply)), 300);
    const r = await poll;
    expect(r.json.envelopes.map((e: Envelope) => e.id)).toEqual([reply.id]);
    expect(r.json.bridgeOnline).toBe(true);
    expect(Date.now() - start).toBeLessThan(4000);
    await api(`/v0/pairs/${p.pair}/ack`, { token: p.deviceToken, body: { ids: [reply.id] } });
    expect((await api(`/v0/pairs/${p.pair}/envelopes`, { token: p.deviceToken })).json.envelopes).toEqual([]);
    b.ws.close();
  });

  it("keeps mail for an offline bridge and flushes it when the socket connects", async () => {
    const p = await pairUp();
    const env = makeEnvelope({ pair: p.pair, from: "phone", type: "msg.user", body: { text: "while you were away" } });
    expect((await api(`/v0/pairs/${p.pair}/envelopes`, { token: p.deviceToken, body: env })).json.bridgeOnline).toBe(false);
    const b = openWs(p.bridgeToken);
    expect((await b.next((m) => m.id === env.id)).body.text).toBe("while you were away");
    b.ws.send(JSON.stringify({ ctl: "ping" }));
    expect(await b.next((m) => m.ctl === "pong")).toMatchObject({ otherOnline: false });
    b.ws.close();
  });

  it("rejects spoofed senders, foreign tokens and bad socket tokens", async () => {
    const p = await pairUp();
    const q = await pairUp();
    const spoof = makeEnvelope({ pair: p.pair, from: "bridge", type: "msg.agent", body: {} });
    expect((await api(`/v0/pairs/${p.pair}/envelopes`, { token: p.deviceToken, body: spoof })).status).toBe(400);
    expect((await api(`/v0/pairs/${p.pair}/envelopes`, { token: q.deviceToken, body: spoof })).status).toBe(401);
    const forged = openWs(p.bridgeToken.replace(/\.[^.]+$/, ".forged"));
    await expect(forged.ready).rejects.toThrow(/401/);
    const garbage = openWs("nonsense");
    await expect(garbage.ready).rejects.toThrow(/401/);
  });

  it("a phone that leaves is forgotten, and the computer can pair again", async () => {
    const p = await pairUp();
    const url = `/v0/pairs/${p.pair}`;
    await api(`${url}/push-token`, { token: p.deviceToken, body: { token: "push-1" } });
    const env = makeEnvelope({ pair: p.pair, from: "bridge", type: "msg.agent", agent: "claude", body: { text: "hi" } });
    await api(`${url}/envelopes`, { token: p.bridgeToken, body: env });
    expect((await api(`${url}/leave`, { token: p.bridgeToken, body: {} })).status).toBe(404);
    expect((await api(`${url}/leave`, { token: p.deviceToken, body: { pushToken: "push-1" } })).status).toBe(200);
    expect((await api(url, { token: p.deviceToken })).status).toBe(401);
    expect((await api(url, { token: p.bridgeToken })).json.devices).toEqual([]);
    const fresh = await api(`${url}/code`, { token: p.bridgeToken, body: {} });
    const again = await api(`${url}/claim`, { body: { code: fresh.json.code, deviceName: "phone 2" } });
    expect(again.status).toBe(200);
    expect((await api(`${url}/envelopes`, { token: again.json.deviceToken })).json.envelopes).toEqual([]);
  });

  it("lets one address make only so many pairings a minute", async () => {
    const make = (from: string) => api("/v0/pairs", { body: { secure: false }, from }).then((r) => r.status);
    const got: number[] = [];
    for (let i = 0; i < 25; i++) got.push(await make("192.0.2.1"));
    expect(got.slice(0, 10)).toEqual(Array(10).fill(201));
    expect(got).toContain(429);
    expect(await make("192.0.2.2")).toBe(201);
  });

  it("drops a pairing without a phone, but not one that has one or whose computer is there", async () => {
    const make = async () => (await api("/v0/pairs", { body: { secure: false } })).json as { pair: string; bridgeToken: string };
    const known = async (p: { pair: string; bridgeToken: string }) => (await api(`/v0/pairs/${p.pair}`, { token: p.bridgeToken })).status;
    const [unused, connected, paired, left] = [await make(), await make(), await pairUp(), await pairUp()];
    await api(`/v0/pairs/${left.pair}/leave`, { token: left.deviceToken, body: {} });
    const b = openWs(connected.bridgeToken);
    await b.ready;
    await new Promise((r) => setTimeout(r, 7000));
    expect(await Promise.all([unused, connected, paired, left].map(known))).toEqual([404, 200, 200, 404]);
    b.ws.close();
  }, 20_000);

  it("takes reports of answers, and shows them only to the owner", async () => {
    const report = { agent: "claude", reason: "harmful", text: "A bad answer", note: "Why", app: "0.1.1", extra: "dropped" };
    expect((await api("/v0/reports", { body: report })).status).toBe(201);
    expect((await api("/v0/reports", { body: { reason: "nonsense", text: "x" } })).status).toBe(400);
    expect((await api("/v0/reports", { body: { ...report, text: "x".repeat(40_000) } })).status).toBe(413);
    expect((await api("/v0/reports")).status).toBe(401);
    expect((await api("/v0/reports", { token: "wrong" })).status).toBe(401);
    const { reports } = (await api("/v0/reports", { token: "owner-token" })).json;
    expect(reports).toHaveLength(1);
    expect(reports[0]).toEqual({ id: 1, ts: expect.any(Number), agent: "claude", reason: "harmful", text: "A bad answer", note: "Why", app: "0.1.1" });
  });

  it("unlink revokes the tokens and wipes the pairing", async () => {
    const p = await pairUp();
    expect((await api(`/v0/pairs/${p.pair}`, { method: "DELETE", token: p.deviceToken })).status).toBe(200);
    expect((await api(`/v0/pairs/${p.pair}`, { token: p.bridgeToken })).status).toBe(404);
  });

  it("either side can see the address for agents and replace it", async () => {
    const p = await pairUp();
    const other = await pairUp();
    const path = `/v0/pairs/${p.pair}/mcp-url`;
    for (const token of [p.deviceToken, p.bridgeToken]) expect((await api(path, { token })).json).toEqual({ mcpUrl: p.mcpUrl });
    expect((await api(path)).status).toBe(401);
    expect((await api(path, { method: "POST", token: other.deviceToken })).status).toBe(401);

    const made = await api(path, { method: "POST", token: p.deviceToken });
    expect(made.status).toBe(200);
    expect(made.json.mcpUrl).not.toBe(p.mcpUrl);
    expect((await api(path, { token: p.bridgeToken })).json).toEqual(made.json);
    expect((await fetch(p.mcpUrl, { method: "POST", body: "{}" })).status).toBe(401);
    const c = await mcpClient(made.json.mcpUrl);
    expect((await c.listTools()).tools.length).toBe(6);
    await c.close();
  });

  it("locks a pairing from before the locks, and everything of it goes on working", async () => {
    const id = "p_before";
    const old: OldPairRecord = {
      id, createdAt: Date.now(), secure: false, bridgeToken: makeToken("b", id), mcpSecret: "old-secret", pushTokens: [], budget: { day: "", used: 0, limit: 10 },
      devices: [{ token: makeToken("d", id), createdAt: Date.now(), ...{ name: "Secret Phone 9" } }], connect: { list: [{ client: "x", ...{ name: "Old agent" } }] },
    };
    const said = makeEnvelope({ pair: id, from: "phone", type: "msg.user", agent: "mcp:claude", body: { text: "readable once" } });
    const asked = { pair: id, questionId: "q_1", expiresAt: Date.now() + 60_000, answer: { questionId: "q_1", choice: "readable too" } };
    const kept = async (kv?: object) => JSON.stringify((await api(`/v0/pairs/${id}/kv`, { body: kv ?? {} })).json);
    await kept({ pair: old, inbox: [said], [`ask:${id}|q_1`]: asked });
    await new Promise((r) => setTimeout(r, 300)); // it starts anew, as after a deploy

    const b = openWs(old.bridgeToken);
    await b.ready;
    const now = await kept();
    expect(now).not.toMatch(/readable once|readable too/);
    // The record itself stays for three days, in case the relay has to go back a version.
    expect(now).toContain("old-secret");
    const c = await mcpClient(`${base}/mcp/${id}/old-secret`);
    expect(parse(await c.callTool({ name: "get_answer", arguments: { questionId: "q_1" } }))).toMatchObject({ status: "answered", choice: "readable too" });
    expect(parse(await c.callTool({ name: "check_inbox", arguments: { character: "claude" } })).messages).toMatchObject([{ text: "readable once" }]);
    await c.close();
    const phone = old.devices[0]!.token;
    const made = await api(`/v0/pairs/${id}/mcp-url`, { method: "POST", token: phone });
    expect(made.status).toBe(200);
    // Something was taken back, so the old record has to go at once.
    const after = await kept();
    for (const s of ["old-secret", old.bridgeToken, phone, "Secret Phone", "Old agent"]) expect(after).not.toContain(s);
    expect((await api(`/v0/pairs/${id}/mcp-url`, { token: old.bridgeToken })).json).toEqual(made.json);
    b.ws.close();
  });

  it("lets an agent from before the locks sign in again with the id it kept", async () => {
    const id = "p_kept";
    const old: OldPairRecord = {
      id, createdAt: Date.now(), secure: false, bridgeToken: makeToken("b", id), mcpSecret: "s", pushTokens: [], budget: { day: "", used: 0, limit: 10 },
      devices: [{ token: makeToken("d", id), createdAt: Date.now() }],
    };
    const agent = new Agent();
    const body = b64u.enc(Buffer.from(JSON.stringify({ n: "Claude", r: [agent.redirectUrl] })));
    const signed = (key: string) => `${body}.${b64u.enc(createHmac("sha256", key).update(`oauth client|${body}`).digest())}`;
    const client_id = signed(old.bridgeToken);
    agent.info = { client_id };
    const kv = async (put: object) => (await api(`/v0/pairs/${id}/kv`, { body: put })).json as { k: string; v: string }[];
    await kv({ pair: { ...old, connect: { list: [{ client: hash(client_id) }] } } });
    await new Promise((r) => setTimeout(r, 300));
    // The first version with the locks forgot the ids. The old record still has them.
    const { oldClients, ...link } = JSON.parse((await kv({})).find((x) => x.k === "link")!.v);
    expect(oldClients).toEqual([hash(client_id)]);
    await kv({ link });
    await new Promise((r) => setTimeout(r, 300));

    const p = { pair: id, deviceToken: old.devices[0]!.token, bridgeToken: old.bridgeToken };
    // "invalid_client" would mean: register anew, which not every agent does.
    const refresh = await fetch(`${base}/oauth/${id}/token`, { method: "POST", body: new URLSearchParams({ grant_type: "refresh_token", client_id, refresh_token: "from before" }) });
    expect(await refresh.json()).toMatchObject({ error: "invalid_grant" });
    await signIn(api, p, agent);
    expect(agent.info.client_id).toBe(client_id);
    // Nobody can make up an id, and the next person's phone doesn't know this one.
    const page = async (c: string) => (await fetch(`${base}/oauth/${id}/authorize?client_id=${c}`, { redirect: "manual" })).status;
    expect(await page(client_id)).toBe(302);
    expect(await page(signed("made up"))).toBe(400);
    await api(`/v0/pairs/${id}/leave`, { token: p.deviceToken, body: {} });
    expect(await page(client_id)).toBe(400);
  });

  it("knows nothing about made-up pairings, and pairs as before", async () => {
    for (const path of ["/v0/pairs/p_madeup", "/v0/pairs/p_madeup/envelopes", "/mcp/p_madeup/x"]) expect((await api(path)).status).toBe(404);
    expect((await api("/v0/pairs/p_madeup/claim", { body: { code: "x" } })).status).toBe(404);
    expect((await api("/v0/ws?token=d_p_madeup.x")).status).toBe(401);
    expect((await api(`/v0/pairs/${(await pairUp()).pair}/envelopes`)).status).toBe(401);
  });

  it("brings unconfirmed progress to a phone that connects again, once", async () => {
    const p = await pairUp();
    const b = openWs(p.bridgeToken);
    const dead = openWs(p.deviceToken);
    await Promise.all([b.ready, dead.ready]);
    const e = makeEnvelope({ pair: p.pair, from: "bridge", type: "status", body: { state: "working" } });
    b.ws.send(JSON.stringify(e));
    await dead.next((m) => m.id === e.id); // seen, never confirmed
    dead.ws.terminate();
    const d = openWs(p.deviceToken);
    await d.next((m) => m.id === e.id);
    d.ws.send(JSON.stringify({ ctl: "ack", ids: [e.id] }));
    await new Promise((r) => setTimeout(r, 200));
    expect((await api(`/v0/pairs/${p.pair}/envelopes`, { token: p.deviceToken })).json.envelopes).toEqual([]);
    b.ws.close();
    d.ws.close();
  });

  it("remote MCP: six tools, sealed notify_me for secure pairs", async () => {
    const p = await pairUp(true);
    const d = openWs(p.deviceToken);
    await d.ready;
    const c = await mcpClient(p.mcpUrl);
    expect((await c.listTools()).tools.map((t) => t.name).sort()).toEqual(["ask_me", "check_inbox", "get_answer", "notify_me", "reply", "set_mood"]);
    await c.callTool({ name: "notify_me", arguments: { text: "Build finished. All green.", emotion: "happy" } });
    const env = await d.next((m) => m.type === "msg.agent");
    expect(env.body.$enc).toBe("x1s");
    expect(openSealed<any>(p.deviceKeys.priv, env)).toMatchObject({ text: "Build finished. All green.", summary: "Build finished." });
    await c.close();
    d.ws.close();
    expect((await fetch(p.mcpUrl.replace(/[^/]+$/, "wrong"), { method: "POST", body: "{}" })).status).toBe(401);
  });

  it("remote MCP: ask_me answered live, and a late answer is kept for get_answer", async () => {
    const p = await pairUp();
    const d = openWs(p.deviceToken);
    await d.ready;
    d.ws.on("message", (raw) => {
      const m = JSON.parse(String(raw));
      if (m.type === "ask" && m.body.text === "Deploy now?") {
        d.ws.send(JSON.stringify(makeEnvelope({ pair: p.pair, from: "watch", type: "answer", body: { questionId: m.body.questionId, choice: "Ship it" } })));
      }
    });
    const c = await mcpClient(p.mcpUrl);
    expect(parse(await c.callTool({ name: "ask_me", arguments: { question: "Deploy now?", options: ["Ship it", "Wait"] } }))).toMatchObject({ status: "answered", choice: "Ship it" });

    const late = parse(await c.callTool({ name: "ask_me", arguments: { question: "Lunch?", expires_in_s: 60 } }));
    expect(late.status).toBe("pending");
    await api(`/v0/pairs/${p.pair}/envelopes`, { token: p.deviceToken, body: makeEnvelope({ pair: p.pair, from: "phone", type: "answer", body: { questionId: late.questionId, text: "tacos" } }) });
    expect(parse(await c.callTool({ name: "get_answer", arguments: { questionId: late.questionId } }))).toMatchObject({ status: "answered", text: "tacos" });

    await api(`/v0/pairs/${p.pair}/envelopes`, { token: p.deviceToken, body: makeEnvelope({ pair: p.pair, from: "watch", type: "msg.user", agent: "mcp:claude-app", body: { text: "check the logs" } }) });
    expect(parse(await c.callTool({ name: "check_inbox", arguments: {} })).messages.map((m: any) => m.text)).toEqual(["check the logs"]);
    expect(parse(await c.callTool({ name: "check_inbox", arguments: {} })).messages).toEqual([]);
    await c.close();
    d.ws.close();
  });

  it("lets agents sign in at the address without a key, once the phone allows it", async () => {
    const p = await pairUp(true);
    const a = await signIn(api, p);
    expect(a.request).toMatchObject({ name: "Claude", host: "claude.ai" });
    expect((await callTools(p.mcpUrl)).status).toBe(200);
    const [c] = await a.connections();
    expect((await api(`/v0/pairs/${p.pair}/sign-ins`, { token: p.deviceToken, body: { id: c!.id, remove: true } })).status).toBe(200);
    expect((await callTools(a.url, a.agent.kept!.access_token)).status).toBe(401);
    expect((await fetch(`${base}/.well-known/oauth-protected-resource/mcp/p_nothere1234`)).status).toBe(404);
  });

  it("stops a program that calls without end, and nobody else", async () => {
    const p = await pairUp();
    const q = await pairUp();
    const call = (url: string, from: string) => fetch(url, { headers: { "cf-connecting-ip": from } });
    const all = await Promise.all(Array.from({ length: 160 }, () => call(p.mcpUrl, "198.51.100.1")));
    const stopped = all.filter((r) => r.status === 429);
    // The limit is only roughly kept, on purpose.
    expect(stopped.length).toBeGreaterThan(0);
    expect(all.length - stopped.length).toBeGreaterThanOrEqual(100);
    expect(stopped[0]!.headers.get("retry-after")).toBe("60");
    expect((await call(p.mcpUrl, "198.51.100.2")).status).toBe(405);
    expect((await call(q.mcpUrl, "198.51.100.1")).status).toBe(405);
    expect((await api(`/v0/pairs/${p.pair}`, { token: p.deviceToken, from: "198.51.100.1" })).status).toBe(200);
  });

  /** An agent's program asks for a stream after connecting, and again a second after one ends, for as long as it runs. */
  it("offers no stream, so an open agent doesn't come back every second", async () => {
    const p = await pairUp();
    const asked: string[] = [];
    const client = new Client({ name: "test-agent", version: "1.0.0" });
    await client.connect(new StreamableHTTPClientTransport(new URL(p.mcpUrl), {
      fetch: async (url, init) => {
        const res = await fetch(url, init);
        asked.push(`${init?.method} ${res.status}`);
        return res;
      },
    }));
    await new Promise((r) => setTimeout(r, 3500));
    expect(asked.filter((a) => a.startsWith("GET"))).toEqual(["GET 405"]);
    expect((await client.listTools()).tools).toHaveLength(6);
    await client.close();
    const gone = await fetch(p.mcpUrl, { method: "DELETE" });
    expect([gone.status, gone.headers.get("allow")]).toEqual([405, "POST"]);
    // Who isn't let in still learns that first.
    expect((await fetch(`${p.mcpUrl}x`)).status).toBe(401);
  });
});
