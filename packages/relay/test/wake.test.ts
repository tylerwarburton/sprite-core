import { expect, it, vi } from "vitest";
import { nextMidnightUtc, troubleFrom } from "../src/full.js";
import { makeEnvelope, type Envelope } from "../src/envelope.js";
import { Hub, MemoryHubState, STORED_PER_MINUTE, type Conn } from "../src/hub.js";
import { createServer } from "node:http2";
import type { AddressInfo } from "node:net";
import { p256 } from "@noble/curves/nist.js";
import { http2Fetch } from "../src/http2.js";
import { ApnsPusher, FcmPusher, MemoryPusher, PushRouter } from "../src/push.js";
import type { PairRecord } from "../src/store.js";

const pause = (ms: number) => new Promise((r) => setTimeout(r, ms));

/** A pairing whose phone is connected, or only seems to be. */
function setup(connected: boolean) {
  const mail: Envelope[] = [];
  const store = {
    enqueue: (_p: string, _s: string, e: Envelope) => void mail.push(e),
    pending: () => mail,
    clear() {},
    ack: (_p: string, _s: string, ids: string[]) => void mail.splice(0, mail.length, ...mail.filter((e) => !ids.includes(e.id))),
    touch() {},
  };
  const pusher = new MemoryPusher();
  const phone: Conn[] = connected ? [{ send() {} }] : [];
  const hub = new Hub(store, pusher, () => {}, { list: (_p, side) => (side === "device" ? phone : []), closeAll() {} }, new MemoryHubState(), 40);
  const pair = { id: "p_1", secure: true, pushTokens: ["t"] } as unknown as PairRecord;
  const send = (type: string, wake?: true) => {
    const e = makeEnvelope({ pair: "p_1", from: "bridge", type, wake, body: {} });
    hub.deliver(pair, "device", e);
    return e;
  };
  return { hub, pusher, send, mail, pair };
}

it("wakes a phone that isn't connected, for messages and for anything marked wake", () => {
  const { pusher, send } = setup(false);
  send("status");
  send("approvals.state");
  expect(pusher.sent).toHaveLength(0);
  send("msg.agent");
  send("approvals.state", true);
  expect(pusher.sent).toEqual([["t"], ["t"]]);
});

it("leaves a phone alone that confirms, and wakes one whose connection died unnoticed", async () => {
  const { hub, pusher, send } = setup(true);
  hub.ack("p_1", "device", [send("msg.agent").id]);
  send("msg.agent");
  expect(pusher.sent).toHaveLength(0);
  await pause(90);
  expect(pusher.sent).toHaveLength(1);
});

it("lets several messages ring in a row, but not on and on", () => {
  const { hub } = setup(true);
  const pair = { id: "p_1" } as unknown as PairRecord;
  const min = 60_000;
  const at = [0, 0, 1, 2, 3, 4, 9, 10, 10, 11].map((m) => hub.spendUrgent(pair, m * min));
  expect(at).toEqual([true, true, true, true, true, false, false, true, true, true]);
  const other = { id: "p_2" } as unknown as PairRecord;
  const day = Array.from({ length: 31 }, (_, i) => hub.spendUrgent(other, i * 5 * min));
  expect(day).toEqual([...Array<boolean>(30).fill(true), false]);
  expect(hub.spendUrgent(other, 24 * 60 * min)).toBe(true);
});

it("stores progress only when a connected phone doesn't confirm it", async () => {
  const { hub, send, mail } = setup(true);
  const seen = send("status");
  const lost = send("msg.agent.part");
  const real = send("msg.agent");
  const marked = send("approvals.state", true);
  expect(mail.map((e) => e.id)).toEqual([real.id, marked.id]);
  // A phone that connects again in the meantime still gets everything.
  expect(hub.waiting("p_1", "device")).toHaveLength(4);
  hub.ack("p_1", "device", [seen.id, real.id, marked.id]);
  expect(mail).toHaveLength(0);
  await pause(90);
  expect(mail.map((e) => e.id)).toEqual([lost.id]);
});

