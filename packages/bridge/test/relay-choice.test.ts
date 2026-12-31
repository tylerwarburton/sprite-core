import { createServer } from "node:http";
import type { AddressInfo } from "node:net";
import { describe, expect, it } from "vitest";
import { afterMove, chooseRelay, currentAddress, FORMER_RELAY_URL, HOSTED_RELAY_URL, keepRelay, newAddress, relayReachable } from "../src/relay-choice.js";

describe("relay choice", () => {
  const hosted = "https://relay.example.workers.dev/";
  it("defaults to the hosted relay, so nothing on the computer needs opening", () => {
    expect(chooseRelay({}, undefined, hosted)).toEqual({ mode: "hosted", url: "https://relay.example.workers.dev" });
  });
  it("keeps same-Wi-Fi mode and the tunnel as explicit choices", () => {
    expect(chooseRelay({ local: true }, "https://mine.example", hosted)).toEqual({ mode: "local", tunnel: false });
    expect(chooseRelay({ tunnel: true }, undefined, hosted)).toEqual({ mode: "local", tunnel: true });
  });
  it("prefers your own relay (flag, then saved) over the hosted one", () => {
    expect(chooseRelay({ relay: "https://flag.example/" }, "https://saved.example", hosted)).toEqual({ mode: "custom", url: "https://flag.example" });
    expect(chooseRelay({}, "https://saved.example", hosted)).toEqual({ mode: "custom", url: "https://saved.example" });
  });
  it("pairs on the relay's own domain, and leaves who paired before where they are until they moved", () => {
    const now = chooseRelay({}, undefined, HOSTED_RELAY_URL);
    expect(now).toEqual({ mode: "hosted", url: "https://relay.opencoms.app" });
    expect(keepRelay(now, { relayUrl: FORMER_RELAY_URL, deviceName: "Phone" }, "")).toEqual({ mode: "hosted", url: FORMER_RELAY_URL });
  });
  it("shows agents the new name of the same relay, and never touches someone's own", () => {
    expect(currentAddress(`${FORMER_RELAY_URL}/mcp/p_1/s`)).toBe("https://relay.opencoms.app/mcp/p_1/s");
    for (const own of ["https://mine.example/mcp/p_1/s", `${FORMER_RELAY_URL}.example/mcp/p_1/s`]) expect(currentAddress(own)).toBe(own);
  });
  it("moves a pairing only once the relay knows it at the new address", async () => {
    let answer: [number, unknown] = [200, { pair: "p_1" }];
    const asked: string[] = [];
    const srv = createServer((req, res) => {
      asked.push(`${req.url} ${req.headers.authorization}`);
      res.statusCode = answer[0];
      res.end(typeof answer[1] === "string" ? answer[1] : JSON.stringify(answer[1]));
    });
    await new Promise<void>((r) => srv.listen(0, "127.0.0.1", r));
    const now = `http://127.0.0.1:${(srv.address() as AddressInfo).port}`;
    const p = { relayUrl: "https://former.example", pair: "p_1", bridgeToken: "b_p_1.x" };
    const at = { former: "https://former.example", now };
    expect(await newAddress(p, at)).toBe(now);
    expect(asked).toEqual(["/v0/pairs/p_1 Bearer b_p_1.x"]);
    for (answer of [[404, { error: "unknown pairing" }], [200, { pair: "p_2" }], [200, "<html>Sign in to this Wi-Fi</html>"]] as [number, unknown][]) expect(await newAddress(p, at)).toBeUndefined();
    asked.length = 0;
    expect(await newAddress({ ...p, relayUrl: "https://mine.example" }, at)).toBeUndefined();
    expect(asked).toEqual([]);
    srv.close();
    expect(await newAddress(p, { ...at, now: "http://127.0.0.1:1" })).toBeUndefined();
  });
  it("doesn't pair again when it was told the former address and the pairing has moved", () => {
    const told = { mode: "custom", url: FORMER_RELAY_URL } as const;
    expect(afterMove(told, { relayUrl: HOSTED_RELAY_URL })).toEqual({ mode: "hosted", url: HOSTED_RELAY_URL });
    expect(afterMove(told, undefined)).toEqual({ mode: "hosted", url: HOSTED_RELAY_URL });
    expect(afterMove(told, { relayUrl: FORMER_RELAY_URL })).toBe(told);
    const own = { mode: "custom", url: "https://mine.example" } as const;
    expect(afterMove(own, { relayUrl: HOSTED_RELAY_URL })).toBe(own);
  });
  it("falls back to same-Wi-Fi mode when no hosted relay is configured", () => {
    expect(chooseRelay({}, undefined, "")).toEqual({ mode: "local", tunnel: false });
  });
  it("checks a relay is an OpenComs relay before using it", async () => {
    const srv = createServer((req, res) => {
      res.setHeader("content-type", "application/json");
      res.end(JSON.stringify(req.url === "/good/healthz" ? { ok: true, service: "opencoms-relay" } : { ok: true, service: "something-else" }));
    });
    await new Promise<void>((r) => srv.listen(0, "127.0.0.1", r));
    const base = `http://127.0.0.1:${(srv.address() as AddressInfo).port}`;
    expect(await relayReachable(`${base}/good`)).toBe(true);
    expect(await relayReachable(`${base}/other`)).toBe(false);
    srv.close();
    expect(await relayReachable("http://127.0.0.1:1", 1000)).toBe(false);
  });
});
