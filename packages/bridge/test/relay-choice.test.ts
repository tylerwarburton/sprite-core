import { createServer } from "node:http";
import type { AddressInfo } from "node:net";
import { describe, expect, it } from "vitest";
import { chooseRelay, relayReachable } from "../src/relay-choice.js";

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