it("keeps progress for a phone that isn't connected", () => {
  const { send, mail } = setup(false);
  send("status");
  expect(mail).toHaveLength(1);
});

it("stops one pairing from flooding the relay", () => {
  vi.useFakeTimers();
  try {
    const { hub, pair } = setup(true);
    const send = (type: string) => hub.accept(pair, "bridge", makeEnvelope({ pair: "p_1", from: "bridge", type, body: {} }));
    for (let i = 0; i < STORED_PER_MINUTE; i++) expect(send("msg.agent")).toBeNull();
    expect(send("msg.agent")).toMatch("too many");
    expect(send("status")).toBeNull();
    vi.advanceTimersByTime(60_000);
    expect(send("msg.agent")).toBeNull();
  } finally {
    vi.useRealTimers();
  }
});

it("tells a full relay from one that stumbled", () => {
  const now = Date.UTC(2026, 11, 26, 18, 30);
  const midnight = Date.UTC(2026, 11, 27);
  expect(nextMidnightUtc(now)).toBe(midnight);
  expect(troubleFrom(new Error("Exceeded allowed rows written in Durable Objects free tier."), now)).toMatchObject({ reason: "full", until: midnight });
  expect(troubleFrom(new Error("Exceeded the account's spending cap for Durable Objects."), now)).toEqual({ error: "the relay is full", reason: "full" });
  expect(troubleFrom(new Error("x is undefined"), now).reason).toBe("down");
});

async function googleAccount() {
  const { privateKey } = await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
  const pem = `-----BEGIN PRIVATE KEY-----\n${Buffer.from(await crypto.subtle.exportKey("pkcs8", privateKey)).toString("base64")}\n-----END PRIVATE KEY-----`;
  return JSON.stringify({ project_id: "x", client_email: "x@example.com", private_key: pem });
}

it("forgets an address of Google's only when Google says that it's gone", async () => {
  const unregistered = { error: { code: 404, status: "NOT_FOUND", details: [{ "@type": "type.googleapis.com/google.firebase.fcm.v1.FcmError", errorCode: "UNREGISTERED" }] } };
  const fake = (async (_u: unknown, init: RequestInit) => {
    const body = String(init.body);
    if (!body.startsWith("{")) return Response.json({ access_token: "a", expires_in: 3600 });
    const token = JSON.parse(body).message.token as string;
    if (token === "old") return Response.json(unregistered, { status: 404 });
    if (token === "lost") return Response.json({ error: { code: 404, status: "NOT_FOUND" } }, { status: 404 });
    return token === "busy" ? new Response("no", { status: 503 }) : Response.json({});
  }) as unknown as typeof fetch;
  const warn = vi.spyOn(console, "warn").mockImplementation(() => {});
  expect(await new FcmPusher(await googleAccount(), fake).send(["good", "old", "lost", "busy"])).toEqual(["old"]);
  warn.mockRestore();
});

it("sends Google the same word for everyone", async () => {
  const bodies: string[] = [];
  const fake = (async (_u: unknown, init: RequestInit) => {
    bodies.push(String(init.body));
    return Response.json({ access_token: "a", expires_in: 3600 });
  }) as unknown as typeof fetch;
  await new FcmPusher(await googleAccount(), fake).send(["t"]);
  expect(JSON.parse(bodies[1]!)).toEqual({ message: { token: "t", data: { wake: "1" }, android: { priority: "high", ttl: "86400s" } } });
});

async function appleKey() {
  const { privateKey, publicKey } = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const pem = `-----BEGIN PRIVATE KEY-----\n${Buffer.from(await crypto.subtle.exportKey("pkcs8", privateKey)).toString("base64")}\n-----END PRIVATE KEY-----\n`;
  return { pem, pub: new Uint8Array(await crypto.subtle.exportKey("raw", publicKey)) };
}

