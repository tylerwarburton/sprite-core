import { spawn } from "node:child_process";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { startRelay } from "@opencoms/relay";
import { afterEach, expect, it } from "vitest";
import type { Account, AccountStatus } from "../src/accounts/index.js";
import { FakeAdapter, type Adapter } from "../src/adapters/index.js";
import type { BridgeConfig } from "../src/config.js";
import { collectInfo, findProblems, type InfoOptions, showInfo } from "../src/info.js";
import { createPair } from "../src/pairing.js";

const home = process.env.OPENCOMS_HOME;
afterEach(() => {
  if (home === undefined) delete process.env.OPENCOMS_HOME;
  else process.env.OPENCOMS_HOME = home;
});

const agent = (id: string, more: Partial<Adapter> = {}): Adapter => Object.assign(new FakeAdapter(id), { kind: id, name: id.toUpperCase(), auth: "subscription" as const, takes: ["image"], ...more });
const account = (id: string, status: Partial<AccountStatus>, more: Partial<Account> = {}): Account =>
  ({ id, name: id.toUpperCase(), plans: "", planLink: true, how: "", agents: [id], status: async () => ({ linked: false, installed: true, detail: "signed in as me@example.com (Max plan)", ...status }), ...more }) as Account;
const look = (cfg: BridgeConfig, o: Partial<InfoOptions>) => {
  process.env.OPENCOMS_HOME = mkdtempSync(join(tmpdir(), "oc-"));
  return collectInfo(cfg, { version: "1.2.3", running: async () => true, accounts: [], every: [], ...o });
};

it("shows each agent with what it can do, and what the person chose", async () => {
  const f = await look(
    { models: { claude: { model: "big", effort: "low" } }, modes: { claude: "full" } },
    {
      every: [
        agent("claude", { offers: () => ["ask", "auto", "full"], localFiles: { cwd: "/" }, models: async () => [{ id: "big", name: "Big 5", efforts: ["low", "high"] }, { id: "small", name: "Small 5", isDefault: true }] }),
        agent("grok", { listTools: async () => [] }),
      ],
      accounts: [account("claude", { linked: true }), account("kimi", { installed: false })],
    },
  );
  const text = showInfo(f);
  expect(text).toContain("✓ CLAUDE (claude): ready");
  expect(text).toMatch(/model +Big 5, thinking low, 2 to choose from/);
  expect(text).toMatch(/permission +full auto \(can do: asks first, auto, full auto\)/);
  expect(text).toMatch(/understands +text, image; can send files back/);
  expect(text).toMatch(/permission +can't ask first, may not run commands, 0 connected tools allowed/);
  expect(text).toContain("· KIMI: not installed  (npx opencoms link kimi)");
  expect(text).not.toMatch(/example\.com|Max plan/);
});

it("sends a message only when asked to, with the model that really answers", async () => {
  const tried: unknown[] = [];
  const o = {
    every: [agent("claude", { models: async () => [{ id: "new", name: "New", recommended: true as const }] }), agent("grok")],
    tryAgent: async (a: Adapter, c: unknown) => (tried.push([a.id, c]), a.id === "grok" ? "401 bad token=abcdef123456" : null),
  };
  const cfg = { models: { claude: { model: "gone" } } };
  await look(cfg, o);
  expect(tried).toEqual([]);
  const f = await look(cfg, { ...o, test: true });
  expect(tried).toEqual([["claude", { model: "new" }], ["grok", {}]]);
  expect(showInfo(f)).toMatch(/✓ CLAUDE \(claude\): answered in [\d.]+ s/);
  expect(showInfo(f)).toContain("✗ GROK (grok): didn't answer");
  expect(findProblems(f)).toContain("GROK didn't answer the test: 401 bad token=[removed]");
  expect(findProblems(f)).toContain("CLAUDE: the chosen model gone isn't offered any more, so new answers.");
});

it("says what is plainly wrong", async () => {
  const f = await look(
    { accounts: { ollama: "on", kimi: "on", grok: "off" }, defaultAgent: "codex", reach: { pair: "old", agents: ["Claude Code"] } },
    {
      running: async () => false,
      newer: async () => "1.3.0",
      every: [agent("ollama", { available: async () => false, auth: "local" })],
      accounts: [
        account("ollama", { installed: false, problem: "Ollama isn't answering at http://me:pw@10.0.0.2:11434." }, { local: true, planLink: false }),
        account("kimi", { signedOut: true }),
        account("grok", {}),
      ],
    },
  );
  expect(findProblems(f)).toEqual([
    "No phone is paired. Run `npx opencoms` and scan the code.",
    "OLLAMA: Ollama isn't answering at http://10.0.0.2:11434.",
    "KIMI was linked, but isn't in use: not signed in.",
    "The default agent codex isn't linked.",
    "Your other chats here still have the address of an earlier pairing. Run `npx opencoms reach on`.",
    "Version 1.3.0 is out. Update from the phone, or restart OpenComs.",
  ]);
  expect(showInfo(f)).toContain("· GROK: turned off here");
});

it("without internet it only doesn't know about newer versions", async () => {
  const f = await look({}, { every: [agent("claude")], newer: () => Promise.reject(new Error("offline")) });
  expect(f.newer).toBeUndefined();
  expect(f.agents).toHaveLength(1);
});

it("the command shows pairing and relay, and none of their secrets", async () => {
  const relay = await startRelay({ port: 0, host: "127.0.0.1", log: () => {} });
  try {
    const dir = mkdtempSync(join(tmpdir(), "oc-"));
    const p = await createPair(relay.url, { secure: true, bridgePub: "A".repeat(43) });
    const pairing = { relayUrl: relay.url, pair: p.pair, bridgeToken: p.bridgeToken, secure: true, mcpUrl: p.mcpUrl, deviceName: "Test phone", verified: true };
    const info = async () => {
      writeFileSync(join(dir, "config.json"), JSON.stringify({ keys: { priv: "PRIVATEKEY", pub: "PUBLICKEY" }, acts: [], pairing, agents: { hermes: { apiKey: "hermes-secret" } } }));
      const child = spawn(process.execPath, ["--import", "tsx", fileURLToPath(new URL("../src/cli.ts", import.meta.url)), "info"], {
        cwd: fileURLToPath(new URL("..", import.meta.url)), env: { ...process.env, OPENCOMS_HOME: dir, OPENCOMS_NO_UPDATE: "1" }, stdio: ["ignore", "pipe", "inherit"],
      });
      let out = "";
      child.stdout.on("data", (d) => (out += d));
      expect(await new Promise((r) => child.on("close", r))).toBe(0);
      return out;
    };
    const out = await info();
    expect(out).toMatch(/Phone +Test phone, encrypted, may change settings here/);
    expect(out).toMatch(/Relay +same Wi-Fi, reachable, knows this pairing/);
    expect(out).toContain("! OpenComs isn't running");
    for (const secret of [p.pair, p.bridgeToken, "/mcp/", "PRIVATEKEY", "PUBLICKEY", "hermes-secret"]) expect(out).not.toContain(secret);
    relay.store.deletePair(p.pair);
    expect(await info()).toContain("! The relay no longer knows this pairing.");
  } finally {
    await relay.close();
  }
}, 60_000);
