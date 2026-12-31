import { sameSecret } from "../src/lock.js";
import { authInPair, claimCode, IDLE_TTL_MS, keepWaiting, newPairRecord, refreshCode, removeDevice, Store, UNUSED_TTL_MS, WAITING_TTL_MS } from "../src/store.js";
import { tidyConnect } from "../src/oauth.js";
import { readFileSync } from "node:fs";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import WebSocket from "ws";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import {
  decryptBody, deriveKey, encryptBody, encryptText, generateKeyPair, makeEnvelope, MemoryPusher, openSealed, startRelay, summarize, ulid,
  validateEnvelope, type Envelope, type Relay,
} from "../src/index.js";

let relay: Relay;
let pusher: MemoryPusher;

beforeEach(async () => {
  pusher = new MemoryPusher();
  relay = await startRelay({ port: 0, host: "127.0.0.1", pusher, allowInsecure: true, askWaitMs: 1500, log: () => {} });
});
afterEach(async () => relay.close());

async function api(path: string, init: { method?: string; token?: string; body?: unknown } = {}) {
  const res = await fetch(relay.url + path, {
    method: init.method ?? (init.body !== undefined ? "POST" : "GET"),
    headers: { "content-type": "application/json", ...(init.token ? { authorization: `Bearer ${init.token}` } : {}) },
    body: init.body !== undefined ? JSON.stringify(init.body) : undefined,
  });
  return { status: res.status, json: (await res.json().catch(() => null)) as any };
}

async function pairUp(secure = false) {
  const bridgeKeys = generateKeyPair();
  const deviceKeys = generateKeyPair();
  const created = await api("/v0/pairs", { body: secure ? { bridgePub: bridgeKeys.pub } : { secure: false } });
  expect(created.status).toBe(201);
  const claim = await api(`/v0/pairs/${created.json.pair}/claim`, {
    body: { code: created.json.code, deviceName: "test phone", devicePub: deviceKeys.pub },
  });
  expect(claim.status).toBe(200);
  return { pair: created.json.pair as string, bridgeToken: created.json.bridgeToken as string, deviceToken: claim.json.deviceToken as string, mcpUrl: created.json.mcpUrl as string, bridgeKeys, deviceKeys };
}

function openWs(token: string) {
  const ws = new WebSocket(`${relay.wsUrl}?token=${token}`);
  const inbox: any[] = [];
  const waiters: (() => void)[] = [];
  ws.on("message", (d) => {
    inbox.push(JSON.parse(String(d)));
    waiters.splice(0).forEach((w) => w());
  });
  const next = async (pred: (m: any) => boolean, ms = 3000) => {
    const deadline = Date.now() + ms;
    for (;;) {
      const i = inbox.findIndex(pred);
      if (i >= 0) return inbox.splice(i, 1)[0];
      if (Date.now() > deadline) throw new Error("timeout waiting for frame");
      await new Promise<void>((r) => { waiters.push(r); setTimeout(r, 50); });
    }
  };
  return { ws, inbox, next, ready: new Promise((r) => ws.once("open", r)) };
}

describe("envelope helpers", () => {
  it("makes valid ULIDs and envelopes", () => {
    const id = ulid();
    expect(id).toMatch(/^[0-9A-HJKMNP-TV-Z]{26}$/);
    expect(validateEnvelope(makeEnvelope({ pair: "p", from: "phone", type: "msg.user", body: { text: "hi" } }))).toBeNull();
    expect(validateEnvelope({ v: 1 })).toMatch(/v must be 0/);
    expect(validateEnvelope({ ...makeEnvelope({ pair: "p", from: "phone", type: "x", body: {} }), from: "evil" })).toMatch(/from/);
  });
  it("summarizes to the first sentence within 120 chars", () => {
    expect(summarize("Done. The build passed.")).toBe("Done.");
    expect(summarize("x".repeat(200)).length).toBe(120);
  });
});

