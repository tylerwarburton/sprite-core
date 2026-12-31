import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ACCOUNTS, type Account, type AccountStatus } from "../src/accounts/index.js";
import { codexSignedIn } from "../src/accounts/renew.js";
import { parseSetupDo, SetupHost, type RunStep, type SetupHostOptions, type SetupState } from "../src/setup.js";
import { alertText, saysSignedOut, SignIns, SURE_MS } from "../src/sign-ins.js";
import { fakeCli } from "./fake-cli.js";

const DAY = 24 * 60 * 60_000;
const START = Date.parse("2026-12-29T12:00:00Z");
const good = (endsAt?: number): AccountStatus => ({ linked: true, installed: true, detail: "signed in", ...(endsAt ? { endsAt } : {}) });
const out: AccountStatus = { linked: false, installed: true, signedOut: true, detail: "" };

beforeEach(() => void vi.useFakeTimers({ now: START, toFake: ["Date"] }));
afterEach(() => void vi.useRealTimers());
const later = (ms: number) => vi.setSystemTime(Date.now() + ms);

function computer(o: Partial<SetupHostOptions> = {}) {
  const world: Record<string, AccountStatus> = Object.fromEntries(ACCOUNTS.map((a) => [a.id, { linked: false, installed: false, detail: "" }]));
  world.claude = good();
  const said: string[] = [];
  const ran: string[] = [];
  const choices: Record<string, "on" | "off"> = {};
  const file = join(mkdtempSync(join(tmpdir(), "sign-ins-")), "sign-ins.json");
  const make = () =>
    new SetupHost({
      allowed: () => true,
      choices: () => choices,
      choose: (v, c) => void (choices[v] = c),
      refresh: async () => {},
      test: async () => null,
      accounts: ACCOUNTS.map((a): Account => ({ ...a, ready: undefined, status: async () => world[a.id]! })),
      installed: async () => true,
      findTools: async () => {},
      noDesktop: () => false,
      runStep: async (s) => (ran.push(s.display), { code: 0, output: "" }),
      computer: "home-server",
      signIns: new SignIns(file),
      agentOf: (v) => ({ claude: "claude-code", chatgpt: "codex" })[v as string],
      tell: async (text, agent) => said.push(`${agent}: ${text}`),
      ...o,
    });
  let h = make();
  const of = (s: SetupState, id: string) => s.vendors.find((v) => v.id === id);
  let n = 0;
  return {
    world, said, ran, choices, of,
    get h() { return h; },
    restart: () => void (h.stop(), (h = make())),
    check: () => h.checkSignIns(),
    see: async (id: string) => of(await h.state(), id),
    link: async (body: object) => {
      await h.do(`id${n++}`, { session: h.session, action: "link", ...body });
      await vi.waitFor(() => expect(h.busy).toBe(false));
      return h.state();
    },
  };
}

