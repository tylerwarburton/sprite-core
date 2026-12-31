import { describe, expect, it } from "vitest";
import { Hub, INBOX_TTL_MS } from "../src/hub.js";
import { makeEnvelope } from "../src/envelope.js";
import { MemoryPusher } from "../src/push.js";
import { Gate, network } from "../src/gate.js";
import { parseReport, REPORTS_PER_HOUR } from "../src/reports.js";
import { authInPair, Store } from "../src/store.js";

describe("reports", () => {
  it("cuts long fields and refuses what isn't a report", () => {
    const r = parseReport({ reason: "wrong", text: "x".repeat(9000), note: 5, agent: " grok " }, 7)!;
    expect(r).toMatchObject({ ts: 7, agent: "grok", reason: "wrong", note: undefined });
    expect(r.text).toHaveLength(4000);
    for (const bad of [null, "x", {}, { reason: "wrong" }, { reason: "wrong", text: "  " }, { reason: "x", text: "y" }]) expect(parseReport(bad)).toBeNull();
  });

  it("limits one address, not the others, and only for an hour", () => {
    const gate = new Gate(REPORTS_PER_HOUR, 3_600_000);
    for (let i = 0; i < REPORTS_PER_HOUR; i++) expect(gate.allow("a", 0)).toBe(true);
    expect(gate.allow("a", 1)).toBe(false);
    expect(gate.allow("b", 1)).toBe(true);
    expect(gate.allow("a", 3_600_000)).toBe(true);
  });

  it("counts everything behind one IPv6 connection as one address", () => {
    for (const ip of ["2001:db8:1:2::1", "2001:db8:1:2:a:b:c:d", "2001:0db8:0001:0002::"]) expect(network(ip)).toBe("2001:db8:1:2");
    expect(network("2001:db8::5")).toBe("2001:db8:0:0");
    for (const ip of ["192.0.2.1", "::ffff:192.0.2.1", ""]) expect(network(ip)).toBe(ip);
  });
});

it("a message no connector fetches is dropped after a week", () => {
  const store = new Store();
  const hub = new Hub(store, new MemoryPusher(), () => {});
  const { pair, bridgeToken } = store.createPair({ secure: false });
  expect(hub.accept(pair, "device", makeEnvelope({ pair: pair.id, from: "phone", type: "msg.user", agent: "mcp", body: { text: "hi" } }))).toBeNull();
  expect(hub.sweep(pair.id)).toBe(true);
  expect(hub.sweep(pair.id, Date.now() + INBOX_TTL_MS + 1)).toBe(false);
  expect(hub.drainMcpInbox(pair.id, authInPair(pair, bridgeToken)!.key)).toEqual([]);
});
