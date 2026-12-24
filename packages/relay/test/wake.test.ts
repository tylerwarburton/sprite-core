import { expect, it } from "vitest";
import { makeEnvelope, type Envelope } from "../src/envelope.js";
import { Hub, MemoryHubState, type Conn } from "../src/hub.js";
import { MemoryPusher } from "../src/push.js";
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
  return { hub, pusher, send };
}

it("wakes a phone that isn't connected, for messages and for anything marked wake", () => {
  const { pusher, send } = setup(false);
  send("status");
  send("approvals.state");
  expect(pusher.sent).toHaveLength(0);
  send("msg.agent");
  const a = send("approvals.state", true);
  expect(pusher.sent.map((s) => s.payload.type)).toEqual(["msg.agent", "approvals.state"]);
  expect(pusher.sent[1]!.payload).toEqual({ pair: "p_1", id: a.id, type: "approvals.state", agent: undefined, summary: undefined });
});

it("leaves a phone alone that confirms, and wakes one whose connection died unnoticed", async () => {
  const { hub, pusher, send } = setup(true);
  hub.ack("p_1", "device", [send("msg.agent").id]);
  const lost = send("msg.agent");
  expect(pusher.sent).toHaveLength(0);
  await pause(90);
  expect(pusher.sent.map((s) => s.payload.id)).toEqual([lost.id]);
});

it("lets few messages ring", () => {
  const { hub } = setup(true);
  const pair = { id: "p_1" } as unknown as PairRecord;
  const min = 60_000;
  const at = [0, 5, 11, 22, 33, 24 * 60, 24 * 60 + 11].map((m) => hub.spendUrgent(pair, m * min));
  expect(at).toEqual([true, false, true, true, false, true, true]);
});