describe("x1 crypto", () => {
  it("round-trips between two key pairs and binds the header", () => {
    const a = generateKeyPair();
    const b = generateKeyPair();
    const env = makeEnvelope({ pair: "p_1", from: "phone", type: "msg.user", body: null as unknown });
    const kA = deriveKey(a.priv, b.pub, "p_1");
    const kB = deriveKey(b.priv, a.pub, "p_1");
    env.body = encryptBody(kA, env, { text: "secret" });
    expect(decryptBody(kB, env)).toEqual({ text: "secret" });
    expect(() => decryptBody(kB, { ...env, type: "msg.agent" })).toThrow();
  });

  it("notices a changed agent, conversation or time", () => {
    // The phone's own test opens the same message (X1Test.kt).
    const env = JSON.parse(readFileSync(new URL("../../protocol/fixtures/valid/encrypted-proof.json", import.meta.url), "utf8"));
    const key = deriveKey("AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI", "pOCSkrZRwni5dyxWn1-puxPZBrRqtoyd-dwrRAn4ogk", env.pair);
    expect(decryptBody(key, env)).toEqual({ text: "hi" });
    expect(decryptBody(key, { ...env, wake: true })).toEqual({ text: "hi" }); // only a hint for the relay
    const { agent, thread, ...bare } = env;
    for (const changed of [{ ...env, agent: "claude" }, { ...env, thread: "t_2" }, { ...env, ts: env.ts + 1 }, { ...bare, thread }, { ...bare, agent }, { ...env, body: { ...env.body, h: "" } }])
      expect(() => decryptBody(key, changed)).toThrow("changed on the way");
    expect(decryptBody(key, { ...env, body: { ...env.body, h: undefined } })).toEqual({ text: "hi" }); // from before the line break
    // Moving a character from one field to the next is a change too.
    const two = { ...env, agent: "a", thread: "bc" };
    two.body = encryptBody(key, two, {});
    expect(() => decryptBody(key, { ...two, agent: "ab", thread: "c" })).toThrow("changed on the way");
  });

  it("notices a proof that was taken off", () => {
    const env = JSON.parse(readFileSync(new URL("../../protocol/fixtures/valid/encrypted-proof-marked.json", import.meta.url), "utf8"));
    const key = deriveKey("AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI", "pOCSkrZRwni5dyxWn1-puxPZBrRqtoyd-dwrRAn4ogk", env.pair);
    expect(decryptBody(key, env)).toEqual({ text: "hi" });
    const { h: _, ...body } = env.body;
    expect(() => decryptBody(key, { ...env, agent: "claude", body })).toThrow("taken off");
    // A version from before the proof ends its text without a line break, also when what was written ends with one.
    expect(decryptBody(key, { ...env, body: { $enc: "x1", ...encryptText(key, env, JSON.stringify("hi\n")) } })).toBe("hi\n");
  });
});

describe("pairing", () => {
  it("rejects a reused or wrong code", async () => {
    const created = await api("/v0/pairs", { body: { secure: false } });
    expect((await api(`/v0/pairs/${created.json.pair}/claim`, { body: { code: "nope" } })).status).toBe(403);
    expect((await api(`/v0/pairs/${created.json.pair}/claim`, { body: { code: created.json.code } })).status).toBe(200);
    expect((await api(`/v0/pairs/${created.json.pair}/claim`, { body: { code: created.json.code } })).status).toBe(403);
  });
  it("refuses plaintext pairs unless allowed", async () => {
    const strict = await startRelay({ port: 0, host: "127.0.0.1", log: () => {} });
    const r = await fetch(strict.url + "/v0/pairs", { method: "POST", body: JSON.stringify({ secure: false }) });
    expect(r.status).toBe(400);
    await strict.close();
  });
  it("tells the bridge when a device joins", async () => {
    const p = await pairUp();
    const b = openWs(p.bridgeToken);
    const joined = await b.next((m) => m.type === "pair.done");
    expect(joined.body.deviceName).toBe("phone"); // what it says about itself goes no further
    b.ws.close();
  });
});

