import { createHash, createPublicKey, verify } from "node:crypto";
import type { AddressInfo } from "node:net";
import { afterEach, describe, expect, it } from "vitest";
import { createServer } from "node:http";
import { WebSocketServer, type WebSocket } from "ws";
import { OpenClawApprovals, parseApprovalsDo, type ApprovalsState } from "../src/index.js";

const cleanups: (() => void)[] = [];
afterEach(() => cleanups.splice(0).forEach((f) => f()));

async function until(f: () => boolean, ms = 3000) {
  const end = Date.now() + ms;
  while (!f()) {
    if (Date.now() > end) throw new Error("condition not met");
    await new Promise((r) => setTimeout(r, 10));
  }
}

/** Speaks as much of OpenClaw's gateway protocol as approvals need. */
async function gateway(o: { paired?: boolean } = {}) {
  const g = { paired: o.paired ?? true, approvals: new Map<string, any>(), resolved: [] as { id: string; decision: string }[], scopes: [] as string[][], evidence: new Map<string, string>(), full: new Map<string, object>(), looked: [] as (string | undefined)[], sockets: new Set<WebSocket>(), url: "" };
  const http = createServer((req, res) => {
    g.looked.push(req.headers.authorization);
    const full = g.full.get(new URL(req.url!, "http://x").searchParams.get("call") ?? "");
    res.writeHead(full ? 200 : 404).end(JSON.stringify(full ?? {}));
  });
  const wss = new WebSocketServer({ server: http });
  cleanups.push(() => (g.sockets.forEach((s) => s.terminate()), wss.close(), http.close()));
  await new Promise<void>((r) => http.listen(0, "127.0.0.1", r));
  g.url = `http://127.0.0.1:${(http.address() as AddressInfo).port}`;
  wss.on("connection", (ws) => {
    g.sockets.add(ws);
    const nonce = "n1", ts = Date.now();
    ws.send(JSON.stringify({ type: "event", event: "connect.challenge", payload: { nonce, ts } }));
    ws.on("message", (raw) => {
      const { id, method, params: p } = JSON.parse(String(raw));
      const reply = (payload: unknown) => ws.send(JSON.stringify({ type: "res", id, ok: true, payload }));
      const refuse = (error: unknown) => ws.send(JSON.stringify({ type: "res", id, ok: false, error }));
      if (method === "connect") {
        const d = p.device;
        const signed = ["v3", d.id, p.client.id, p.client.mode, p.role, p.scopes.join(","), ts, p.auth.token, nonce, p.client.platform, ""].join("|");
        const key = createPublicKey({ key: { kty: "OKP", crv: "Ed25519", x: d.publicKey }, format: "jwk" });
        const good = verify(null, Buffer.from(signed), key, Buffer.from(d.signature, "base64url")) && d.id === createHash("sha256").update(Buffer.from(d.publicKey, "base64url")).digest("hex");
        if (!good) return refuse({ message: "bad signature" });
        g.scopes.push(p.scopes);
        return g.paired ? reply({ type: "hello-ok" }) : refuse({ message: "pairing required", details: { code: "PAIRING_REQUIRED", requestId: "req-1" } });
      }
      if (method === "plugin.approval.list") return reply([...g.approvals.values()].filter((a) => a.status === "pending").map((a) => ({ id: a.id })));
      const a = g.approvals.get(p.id);
      if (!a) return refuse({ message: "unknown approval" });
      if (method === "approval.get") return reply({ approval: a, ...(g.evidence.has(a.id) ? { reviewEvidence: g.evidence.get(a.id) } : {}) });
      if (method === "approval.resolve") {
        const applied = a.status === "pending";
        if (applied) {
          a.status = p.decision === "deny" ? "denied" : "allowed";
          g.resolved.push({ id: p.id, decision: p.decision });
        }
        return reply({ applied, approval: a });
      }
      refuse({ message: `missing scope for ${method}` });
    });
  });
  const tell = (event: string, id: string) => g.sockets.forEach((s) => s.send(JSON.stringify({ type: "event", event, payload: { id, request: { toolCallId: `call-${id}` } } })));
  const ask = (id: string, extra: object = {}, ms = 60_000) => {
    g.approvals.set(id, {
      id, status: "pending", expiresAtMs: Date.now() + ms,
      presentation: { kind: "plugin", title: "Send an email", description: "To Sam", detail: "Hi Sam, the car is ready.", agentId: "ronnie", scope: { kind: "message-send", target: "email", recipientCount: 1, recipients: ["sam@example.com"] }, allowedDecisions: ["allow-once", "deny"], ...extra },
    });
    tell("plugin.approval.requested", id);
  };
  return Object.assign(g, { ask, tell });
}