describe("a sign-in that ends", () => {
  it("is looked at every 6 hours, and soon again when the phone couldn't hear of it", async () => {
    vi.useFakeTimers({ now: START, toFake: ["Date", "setTimeout", "clearTimeout", "setInterval", "clearInterval"] });
    let online = true;
    const t = computer({ online: () => online });
    t.world.claude = good(START + 20 * DAY);
    await t.check();
    later(14 * DAY);
    const look = vi.spyOn(t.h, "checkSignIns");
    t.h.watchSignIns();
    online = false;
    await vi.advanceTimersByTimeAsync(2 * 60_000);
    expect(look).toHaveBeenCalledTimes(1);
    online = true;
    await vi.advanceTimersByTimeAsync(10 * 60_000);
    expect(look).toHaveBeenCalledTimes(2);
    await look.mock.results[1]!.value;
    expect(t.said).toHaveLength(1);
    look.mockClear().mockResolvedValue();
    t.h.stop();
    t.h.watchSignIns();
    await vi.advanceTimersByTimeAsync(24 * 60 * 60_000);
    expect(look).toHaveBeenCalledTimes(5); // the first after two minutes
    t.h.stop();
  });

  it("is announced once a week ahead and once on the last day, also over restarts", async () => {
    const t = computer();
    const endsAt = START + 20 * DAY;
    t.world.claude = good(endsAt);
    await t.check();
    expect(t.said).toEqual([]);
    expect(await t.see("claude")).toMatchObject({ state: "linked", signIn: { state: "ok", endsAt } });
    later(14 * DAY);
    await t.check();
    expect(t.said).toEqual(["claude-code: Claude's sign-in on home-server ends around January 18. Sign in again before then and nothing stops. Open OpenComs on your phone and tap Sign in."]);
    expect(await t.see("claude")).toMatchObject({ state: "linked", signIn: { state: "ending", endsAt } });
    t.restart();
    await t.check();
    later(2 * DAY);
    await t.check();
    expect(t.said).toHaveLength(1);
    later(3.5 * DAY);
    await t.check();
    await t.check();
    expect(t.said).toHaveLength(2);
    expect(t.said[1]).toContain("can end any moment now");
    // Signed in again: quiet, and the next end is announced anew.
    t.world.claude = good(Date.now() + 30 * DAY);
    await t.check();
    expect(await t.see("claude")).toMatchObject({ signIn: { state: "ok" } });
    later(25 * DAY);
    await t.check();
    expect(t.said).toHaveLength(3);
  });

  it("is announced once when it's over, but only after a second look", async () => {
    const t = computer();
    await t.check();
    t.world.claude = out;
    await t.check();
    expect(t.said).toEqual([]);
    later(SURE_MS);
    await t.check();
    await t.check();
    t.restart();
    await t.check();
    expect(t.said).toEqual(["claude-code: Claude is signed out on home-server and can't answer until you sign in again. Open OpenComs on your phone and tap Sign in."]);
    expect(await t.see("claude")).toMatchObject({ state: "off", signIn: { state: "ended" } });
  });

  it("a moment without an answer isn't the end, and neither is one never used or unlinked", async () => {
    const t = computer();
    t.world.grok = out; // installed, never linked
    await t.check();
    t.world.claude = out;
    await t.check();
    t.world.claude = good();
    later(SURE_MS);
    await t.check();
    t.choices.claude = "off";
    t.world.claude = out;
    await t.check();
    later(DAY);
    await t.check();
    expect(t.said).toEqual([]);
    expect((await t.see("grok"))?.signIn).toBeUndefined();
    expect((await t.see("claude"))?.signIn).toBeUndefined();
  });

  it("isn't looked for without a connection, or for a phone that may not set up this computer", async () => {
    const online = vi.fn(() => false);
    const t = computer({ online });
    const seen = vi.spyOn(t.h, "state");
    await t.check();
    expect((t.h as any).vendors).toEqual([]);
    expect(seen).not.toHaveBeenCalled();
  });

  it("what couldn't be told is told at the next look", async () => {
    let works = false;
    const said: string[] = [];
    const t = computer({ tell: async (x) => { if (!works) throw new Error("no connection"); said.push(x); } });
    t.world.claude = good(START + 5 * DAY);
    await expect(t.check()).rejects.toThrow("no connection");
    works = true;
    await t.check();
    await t.check();
    expect(said).toHaveLength(1);
  });
});