describe("routing", () => {
  it("delivers device -> bridge over WebSocket and reports bridgeOnline", async () => {
    const p = await pairUp();
    const b = openWs(p.bridgeToken);
    await b.ready;
    const env = makeEnvelope({ pair: p.pair, from: "phone", type: "msg.user", agent: "openrouter", body: { text: "hello" } });
    const r = await api(`/v0/pairs/${p.pair}/envelopes`, { token: p.deviceToken, body: env });
    expect(r.json).toMatchObject({ accepted: [env.id], bridgeOnline: true });
    expect((await b.next((m) => m.type === "msg.user")).body.text).toBe("hello");
    b.ws.close();
  });

  it("queues for an offline device, pushes, and long-polls until acked", async () => {
    const p = await pairUp();
    await api(`/v0/pairs/${p.pair}/push-token`, { token: p.deviceToken, body: { token: "fcm-123" } });
    const b = openWs(p.bridgeToken);
    await b.ready;
    const reply = makeEnvelope({ pair: p.pair, from: "bridge", type: "msg.agent", agent: "openrouter", body: { text: "Hi.", segments: [{ text: "Hi." }], summary: "Hi." } });
    b.ws.send(JSON.stringify(reply));
    await b.next((m) => m.ctl === "accepted");
    expect(pusher.sent).toHaveLength(1);
    expect(pusher.sent[0]).toEqual(["fcm-123"]);

    const polled = await api(`/v0/pairs/${p.pair}/envelopes?wait=1`, { token: p.deviceToken });
    expect(polled.json.envelopes.map((e: Envelope) => e.id)).toEqual([reply.id]);
    await api(`/v0/pairs/${p.pair}/ack`, { token: p.deviceToken, body: { ids: [reply.id] } });
    expect((await api(`/v0/pairs/${p.pair}/envelopes`, { token: p.deviceToken })).json.envelopes).toEqual([]);
    b.ws.close();
  });

  it("long poll returns as soon as something arrives", async () => {
    const p = await pairUp();
    const start = Date.now();
    const poll = api(`/v0/pairs/${p.pair}/envelopes?wait=5`, { token: p.deviceToken });
    setTimeout(() => {
      void api(`/v0/pairs/${p.pair}/envelopes`, { token: p.bridgeToken, body: makeEnvelope({ pair: p.pair, from: "bridge", type: "status", body: { state: "received" } }) });
    }, 200);
    const r = await poll;
    expect(r.json.envelopes[0].type).toBe("status");
    expect(Date.now() - start).toBeLessThan(2000);
  });

  it("flushes the mailbox when a socket connects", async () => {
    const p = await pairUp();
    const env = makeEnvelope({ pair: p.pair, from: "phone", type: "msg.user", body: { text: "while you were away" } });
    await api(`/v0/pairs/${p.pair}/envelopes`, { token: p.deviceToken, body: env });
    const b = openWs(p.bridgeToken);
    expect((await b.next((m) => m.id === env.id)).body.text).toBe("while you were away");
    b.ws.close();
  });

  it("rejects spoofed senders and foreign tokens", async () => {
    const p = await pairUp();
    const q = await pairUp();
    const spoof = makeEnvelope({ pair: p.pair, from: "bridge", type: "msg.agent", body: {} });
    expect((await api(`/v0/pairs/${p.pair}/envelopes`, { token: p.deviceToken, body: spoof })).status).toBe(400);
    expect((await api(`/v0/pairs/${p.pair}/envelopes`, { token: q.deviceToken, body: spoof })).status).toBe(401);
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

  it("unlink revokes the tokens", async () => {
    const p = await pairUp();
    expect((await api(`/v0/pairs/${p.pair}`, { method: "DELETE", token: p.deviceToken })).status).toBe(200);
    expect((await api(`/v0/pairs/${p.pair}`, { token: p.bridgeToken })).status).toBe(401);
  });
});

describe("remote MCP", () => {
  it("has no stream to open and no session to end", async () => {
    const p = await pairUp();
    for (const method of ["GET", "DELETE"]) {
      const res = await fetch(p.mcpUrl, { method, headers: { accept: "text/event-stream" } });
      expect([method, res.status, res.headers.get("allow")]).toEqual([method, 405, "POST"]);
    }
  });

  async function mcpClient(url: string) {
    const client = new Client({ name: "test-agent", version: "1.0.0" });
    await client.connect(new StreamableHTTPClientTransport(new URL(url)));
    return client;
  }
  const parse = (r: any) => JSON.parse(r.content[0].text);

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

  it("lists the six tools and rejects a wrong secret", async () => {
    const p = await pairUp();
    const c = await mcpClient(p.mcpUrl);
    const names = (await c.listTools()).tools.map((t) => t.name).sort();
    expect(names).toEqual(["ask_me", "check_inbox", "get_answer", "notify_me", "reply", "set_mood"]);
    await c.close();
    const bad = await fetch(p.mcpUrl.replace(/[^/]+$/, "wrong"), { method: "POST", body: "{}" });
    expect(bad.status).toBe(401);
  });

  it("notify_me reaches the device, sealed when the pair is secure", async () => {
    const p = await pairUp(true);
    const d = openWs(p.deviceToken);
    await d.ready;
    const c = await mcpClient(p.mcpUrl);
    await c.callTool({ name: "notify_me", arguments: { text: "Build finished. All green.", emotion: "happy" } });
    const env = await d.next((m) => m.type === "msg.agent");
    expect(env.from).toBe("mcp");
    expect(env.body.$enc).toBe("x1s");
    const body = openSealed<any>(p.deviceKeys.priv, env);
    expect(body).toMatchObject({ text: "Build finished. All green.", summary: "Build finished.", segments: [{ emotion: "happy" }] });
    await c.close();
    d.ws.close();
  });

  it("notify_me can ring, and says when it couldn't", async () => {
    const p = await pairUp();
    const d = openWs(p.deviceToken);
    await d.ready;
    const c = await mcpClient(p.mcpUrl);
    expect(c.getInstructions()).toContain("notify_me");
    const ring = async () => ((await c.callTool({ name: "notify_me", arguments: { text: "Disk is full.", urgent: "The server is down" } })).content as { text: string }[])[0]!.text;
    for (let i = 0; i < 5; i++) {
      expect(JSON.parse(await ring()).urgent).toContain("asked the phone to ring");
      expect((await d.next((m) => m.type === "msg.agent")).body.urgent).toBe("The server is down");
    }
    expect(JSON.parse(await ring()).urgent).toContain("normal message");
    expect((await d.next((m) => m.type === "msg.agent")).body.urgent).toBeUndefined();
    await c.close();
    d.ws.close();
  });

  it("ask_me returns the answer the watch sends", async () => {
    const p = await pairUp();
    const d = openWs(p.deviceToken);
    await d.ready;
    d.ws.on("message", (raw) => {
      const m = JSON.parse(String(raw));
      if (m.type === "ask") {
        d.ws.send(JSON.stringify(makeEnvelope({ pair: p.pair, from: "watch", type: "answer", body: { questionId: m.body.questionId, choice: "Ship it" } })));
      }
    });
    const c = await mcpClient(p.mcpUrl);
    const r = parse(await c.callTool({ name: "ask_me", arguments: { question: "Deploy now?", options: ["Ship it", "Wait"] } }));
    expect(r).toMatchObject({ status: "answered", choice: "Ship it" });
    expect(parse(await c.callTool({ name: "get_answer", arguments: { questionId: r.questionId } }))).toMatchObject({ status: "answered" });
    await c.close();
    d.ws.close();
  });

  it("ask_me goes pending when unanswered, and check_inbox drains watch messages", async () => {
    const p = await pairUp();
    const c = await mcpClient(p.mcpUrl);
    const r = parse(await c.callTool({ name: "ask_me", arguments: { question: "Lunch?", expires_in_s: 60 } }));
    expect(r.status).toBe("pending");
    await api(`/v0/pairs/${p.pair}/envelopes`, {
      token: p.deviceToken,
      body: makeEnvelope({ pair: p.pair, from: "watch", type: "msg.user", agent: "mcp:claude-app", body: { text: "check the logs" } }),
    });
    const inbox = parse(await c.callTool({ name: "check_inbox", arguments: {} }));
    expect(inbox.messages.map((m: any) => m.text)).toEqual(["check the logs"]);
    expect(parse(await c.callTool({ name: "check_inbox", arguments: {} })).messages).toEqual([]);
    await c.close();
  });

  it("says where an agent wrote from, and keeps replies for the agent they are for", async () => {
    const p = await pairUp();
    const d = openWs(p.deviceToken);
    await d.ready;
    const c = await mcpClient(p.mcpUrl);
    const sent = parse(await c.callTool({ name: "notify_me", arguments: { text: "Two meetings clash.", character: "claude", via: "Duet" } }));
    const env = await d.next((m) => m.type === "msg.agent");
    expect(env).toMatchObject({ agent: "mcp:claude", body: { via: "Duet" } });
    for (const [agent, text] of [["mcp:claude", "Move the first"], ["mcp:grok", "Thanks"]]) {
      await api(`/v0/pairs/${p.pair}/envelopes`, { token: p.deviceToken, body: makeEnvelope({ pair: p.pair, from: "phone", type: "msg.user", agent, body: { text, ...(agent === "mcp:claude" ? { replyTo: sent.messageId } : {}) } }) });
    }
    expect(parse(await c.callTool({ name: "check_inbox", arguments: { character: "claude" } })).messages).toMatchObject([{ text: "Move the first", replyTo: sent.messageId }]);
    expect(parse(await c.callTool({ name: "check_inbox", arguments: { character: "claude" } })).messages).toEqual([]);
    expect(parse(await c.callTool({ name: "check_inbox", arguments: {} })).messages.map((m: any) => m.text)).toEqual(["Thanks"]);
    await c.close();
    d.ws.close();
  });

  it("enforces the daily budget", async () => {
    const p = await pairUp();
    relay.store.pairs.get(p.pair)!.budget.limit = 1;
    const c = await mcpClient(p.mcpUrl);
    expect((await c.callTool({ name: "notify_me", arguments: { text: "one" } })).isError).toBeFalsy();
    expect((await c.callTool({ name: "notify_me", arguments: { text: "two" } })).isError).toBe(true);
    await c.close();
  });
});

describe("sameSecret", () => {
  it("matches only identical non-empty strings", () => {
    expect(sameSecret("abc", "abc")).toBe(true);
    expect(sameSecret("abc", "abd")).toBe(false);
    expect(sameSecret("abc", "abcd")).toBe(false);
    expect(sameSecret("", "")).toBe(false);
    expect(sameSecret(undefined, undefined)).toBe(false);
    expect(sameSecret("abc", null)).toBe(false);
  });
});

describe("pairings nobody uses", () => {
  const later = (ms: number) => Date.now() + ms + 1000;
  const gone = (s: Store, ms: number, online = false) => s.dropAbandoned(() => online, later(ms));

  it("go after a day, or 30 days after the computer was last there", () => {
    const s = new Store();
    const unused = s.createPair({ secure: false }).pair;
    const made = s.createPair({ secure: false });
    const waiting = made.pair;
    refreshCode(waiting, authInPair(waiting, made.bridgeToken)!.key);
    expect(gone(s, UNUSED_TTL_MS)).toEqual([unused.id]);
    expect(gone(s, WAITING_TTL_MS, true)).toEqual([]);
    expect(gone(s, WAITING_TTL_MS)).toEqual([]);
    expect(gone(s, 2 * WAITING_TTL_MS)).toEqual([waiting.id]);
    expect(s.pairs.size).toBe(0);
  });

  it("go 30 days after their phone left, and 90 days after anyone was there while they have one", () => {
    const s = new Store();
    const made = [s.createPair({ secure: false }), s.createPair({ secure: false })];
    for (const p of made) claimCode(p.pair, p.code);
    const [paired, left] = [made[0]!.pair, made[1]!.pair];
    removeDevice(left, left.devices[0]!);
    expect(gone(s, WAITING_TTL_MS)).toEqual([left.id]);
    expect(gone(s, IDLE_TTL_MS, true)).toEqual([]);
    expect(gone(s, IDLE_TTL_MS)).toEqual([]);
    expect(gone(s, 2 * IDLE_TTL_MS)).toEqual([paired.id]);
  });

  it("from before this rule stay until someone comes back, and get their time then", () => {
    const s = new Store();
    const made = s.createPair({ secure: false });
    const old = made.pair;
    claimCode(old, made.code);
    delete old.unclaimedUntil;
    expect(gone(s, 1000 * IDLE_TTL_MS)).toEqual([]);
    expect(keepWaiting(old)).toBe(true);
    expect(keepWaiting(old)).toBe(false); // no write for every visit
    expect(gone(s, IDLE_TTL_MS)).toEqual([old.id]);
  });

  it("keep who asked to connect only as long as it counts", () => {
    const p = newPairRecord({ secure: false }).pair;
    const now = Date.now();
    p.connect = { requests: [], list: [], asked: [{ at: now, from: 1 }], refused: [now] };
    expect(tidyConnect(p, now + 1000)).toBe(true);
    expect(p.connect.asked).toHaveLength(1);
    expect(tidyConnect(p, now + 3_600_001)).toBe(false);
    expect(p.connect).toMatchObject({ asked: [], refused: [] });
  });

  it("can't be made without end", async () => {
    const r = await startRelay({ port: 0, host: "127.0.0.1", allowInsecure: true, newPairsPerMinute: 2, log: () => {} });
    const make = () => fetch(`${r.url}/v0/pairs`, { method: "POST", body: JSON.stringify({ secure: false }) }).then((x) => x.status);
    expect([await make(), await make(), await make()]).toEqual([201, 201, 429]);
    await r.close();
  });
});