it("wakes an iPhone over HTTP/2, with the same words for everyone, and forgets addresses that are gone", async () => {
  const { pem, pub } = await appleKey();
  const got: { path: string; headers: Record<string, unknown>; body: string }[] = [];
  const apple = createServer((req, res) => {
    let body = "";
    req.on("data", (d) => (body += d));
    req.on("end", () => {
      got.push({ path: req.url, headers: req.headers, body });
      const reason = { "/3/device/aa": "", "/3/device/bb": "Unregistered", "/3/device/cc": "BadDeviceToken" }[req.url] ?? "InternalServerError";
      res.writeHead(reason === "" ? 200 : reason === "Unregistered" ? 410 : reason === "BadDeviceToken" ? 400 : 500);
      res.end(reason && JSON.stringify({ reason }));
    });
  });
  await new Promise<void>((r) => apple.listen(0, "127.0.0.1", r));
  const warn = vi.spyOn(console, "warn").mockImplementation(() => {});
  try {
    const host = `http://127.0.0.1:${(apple.address() as AddressInfo).port}`;
    const make = () => new ApnsPusher(pem, "KEY", "TEAM", "app.id", http2Fetch, host);
    expect((await make().send(["apns:aa", "apns:bb", "apns:cc", "apns:dd", "apns:../x"])).sort()).toEqual(["apns:../x", "apns:bb", "apns:cc"]);
    await make().send(["apns:aa"]);
    expect(got).toHaveLength(5);
    expect(new Set(got.map((g) => g.body)).size).toBe(1);
    expect(JSON.parse(got[0]!.body)).toEqual({ aps: { alert: { title: "OpenComs", body: "You have a new message." }, sound: "default", "mutable-content": 1 } });
    expect(got[0]!.headers).toMatchObject({ "apns-topic": "app.id", "apns-push-type": "alert", "apns-priority": "10" });
    // Another object of the hosted relay makes the very same token.
    expect(new Set(got.map((g) => g.headers.authorization)).size).toBe(1);
    const [head, claims, sig] = String(got[0]!.headers.authorization).replace("bearer ", "").split(".") as [string, string, string];
    const read = (s: string) => JSON.parse(Buffer.from(s, "base64url").toString());
    expect(read(head)).toEqual({ alg: "ES256", kid: "KEY" });
    expect(read(claims).iss).toBe("TEAM");
    expect(Date.now() / 1000 - read(claims).iat).toBeLessThan(1801);
    expect(p256.verify(Buffer.from(sig, "base64url"), new TextEncoder().encode(`${head}.${claims}`), pub, { lowS: false })).toBe(true);
  } finally {
    warn.mockRestore();
    apple.close();
  }
});

it("sends each address to its own service, and one that fails doesn't stop the other", async () => {
  const [google, apple] = [new MemoryPusher(), new MemoryPusher()];
  await new PushRouter(google, apple).send(["t", "apns:aa"]);
  expect([google.sent, apple.sent]).toEqual([[["t"]], [["apns:aa"]]]);
  const said: string[] = [];
  const broken = { send: () => Promise.reject(new Error("no")) };
  expect(await new PushRouter(broken, { send: async (t) => t }, (m) => said.push(m)).send(["t", "apns:aa"])).toEqual(["apns:aa"]);
  expect(said).toHaveLength(1);
  // Nothing goes to Google that isn't Google's, also while Apple's part isn't set up.
  await new PushRouter(google, null).send(["apns:aa"]);
  expect(google.sent).toHaveLength(1);
  expect(ApnsPusher.from({ APNS_KEY: "k", APNS_TOPIC: "app.id" })).toBeNull();
});

it("forgets an address that its service says is gone", async () => {
  const { hub, pusher, pair, send } = setup(false);
  pair.pushTokens = ["t", "apns:aa"];
  vi.spyOn(pusher, "send").mockResolvedValue(["apns:aa"] as never);
  send("msg.agent");
  await pause(5);
  expect(pair.pushTokens).toEqual(["t"]);
  expect(hub.isOnline("p_1", "device")).toBe(false);
});