describe("a sign-in the vendor refuses while its tool still believes in it", () => {
  it("shows as signed out after a failed message, without a second notice, and an answer heals it", async () => {
    const t = computer();
    await t.see("claude");
    t.h.failed("claude", "claude-code", "You've hit your usage limit");
    expect(await t.see("claude")).toMatchObject({ state: "linked" });
    t.h.failed("claude", "claude-code", "claude failed (exit 1): OAuth token has expired. Please run /login");
    await vi.waitFor(async () => expect(await t.see("claude")).toMatchObject({ state: "off", signIn: { state: "ended" } }));
    later(DAY);
    await t.check();
    expect(t.said).toEqual([]); // the failed message said so
    t.h.answered("claude");
    await vi.waitFor(async () => expect(await t.see("claude")).toMatchObject({ state: "linked", signIn: { state: "ok" } }));
  });

  it("a newer sign-in made on the computer itself counts", async () => {
    const t = computer();
    t.world.claude = good(START + 9 * DAY);
    await t.check();
    t.h.failed("claude", "claude-code", "not logged in");
    await vi.waitFor(async () => expect((await t.see("claude"))?.state).toBe("off"));
    t.world.claude = good(START + 30 * DAY);
    await t.check();
    expect(await t.see("claude")).toMatchObject({ state: "linked", signIn: { state: "ok" } });
  });

  it("Codex is asked once a day, and a refusal is told", async () => {
    let answer: boolean | undefined = true;
    const renew = vi.fn(async (v: string) => (v === "chatgpt" ? answer : undefined));
    const t = computer({ renew });
    t.world.chatgpt = { linked: true, detail: "Codex: Logged in using ChatGPT" };
    await t.h.state();
    await t.check();
    await t.check();
    expect(renew.mock.calls.filter(([v]) => v === "chatgpt")).toHaveLength(1);
    answer = undefined; // no telling
    later(DAY + 1);
    await t.check();
    expect((await t.see("chatgpt"))?.state).toBe("linked");
    answer = false;
    later(DAY + 1);
    await t.check();
    later(SURE_MS);
    await t.check();
    expect(t.said).toEqual([expect.stringMatching(/^codex: ChatGPT is signed out on home-server/)]);
  });
});

describe("signing in again from the phone", () => {
  it("does it while the old one still works, which stays if it doesn't finish", async () => {
    let code = 1;
    const ran: string[] = [];
    const t = computer({ runStep: async (s) => (ran.push(s.display), code === 0 && (t.world.claude = good(START + 30 * DAY)), { code, output: "" }) });
    t.world.claude = good(START + 2 * DAY);
    t.choices.claude = "on";
    await t.check();
    let s = await t.link({ vendor: "claude", again: true });
    expect(s.job).toMatchObject({ step: "failed" });
    expect(t.choices.claude).toBe("on");
    expect(t.of(s, "claude")).toMatchObject({ state: "linked", signIn: { state: "ending" } });
    code = 0;
    s = await t.link({ vendor: "claude", again: true });
    expect(ran).toEqual(["claude auth login", "claude auth login"]);
    expect(s.job).toMatchObject({ step: "done" });
    expect(t.of(s, "claude")).toMatchObject({ state: "linked", signIn: { state: "ok" } });
  });

  it("without again, one that works isn't signed in anew, and one that was refused is", async () => {
    const t = computer();
    await t.link({ vendor: "claude" });
    expect(t.ran).toEqual([]);
    t.h.failed("claude", "claude-code", "Invalid bearer token");
    const s = await t.link({ vendor: "claude" });
    expect(t.ran).toEqual(["claude auth login"]);
    expect(t.of(s, "claude")).toMatchObject({ state: "linked", signIn: { state: "ok" } });
  });

  it("Codex gives a code for the phone, and says what to switch on when it can't", async () => {
    let output = "Follow these steps:\n1. Open this link\n   https://auth.openai.com/codex/device\n2. Enter this one-time code\n   ABCD-12345\n";
    const seen: SetupState[] = [];
    const runStep: RunStep = async (s, o) => (t.ran.push(s.display), o.onOutput(output), { code: output.includes("ABCD") ? 0 : 1, output });
    const t = computer({ runStep });
    t.world.chatgpt = { linked: true, detail: "Codex: Logged in" };
    await t.h.state();
    t.h.onChange = (s) => void seen.push(s);
    await t.link({ vendor: "chatgpt", again: true });
    expect(t.ran).toEqual(["codex login --device-auth"]);
    expect(seen.map((s) => s.job)).toContainEqual({ vendor: "chatgpt", step: "sign_in", url: "https://auth.openai.com/codex/device", code: "ABCD-12345" });
    output = "device code login is not enabled";
    expect((await t.link({ vendor: "chatgpt", again: true })).job).toMatchObject({ step: "failed", note: expect.stringContaining("security settings") });
  });

  it("says what to run when the computer has no desktop, instead of waiting for nobody", async () => {
    const t = computer({ noDesktop: () => true });
    const s = await t.link({ vendor: "claude", again: true });
    expect(t.ran).toEqual([]);
    expect(s.job).toMatchObject({ step: "failed", note: "home-server has no desktop to sign in on. Run this there: claude auth login" });
  });

  it("again goes only with link, and never with switch", () => {
    const ok = { session: "s", action: "link", vendor: "claude" };
    expect(parseSetupDo({ ...ok, again: true })).toBeTruthy();
    for (const bad of [{ ...ok, again: false }, { ...ok, again: true, switch: true }, { ...ok, action: "unlink", again: true }, { session: "s", action: "look", again: true }]) expect(parseSetupDo(bad)).toBeNull();
  });
});

