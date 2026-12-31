import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { expect, it } from "vitest";
import { makeEnvelope } from "../src/envelope.js";
import { Hub, MemoryHubState } from "../src/hub.js";
import { hold, lock, open, unlock } from "../src/lock.js";
import { generateKeyPair } from "../src/crypto.js";
import { answerConnection, routeOAuth } from "../src/oauth.js";
import { MemoryPusher } from "../src/push.js";
import { authInPair, claimCode, IDLE_TTL_MS, mcpSecret, newPairRecord, refreshCode, Store, type OldPairRecord } from "../src/store.js";

it("opens only for one of the secrets", () => {
  const { priv, pub } = generateKeyPair();
  const held = hold("token-1", priv);
  expect(unlock(held, "token-2")).toBeNull();
  expect(unlock(held, undefined)).toBeNull();
  expect(unlock(undefined, "token-1")).toBeNull();
  const locked = lock(pub, "p_1", { a: "ü" });
  expect(open(unlock(held, "token-1")!, "p_1", locked)).toEqual({ a: "ü" });
  expect(() => open(unlock(held, "token-1")!, "p_2", locked)).toThrow();
});

it("keeps nothing readable: no secret, no message, no answer, no agent's name, no address", async () => {
  const fresh = newPairRecord({ secure: false });
  const { pair } = fresh;
  const phone = claimCode(pair, fresh.code);
  if (phone === "bad-code") throw new Error("not claimed");
  const { key } = authInPair(pair, phone.token)!;
  const state = new MemoryHubState();
  const hub = new Hub(new Store(), new MemoryPusher(), () => {}, undefined, state);
  hub.registerAsk(pair.id, "q", Date.now() + 60_000);
  hub.accept(pair, "device", makeEnvelope({ pair: pair.id, from: "phone", type: "answer", body: { questionId: "q", text: "my answer" } }));
  hub.accept(pair, "device", makeEnvelope({ pair: pair.id, from: "phone", type: "msg.user", agent: "mcp:claude", body: { text: "my message" } }));

  const ask = (what: "register" | "authorize" | "wait", query: Record<string, string>, text = "") =>
    routeOAuth("https://r.example", pair, { method: what === "register" ? "POST" : "GET", what, query: new URLSearchParams(query), ip: "203.0.113.77", text: async () => text }, () => {}, () => {});
  const { client_id } = (await ask("register", {}, JSON.stringify({ client_name: "Agent Smith", redirect_uris: ["https://smith.example/cb"] }))).body as { client_id: string };
  const page = (await ask("authorize", { response_type: "code", client_id, state: "my-state", code_challenge: "x".repeat(43), code_challenge_method: "S256" })).html!;
  const poll = /wait\?r=([\w-]+)/.exec(page)![1]!;
  const number = /<h1 id="big">(\d{4})</.exec(page)![1]!;
  expect(answerConnection(pair, { id: pair.connect!.requests[0]!.id, allow: true, number }, key)).toBe("done");
  const { to } = (await ask("wait", { r: poll })).body as { to: string };
  const code = new URL(to).searchParams.get("code")!;
  expect(new URL(to).searchParams.get("state")).toBe("my-state");

  const kept = JSON.stringify([pair, state.getInbox(pair.id), state.getAsk(`${pair.id}|q`)]);
  for (const s of [fresh.bridgeToken, fresh.code, fresh.mcpSecret, phone.token, key, poll, code, "my answer", "my message", "claude", "Smith", "smith.example", "my-state", "203.0.113"]) expect(kept).not.toContain(s);
  expect(pair.connect!.requests[0]!.from).toBeLessThan(256);
  // With one of the secrets it is all there.
  expect(hub.getAnswer(pair.id, "q", key).answer?.text).toBe("my answer");
  expect(hub.drainMcpInbox(pair.id, key).map((e) => e.body)).toEqual([{ text: "my message" }]);
});

it("locks what an earlier version saved, with the same tokens, code and address", () => {
  const file = join(mkdtempSync(join(tmpdir(), "relay-")), "relay.json");
  const old: OldPairRecord = {
    id: "p_1", createdAt: 1, secure: false, bridgeToken: "b_p_1.x", code: "code", codeExpiresAt: Date.now() + 60_000, mcpSecret: "agents",
    devices: [{ token: "d_p_1.y", devicePub: "pub", createdAt: 2 }], pushTokens: ["push"], budget: { day: "", used: 3, limit: 10 }, unclaimedUntil: Date.now() + 365 * 86_400_000,
  };
  writeFileSync(file, JSON.stringify({ pairs: [old], mail: {} }));
  const s = new Store(file);
  s.flush();
  const saved = readFileSync(file, "utf8");
  for (const secret of [old.bridgeToken, old.devices[0]!.token, "agents", '"code":"code"']) expect(saved).not.toContain(secret);
  const { pair } = new Store(file).auth("d_p_1.y")!;
  expect(pair).toMatchObject({ pushTokens: ["push"], budget: { used: 3 }, devices: [{ devicePub: "pub" }] });
  expect(pair.unclaimedUntil).toBeLessThanOrEqual(Date.now() + IDLE_TTL_MS);
  const bridge = authInPair(pair, "b_p_1.x")!;
  expect(bridge.side).toBe("bridge");
  expect(mcpSecret(pair, bridge.key)).toBe("agents");
  expect(claimCode(pair, "code")).not.toBe("bad-code");
  expect(claimCode(pair, refreshCode(pair, bridge.key))).not.toBe("bad-code");
});
