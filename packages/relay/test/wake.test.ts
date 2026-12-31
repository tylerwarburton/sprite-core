import { expect, it, vi } from "vitest";
import { nextMidnightUtc, troubleFrom } from "../src/full.js";
import { makeEnvelope, type Envelope } from "../src/envelope.js";
import { Hub, MemoryHubState, STORED_PER_MINUTE, type Conn } from "../src/hub.js";
import { FcmPusher, MemoryPusher } from "../src/push.js";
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
  const m = send("msg.agent");
  const a = send("approvals.state", true);
  // Google learns which message to fetch, and nothing about it.
  expect(pusher.sent.map((s) => s.payload)).toEqual([m, a].map((e) => ({ pair: "p_1", id: e.id })));
});

it("leaves a phone alone that confirms, and wakes one whose connection died unnoticed", async () => {
  const { hub, pusher, send } = setup(true);
  hub.ack("p_1", "device", [send("msg.agent").id]);
  const lost = send("msg.agent");
  expect(pusher.sent).toHaveLength(0);
  await pause(90);
  expect(pusher.sent.map((s) => s.payload.id)).toEqual([lost.id]);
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

it("sends Google only the pairing and the message id", async () => {
  const { privateKey } = await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
  const pem = `-----BEGIN PRIVATE KEY-----\n${Buffer.from(await crypto.subtle.exportKey("pkcs8", privateKey)).toString("base64")}\n-----END PRIVATE KEY-----`;
  const bodies: string[] = [];
  const fake = (async (_u: unknown, init: RequestInit) => {
    bodies.push(String(init.body));
    return Response.json({ access_token: "a", expires_in: 3600 });
  }) as unknown as typeof fetch;
  await new FcmPusher(JSON.stringify({ project_id: "x", client_email: "x@example.com", private_key: pem }), fake).send(["t"], { pair: "p_1", id: "m1" });
  expect(JSON.parse(bodies[1]!)).toEqual({ message: { token: "t", data: { pair: "p_1", id: "m1" }, android: { priority: "high", ttl: "86400s" } } });
});