function host(url: string, o: { key?: string; allowed?: boolean } = {}) {
  const h = { key: o.key, allowed: o.allowed ?? true, sent: [] as ApprovalsState[] };
  const a = new OpenClawApprovals({ url, token: "t", key: () => h.key, saveKey: (k) => (h.key = k), allowed: () => h.allowed, agent: (id) => (id === "ronnie" ? { id: "openclaw:ronnie", name: "Ronnie" } : undefined), retryMs: 30 });
  a.onChange = (s) => h.sent.push(s);
  cleanups.push(() => a.stop());
  const act = (action: string, item?: { id: string; seen: string }) => a.do({ session: a.session, action, ...(item ? { id: item.id, seen: item.seen } : {}) });
  return Object.assign(h, { a, act });
}

describe("OpenClaw approvals", () => {
  it("does nothing until the person turns it on, then asks for the approvals permission only", async () => {
    const g = await gateway();
    const h = host(g.url);
    h.a.start();
    await new Promise((r) => setTimeout(r, 60));
    expect([h.a.state().access, g.scopes.length]).toEqual(["off", 0]);
    await h.act("on");
    await until(() => h.a.state().access === "on");
    expect(g.scopes).toEqual([["operator.approvals"]]);
  });

  it("waits while OpenClaw hasn't accepted the computer, and carries on once it has", async () => {
    const g = await gateway({ paired: false });
    const h = host(g.url);
    await h.act("on");
    await until(() => h.a.state().access === "waiting");
    expect(h.a.state().request).toBe("req-1");
    g.paired = true;
    await until(() => h.a.state().access === "on");
    expect(h.a.state().request).toBeUndefined();
  });

  it("shows who it goes to and the full text, and passes on one answer once", async () => {
    const g = await gateway();
    const h = host(g.url);
    await h.act("on");
    await until(() => h.a.state().access === "on");
    g.ask("plugin:1");
    await until(() => h.a.state().items.length === 1);
    const item = h.a.state().items[0]!;
    expect(item).toMatchObject({ agent: "openclaw:ronnie", agentName: "Ronnie", title: "Send an email", to: ["sam@example.com"], toCount: 1, text: "Hi Sam, the car is ready.", canAllow: true, state: "open" });
    expect((await h.act("allow", item)).items[0]!.state).toBe("allowed");
    await h.act("deny", item);
    expect(g.resolved).toEqual([{ id: "plugin:1", decision: "allow-once" }]);
  });

  it("refuses an answer to other text, from another start, or from a phone that didn't prove itself", async () => {
    const g = await gateway();
    const h = host(g.url);
    await h.act("on");
    await until(() => h.a.state().access === "on");
    g.ask("plugin:1");
    await until(() => h.a.state().items.length === 1);
    const item = h.a.state().items[0]!;
    await h.act("allow", { ...item, seen: "other" });
    await h.a.do({ session: "a_old", action: "allow", id: item.id, seen: item.seen });
    h.allowed = false;
    expect((await h.act("allow", item)).items).toEqual([]);
    expect(g.resolved).toEqual([]);
    h.allowed = true;
    expect(h.a.state().items[0]!.state).toBe("open");
  });

  it("only offers Deny when part of the text is missing", async () => {
    const g = await gateway();
    const h = host(g.url);
    await h.act("on");
    await until(() => h.a.state().access === "on");
    g.evidence.set("plugin:long", "x".repeat(20_001));
    g.ask("plugin:long");
    g.ask("plugin:hidden", { hasReviewEvidence: true });
    await until(() => h.a.state().items.length === 2);
    for (const item of h.a.state().items) {
      expect(item.canAllow).toBe(false);
      await h.act("allow", item);
    }
    expect(g.resolved).toEqual([]);
    await h.act("deny", h.a.state().items[0]!);
    expect(g.resolved.map((r) => r.decision)).toEqual(["deny"]);
  });

  it("only offers Deny when it goes to more people than OpenClaw names", async () => {
    const g = await gateway();
    const h = host(g.url);
    await h.act("on");
    await until(() => h.a.state().access === "on");
    g.ask("plugin:1", { scope: { kind: "message-send", target: "email", recipientCount: 12, recipients: ["sam@example.com"] } });
    await until(() => h.a.state().items.length === 1);
    const item = h.a.state().items[0]!;
    expect(item).toMatchObject({ toCount: 12, canAllow: false });
    await h.act("allow", item);
    expect(g.resolved).toEqual([]);
  });

  it("gets the whole text and every name from the plugin that asked", async () => {
    const g = await gateway();
    const h = host(g.url);
    await h.act("on");
    await until(() => h.a.state().access === "on");
    const to = Array.from({ length: 7 }, (_, i) => `p${i}@example.com`);
    const extra = { detail: undefined, description: "Dear all, …", scope: { kind: "message-send", target: "email", recipientCount: 7, recipients: to.slice(0, 5) } };
    g.full.set("call-plugin:1", { title: "Send an email", summary: "Dear all, …", text: "Dear all, the whole letter.", to });
    g.full.set("call-plugin:2", { title: "Send an email", summary: "Something else", text: "Not this one.", to });
    g.ask("plugin:1", extra);
    g.ask("plugin:2", extra);
    g.ask("plugin:3", { detail: undefined, description: "Dear all, …" });
    await until(() => h.a.state().items.length === 3);
    const get = (id: string) => h.a.state().items.find((i) => i.id === id)!;
    expect(get("plugin:1")).toMatchObject({ text: "Dear all, the whole letter.", to, toCount: 7, canAllow: true });
    // About something else, or not there: only the short version is known, so it can't be allowed.
    expect(get("plugin:2")).toMatchObject({ canAllow: false, toCount: 7 });
    expect(get("plugin:2").text).toBeUndefined();
    expect(get("plugin:3").canAllow).toBe(false);
    expect(new Set(g.looked)).toEqual(new Set(["Bearer t"]));
    await h.act("allow", get("plugin:1"));
    expect(g.resolved).toEqual([{ id: "plugin:1", decision: "allow-once" }]);
  });

  it("follows an answer given elsewhere, and time running out", async () => {
    const g = await gateway();
    const h = host(g.url);
    await h.act("on");
    await until(() => h.a.state().access === "on");
    g.ask("plugin:1");
    g.ask("plugin:2", {}, 150);
    await until(() => h.a.state().items.length === 2);
    const late = h.a.state().items.find((i) => i.id === "plugin:2")!;
    g.approvals.get("plugin:1").status = "denied";
    g.tell("plugin.approval.resolved", "plugin:1");
    await until(() => h.a.state().items.every((i) => i.state !== "open"));
    expect(Object.fromEntries(h.a.state().items.map((i) => [i.id, i.state]))).toEqual({ "plugin:1": "denied", "plugin:2": "expired" });
    await h.act("allow", late);
    expect(g.resolved).toEqual([]);
  });

  it("finds open requests again after a lost connection, and forgets everything when turned off", async () => {
    const g = await gateway();
    const h = host(g.url);
    await h.act("on");
    await until(() => h.a.state().access === "on");
    g.sockets.forEach((s) => s.terminate());
    g.sockets.clear();
    g.ask("plugin:1");
    await until(() => h.a.state().items.length === 1);
    const s = await h.act("off");
    expect([s.access, s.items, h.key]).toEqual(["off", [], undefined]);
  });

  it("drops anything that isn't exactly a request", () => {
    expect(parseApprovalsDo({ session: "s", action: "allow", id: "1" })).toBeNull();
    expect(parseApprovalsDo({ session: "s", action: "on", id: "1" })).toBeNull();
    expect(parseApprovalsDo({ session: "s", action: "allow", id: "1", seen: "h", decision: "allow-always" })).toBeNull();
    expect(parseApprovalsDo({ session: "s", action: "always" })).toBeNull();
  });
});