describe("asking Codex about its sign-in", () => {
  // Codex' own answers, seen with 0.180.0 against a stand-in for OpenAI.
  const answers = {
    good: { result: { account: { type: "chatgpt" }, requiresOpenaiAuth: true } },
    ranOut: { result: { account: null, requiresOpenaiAuth: true } },
    refused: { error: { code: -32603, message: "Your access token could not be refreshed because your refresh token was already used. Please log out and sign in again." } },
    trouble: { error: { code: -32603, message: "workspace routing discovery failed" } },
  };
  it.each([["good", true], ["ranOut", false], ["refused", false], ["trouble", undefined]] as const)("%s, and never has it swap the sign-in", async (which, holds) => {
    const dir = mkdtempSync(join(tmpdir(), "codex-"));
    writeFileSync(join(dir, "answer.json"), JSON.stringify(answers[which]));
    const bin = fakeCli(dir, "codex", `#!/usr/bin/env node
const fs = require("node:fs");
require("node:readline").createInterface({ input: process.stdin }).on("line", (l) => {
  fs.appendFileSync(__dirname + "/log.jsonl", l + "\\n");
  const m = JSON.parse(l);
  if (m.id === undefined) return;
  const a = m.method === "account/read" ? JSON.parse(fs.readFileSync(__dirname + "/answer.json", "utf8")) : { result: {} };
  process.stdout.write(JSON.stringify({ id: m.id, ...a }) + "\\n");
});`);
    expect(await codexSignedIn(bin)).toBe(holds);
    const asked = readFileSync(join(dir, "log.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l)).filter((m) => m.method.startsWith("account/"));
    expect(asked.map((m) => [m.method, m.params])).toEqual([["account/read", { refreshToken: false }]]);
  });
});

it("knows the vendors' words for signed out, and what isn't that", () => {
  for (const yes of ["claude failed: this login reached its time limit and cannot be renewed", "Login expired · Please run /login", "Not logged in", "ChatGPT returned 401: {}", "ChatGPT link expired (invalid_grant). Link ChatGPT again in the phone app.", "refresh token was revoked", "No authentication information found."]) expect(saysSignedOut(yes), yes).toBe(true);
  for (const no of ["You've hit your usage limit", "fetch failed", "ChatGPT returned 500", "ChatGPT is having trouble right now (error 503). Try again in a minute.", "claude took longer than 401 seconds", "permission denied", "Authentication required: Your current subscription does not have access to Kimi Code right now. Upgrade your plan", "401: your plan doesn't include Codex", "Unauthorized: this requires an active subscription"]) expect(saysSignedOut(no), no).toBe(false);
  expect(alertText({ vendor: "claude", kind: "ended" }, "Claude", "pc")).not.toMatch(/https?:/);
});
