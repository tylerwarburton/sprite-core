import { COPILOT_BLOCKED } from "../src/adapters/cli-agents.js";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { once } from "node:events";
import { mkdirSync, mkdtempSync, readFileSync, readdirSync } from "node:fs";
import { createServer, type AddressInfo, type Socket } from "node:net";
import { tmpdir } from "node:os";
import { delimiter, join } from "node:path";
import { fileURLToPath } from "node:url";
import Ajv2020 from "ajv/dist/2020.js";
import { encryptBody, generateKeyPair, makeEnvelope, sealBody, startRelay, type AgentsListResultBody, type Envelope, type Relay } from "@opencoms/relay";
import { Bridge, BodyCrypto, createPair, DeviceClient, FakeAdapter, newCode, pairProof, parsePairingUrl, SetupHost } from "../src/index.js";
import { deriveKey } from "@opencoms/relay";
import { ACCOUNTS, accountById, kimiRegion, type Account, type AccountStatus } from "../src/accounts/index.js";
import { LOCAL_AGENTS } from "../src/accounts/local.js";
import { linkedAdapters } from "../src/adapters/index.js";
import { addInstallDirs, findDeviceCode, parseSetupDo, pathFromRegistry, runStep, withDirs, type RunStep, SETUP_VENDORS, type SetupHostOptions, type SetupState } from "../src/setup.js";

const protocol = (p: string) => fileURLToPath(new URL(`../../protocol/${p}`, import.meta.url));
const validate = new (Ajv2020 as unknown as typeof Ajv2020.default)({ strict: false }).compile(JSON.parse(readFileSync(protocol("schema/envelope.schema.json"), "utf8")));
const fixture = (dir: string, f: string) => JSON.parse(readFileSync(protocol(`fixtures/${dir}/${f}`), "utf8")) as Envelope<any>;

let relay: Relay;
const cleanups: (() => void)[] = [];
beforeEach(async () => {
  relay = await startRelay({ port: 0, host: "127.0.0.1", allowInsecure: true, log: () => {} });
});
afterEach(async () => {
  cleanups.splice(0).forEach((f) => f());
  await relay.close();
});

it("the phone can set up exactly the AIs whose plan can be linked and the local agents, as the protocol says", async () => {
  expect(ACCOUNTS.filter((a) => a.planLink || a.local).map((a) => a.id)).toEqual([...SETUP_VENDORS]);
  expect((await import(protocol("src/types.ts"))).SETUP_VENDORS).toEqual([...SETUP_VENDORS]);
});

it("finds an AI by its company's name too", () => {
  expect(["anthropic", "openai", "xai", "github", "google", "nobody"].map((n) => accountById(n)?.id)).toEqual(["claude", "chatgpt", "grok", "copilot", "gemini", undefined]);
});

/** A computer with nothing linked; `world` says what its CLIs would report. */
function host(o: Partial<SetupHostOptions> = {}) {
  const world: Record<string, AccountStatus> = {
    claude: { linked: false, installed: true, signedOut: true, detail: "" },
    chatgpt: { linked: false, detail: "" },
    grok: { linked: false, installed: false, detail: "" },
    copilot: { linked: false, installed: true, detail: "" },
    microsoft365: { linked: false, installed: true, signedOut: true, detail: "" },
    ...Object.fromEntries(LOCAL_AGENTS.map((id) => [id, { linked: false, installed: false, detail: "" }])),
  };
  const ran: string[] = [];
  const choices: Record<string, "on" | "off"> = {};
  const refresh = vi.fn(async () => {});
  const h = new SetupHost({
    allowed: () => true,
    choices: () => choices,
    choose: (v, c) => void (choices[v] = c),
    refresh,
    test: async (v) => (world[v]!.linked ? null : "not signed in"),
    accounts: ACCOUNTS.map((a): Account => ({ ...a, status: async () => world[a.id] ?? a.status() })),
    installed: async (bin) => world[bin]?.installed !== false,
    findTools: async () => {},
    noDesktop: () => false,
    runStep: async (s) => {
      ran.push([s.cmd, ...s.args].join(" "));
      const v = ["grok", "copilot", "claude"].find((x) => s.cmd === x || s.display.includes(x) || s.display.includes("x.ai"))!;
      if (/login/.test(s.args.join(" "))) world[v] = { linked: true, installed: true, detail: "signed in" };
      else world.grok = { linked: false, installed: true, signedOut: true, detail: "" };
      return { code: 0, output: "" };
    },
    computer: "desktop",
    ...o,
  });
  const steps: string[] = [];
  h.onChange = (s) => void (s.job && steps.push(s.job.step));
  const ended = () => vi.waitFor(() => expect(["done", "failed", "cancelled", "confirm_install"]).toContain(steps.at(-1)));
  let n = 0;
  const go = (body: object, id = `id${n++}`) => h.do(id, { session: h.session, ...body });
  return { h, world, ran, choices, refresh, steps, ended, go };
}

it("signs in to Microsoft on the computer, and leaves Microsoft out where it can't", async () => {
  expect((await host().h.state()).vendors.map((v) => v.id)).not.toContain("microsoft365");
  expect((await host().h.state()).vendors.map((v) => v.id)).not.toContain("copilot-studio");
  vi.stubEnv("OPENCOMS_MICROSOFT_CLIENT_ID", "app-1");
  cleanups.push(() => vi.unstubAllEnvs());
  const microsoftUnlink = vi.fn();
  const signIn = async () => void (t.world.microsoft365 = { linked: false, installed: true, signedIn: true, unchecked: true, detail: "signed in" });
  const t = host({ microsoft: { microsoft365: { signIn, unlink: microsoftUnlink } }, test: async () => null });
  await t.go({ action: "link", vendor: "microsoft365" });
  await t.ended();
  expect(t.steps).toEqual(expect.arrayContaining(["sign_in", "testing", "done"]));
  expect(t.choices).toEqual({ microsoft365: "on" });
  expect((await t.h.state()).vendors.find((v) => v.id === "microsoft365")?.state).toBe("linked");
  await t.go({ action: "unlink", vendor: "microsoft365" });
  expect(microsoftUnlink).toHaveBeenCalledTimes(1);
  expect(t.choices).toEqual({ microsoft365: "off" });
});

describe("agents that come and go on the computer", () => {
  const signedIn: AccountStatus = { linked: true, installed: true, detail: "signed in" };
  const signedOut: AccountStatus = { linked: false, installed: true, signedOut: true, detail: "" };
  const states = (s: SetupState) => Object.fromEntries(s.vendors.map((v) => [v.id, v.state]));

  /** A computer whose agents in use are found the way the bridge does it. */
  async function computer(more: Partial<SetupHostOptions> = {}) {
    let using: string[] = [];
    const refresh = vi.fn(async () => void (using = Object.keys(t.world).filter((v) => t.world[v]!.linked)));
    const t = host({ refresh, using: () => using, ...more });
    const seen: SetupState[] = [];
    t.h.onChange = (s) => void seen.push(s);
    await t.h.state();
    const look = async () => {
      seen.length = 0;
      const first = await t.go({ action: "look" });
      await vi.waitFor(() => expect(seen.at(-1)).not.toHaveProperty("looking"));
      return { first, last: seen.at(-1)! };
    };
    return { ...t, refresh, look, using: () => using, seen };
  }

  it("finds one that was installed later, and says when it's done", async () => {
    const found = vi.fn(async () => void (t.world.grok = { linked: false, installed: true, unchecked: true, signedIn: true, detail: "" }));
    const t = await computer({ findTools: found });
    expect(found).not.toHaveBeenCalled();
    const { first, last } = await t.look();
    expect(first.looking).toBe(true);
    expect([states(first).grok, states(last).grok]).toEqual(["not_installed", "unknown"]);
    expect(t.refresh).not.toHaveBeenCalled(); // only a test message can tell, so the person adds it
    for (const s of [first, last]) expect(validate(makeEnvelope({ pair: "p_dev", from: "bridge", type: "setup.state", body: s })), JSON.stringify(validate.errors)).toBe(true);
  });

  it("uses one that was signed in there, and stops when it's signed out", async () => {
    const t = await computer();
    t.world.claude = signedIn;
    expect(states((await t.look()).last).claude).toBe("linked");
    expect(t.using()).toEqual(["claude"]);
    t.world.claude = signedOut;
    expect(states((await t.look()).last).claude).toBe("off");
    expect(t.using()).toEqual([]);
    expect(t.refresh).toHaveBeenCalledTimes(2);
  });

  it("notices without being asked, when the phone only wants to know the state", async () => {
    const t = await computer();
    t.world.claude = signedIn;
    await t.h.state();
    await vi.waitFor(() => expect(t.seen.at(-1)).toBeDefined());
    expect([states(t.seen.at(-1)!).claude, t.using()]).toEqual(["linked", ["claude"]]);
  });

  it("asks twice before it says that one is gone", async () => {
    const answers = [signedIn, signedOut, signedIn];
    const status = vi.fn(async () => answers.shift() ?? signedOut);
    const t = await computer({ accounts: ACCOUNTS.map((a) => ({ ...a, status: a.id === "claude" ? status : async () => ({ linked: false, installed: false, detail: "" }) })) });
    expect(states((await t.look()).last).claude).toBe("linked");
    expect(states((await t.look()).last).claude).toBe("off");
  });

  it("doesn't try forever, and keeps a local agent that only isn't running", async () => {
    const refresh = vi.fn(async () => {});
    const t = await computer({ refresh, using: () => ["openclaw"] });
    t.world.claude = signedIn; // but its agent never starts
    await t.look();
    for (let i = 0; i < 2; i++) {
      await t.h.state();
      await new Promise((r) => setTimeout(r, 5));
    }
    expect(refresh).toHaveBeenCalledTimes(1);
    t.world.claude = signedOut;
    await t.look();
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it("does nothing for a phone that may not", async () => {
    const t = host({ allowed: () => false });
    expect((await t.go({ action: "look" })).looking).toBeUndefined();
  });
});

describe("what a phone may ask for", () => {

  it("reports usage only for linked AIs whose tool says it, in the agreed format", async () => {
    const usage = { at: 1, limits: [{ name: "5-hour limit", state: "near" as const, usedPercent: 81.5, resetsAt: 2 }] };
    const { h, world } = host({ usage: async (v) => (v === "chatgpt" ? undefined : usage) });
    world.claude = { linked: true, installed: true, detail: "signed in" };
    world.chatgpt = { linked: true, detail: "signed in" };
    const s = await h.state();
    expect(s.vendors.filter((v) => v.usage).map((v) => [v.id, v.usage])).toEqual([["claude", usage]]);
    expect(validate(makeEnvelope({ pair: "p_dev", from: "bridge", type: "setup.state", body: s })), JSON.stringify(validate.errors)).toBe(true);
  });

  it("can ask for an update, but not say which", async () => {
    const now = vi.fn();
    const { h, go } = host({ updater: { state: () => ({ state: "waiting", version: "0.1.3" }), now } });
    const s = await go({ action: "update" }, "same");
    expect(s.update).toEqual({ state: "waiting", version: "0.1.3" });
    expect(validate(makeEnvelope({ pair: "p_dev", from: "bridge", type: "setup.state", body: s })), JSON.stringify(validate.errors)).toBe(true);
    await go({ action: "update" }, "same");
    await h.do("other", { session: "s_old", action: "update" });
    await go({ action: "update", version: "9.9.9" });
    expect(now).toHaveBeenCalledTimes(1);
    const { h: unproven } = host({ allowed: () => false, updater: { state: () => ({ state: "current" }), now } });
    expect((await unproven.do("x", { session: unproven.session, action: "update" })).update).toBeUndefined();
    expect(now).toHaveBeenCalledTimes(1);
  });

  it("can turn starting with the computer on and off, and hears why it didn't work", async () => {
    let on = false;
    const set = vi.fn(async (v: boolean) => {
      if (v && set.mock.calls.length > 2) throw new Error("Windows didn't allow it.");
      on = v;
    });
    const startup = { isOn: async () => on, set };
    const { h, go } = host({ startup });
    expect((await h.state()).startup).toEqual({ on: false });
    expect((await go({ action: "startup", on: true }, "same")).startup).toEqual({ on: true });
    await go({ action: "startup", on: false }, "same");
    await go({ action: "startup" });
    await go({ action: "startup", on: "yes" });
    await go({ action: "startup", on: false, vendor: "claude" });
    expect(set).toHaveBeenCalledTimes(1);
    expect((await go({ action: "startup", on: false })).startup).toEqual({ on: false });
    const s = await go({ action: "startup", on: true });
    expect(s.startup).toEqual({ on: false, note: "Windows didn't allow it." });
    expect(validate(makeEnvelope({ pair: "p_dev", from: "bridge", type: "setup.state", body: s })), JSON.stringify(validate.errors)).toBe(true);

    expect((await host().h.state()).startup).toBeUndefined();
    const { h: unproven } = host({ allowed: () => false, startup });
    expect((await unproven.do("x", { session: unproven.session, action: "startup", on: true })).startup).toBeUndefined();
    expect(set).toHaveBeenCalledTimes(3);
  });

  it("can keep a plugged-in computer awake, and hears why it didn't work", async () => {
    let on = false;
    const set = vi.fn(async (v: boolean) => {
      if (v && set.mock.calls.length > 2) throw new Error("This computer didn't allow it.");
      on = v;
    });
    const awake = { isOn: () => on, set };
    const { h, go } = host({ awake });
    expect((await h.state()).awake).toEqual({ on: false });
    expect((await go({ action: "awake", on: true }, "same")).awake).toEqual({ on: true });
    await go({ action: "awake", on: false }, "same");
    await go({ action: "awake" });
    await go({ action: "awake", on: "yes" });
    await go({ action: "awake", on: false, vendor: "claude" });
    expect(set).toHaveBeenCalledTimes(1);
    expect((await go({ action: "awake", on: false })).awake).toEqual({ on: false });
    const s = await go({ action: "awake", on: true });
    expect(s.awake).toEqual({ on: false, note: "This computer didn't allow it." });
    expect(validate(makeEnvelope({ pair: "p_dev", from: "bridge", type: "setup.state", body: s })), JSON.stringify(validate.errors)).toBe(true);

    expect((await host().go({ action: "awake", on: true })).awake).toBeUndefined();
    const { h: unproven } = host({ allowed: () => false, awake });
    expect((await unproven.do("x", { session: unproven.session, action: "awake", on: true })).awake).toBeUndefined();
    expect(set).toHaveBeenCalledTimes(3);
  });

  it("offers no other chats while it can't connect them", async () => {
    const { h } = host();
    for (const ask of [{ action: "reach", on: true }, { action: "page", vendor: "chatgpt" }] as const) {
      const s = await h.do("x", { session: h.session, ...ask });
      expect(s).not.toHaveProperty("reach");
      expect(s).not.toHaveProperty("job");
    }
  });

  it("connects the other chats here and opens a vendor's page, behind the answer", async () => {
    let agents: string[] | undefined;
    const reach = {
      agents: () => agents,
      tools: async () => [{ vendor: "claude" as const, name: "Claude Code" }, { vendor: "hermes" as const, name: "Hermes Agent" }],
      set: vi.fn(async (on: boolean, only?: string) => {
        agents = on ? [only ? "Hermes Agent" : "Claude Code"] : undefined;
        return on && !only ? "Grok Build: couldn't connect" : undefined;
      }),
      page: vi.fn(async (): Promise<string | undefined> => { throw new Error("the relay answered 503"); }),
    };
    const { h, go } = host({ reach });
    const next = () => new Promise<SetupState>((r) => (h.onChange = r));
    const tools = (claude: boolean, hermes: boolean) => [{ vendor: "claude", on: claude }, { vendor: "hermes", on: hermes }];
    expect((await h.state()).reach).toEqual({ on: false, tools: tools(false, false) });
    let news = next();
    expect((await go({ action: "reach", on: true }, "same")).reach).toEqual({ on: true, tools: tools(true, true) });
    const s = await news;
    expect(s.reach).toEqual({ on: true, agents: ["Claude Code"], tools: tools(true, false), note: "Grok Build: couldn't connect" });
    expect(validate(makeEnvelope({ pair: "p_dev", from: "bridge", type: "setup.state", body: s })), JSON.stringify(validate.errors)).toBe(true);
    news = next();
    await go({ action: "reach", on: false });
    expect((await news).reach).toEqual({ on: false, tools: tools(false, false) });
    news = next();
    await go({ action: "page", vendor: "chatgpt" });
    expect((await news).reach).toEqual({ on: false, tools: tools(false, false), note: "the relay answered 503" });
    await go({ action: "page", vendor: "ollama" });
    await go({ action: "page", vendor: "chatgpt", url: "https://evil.example" });
    await go({ action: "reach", on: true, vendor: "ollama" }); // not one of the tools
    expect(reach.set).toHaveBeenCalledTimes(2);
    expect(reach.page).toHaveBeenCalledTimes(1);
    news = next();
    expect((await go({ action: "reach", on: true, vendor: "hermes" })).reach).toMatchObject({ on: false, tools: tools(false, true) });
    expect((await news).reach).toEqual({ on: true, agents: ["Hermes Agent"], tools: tools(false, true) });
    expect(reach.set).toHaveBeenLastCalledWith(true, "hermes");

    expect((await host().h.state()).reach).toBeUndefined();
    const { h: unproven } = host({ allowed: () => false, reach });
    expect((await unproven.do("x", { session: unproven.session, action: "reach", on: true })).reach).toBeUndefined();
    expect(reach.set).toHaveBeenCalledTimes(3);
  });

  it("agrees with the protocol's fixtures", () => {
    for (const f of readdirSync(protocol("fixtures/valid")).filter((x) => x.startsWith("setup-do"))) expect(parseSetupDo(fixture("valid", f).body), f).not.toBeNull();
    for (const f of readdirSync(protocol("fixtures/invalid")).filter((x) => x.startsWith("setup-do"))) expect(parseSetupDo(fixture("invalid", f).body), f).toBeNull();
  });

  it("drops anything outside the fixed lists without running it", async () => {
    const { h, ran, refresh } = host();
    const s = h.session;
    for (const body of [
      null, [], "link",
      { session: s, action: "run", vendor: "claude" },
      { session: s, action: "link", vendor: "claude; calc" },
      { session: s, action: "link", vendor: "__proto__" },
      { session: s, action: "link", vendor: ["claude"] },
      { session: s, action: "link", vendor: "claude", args: ["--danger"] },
      { session: s, action: "link", vendor: "claude", install: "yes" },
      { session: s, action: "link" },
    ]) expect((await h.do("x", body)).job).toBeUndefined();
    expect(ran).toEqual([]);
    expect(refresh).not.toHaveBeenCalled();
  });

  it("refuses an old session and a repeated request", async () => {
    const { h, ran, go, ended } = host();
    await h.do("a", { session: "s_yesterday", action: "link", vendor: "claude" });
    expect(ran).toEqual([]);
    await go({ action: "link", vendor: "claude" }, "same");
    await ended();
    expect(ran).toHaveLength(1);
    await go({ action: "unlink", vendor: "claude" });
    const s = await go({ action: "link", vendor: "claude" }, "same");
    expect(s.job).toBeUndefined();
    expect(ran).toHaveLength(1);
  });

  it("an unproven phone learns nothing and runs nothing", async () => {
    const { ran, go } = host({ allowed: () => false });
    const s = await go({ action: "link", vendor: "claude" });
    expect(s).toMatchObject({ control: "rescan", vendors: [] });
    expect(ran).toEqual([]);
  });
});

describe("linking", () => {
  it("says what to run where only the computer can sign in", async () => {
    const note = "OpenCode is not signed in. On the computer, run: opencode auth login";
    const { h, ran, go, ended } = host({ test: async () => note, accounts: ACCOUNTS.map((a): Account => (a.id === "opencode" ? { ...a, status: async () => ({ linked: false, installed: true, unchecked: true, detail: "" }) } : { ...a, status: async () => ({ linked: false, detail: "" }) })) });
    await go({ action: "link", vendor: "opencode" });
    await ended();
    expect((await h.state()).job).toEqual({ vendor: "opencode", step: "failed", note });
    expect(ran).toEqual([]);
  });

  it("shows why a plan is refused instead of asking to sign in again, and offers another account", async () => {
    const note = "Kimi Code failed: Your current subscription does not have access to Kimi Code right now. Upgrade your plan";
    const { h, world, ran, go, ended } = host({ test: async () => note });
    world.kimi = { linked: false, installed: true, unchecked: true, detail: "" };
    const kimi = async () => (await h.state()).vendors.find((v) => v.id === "kimi");
    await h.state();
    expect((await kimi())?.canSwitch).toBeUndefined();
    await go({ action: "link", vendor: "kimi" });
    await ended();
    expect((await h.state()).job).toEqual({ vendor: "kimi", step: "failed", note });
    expect(ran).toEqual([]);
    expect((await kimi())?.canSwitch).toBe(true);
    await go({ action: "link", vendor: "kimi", switch: true });
    await vi.waitFor(() => expect(ran[0]).toMatch(/^kimi login/));
    await ended();
  });

  it("signs in to the Kimi that the person's account is with", async () => {
    const help = async () => "  --region <region>  Login region";
    expect(await kimiRegion({ timeZone: "UTC", locale: "en-US" }, help)).toEqual(["--region", "global"]);
    expect(await kimiRegion({ timeZone: "Asia/Shanghai", locale: "en-US" }, help)).toEqual([]);
    expect(await kimiRegion({ timeZone: "UTC", locale: "zh-Hans-CN" }, help)).toEqual([]);
    expect(await kimiRegion({ timeZone: "UTC", locale: "en-US" }, async () => "Usage: kimi login")).toEqual([]);
  });

  it("finds Kimi's sign-in page and code", () => {
    const said = "\nOpening browser for Kimi device login: https://www.kimi.com/code/authorize_device?user_code=AB12-CD34\nIf the browser did not open, paste the URL above and enter code: AB12-CD34\n";
    expect(findDeviceCode(said, accountById("kimi")!.deviceLogin!.hosts)).toEqual({ url: "https://www.kimi.com/code/authorize_device?user_code=AB12-CD34", code: "AB12-CD34" });
  });

  it("signs in, tests, remembers the choice and refreshes the agents", async () => {
    const { h, ran, go, ended, steps, choices, refresh } = host();
    expect((await h.state()).vendors.slice(0, 4)).toEqual([{ id: "claude", state: "off" }, { id: "chatgpt", state: "off", anyPlan: true }, { id: "grok", state: "not_installed" }, { id: "copilot", state: "unknown" }]);
    await go({ action: "link", vendor: "claude" });
    await ended();
    expect(steps).toEqual(["checking", "sign_in", "testing", "done"]);
    expect(ran).toEqual(["claude auth login"]);
    expect(choices).toEqual({ claude: "on" });
    expect(refresh).toHaveBeenCalledOnce();
    expect((await h.state()).vendors[0]!.state).toBe("linked");
  });

  it("asks before installing, and shows the exact command", async () => {
    const { h, ran, go, ended, steps } = host();
    await go({ action: "link", vendor: "grok" });
    await ended();
    expect(steps.at(-1)).toBe("confirm_install");
    expect((await h.state()).job!.installs).toMatch(/^(curl|irm) .*https:\/\/x\.ai\/cli/);
    expect(ran).toEqual([]);
    await go({ action: "link", vendor: "grok", install: true });
    await vi.waitFor(() => expect(steps.at(-1)).toBe("done"));
    expect(steps.slice(2)).toEqual(["checking", "installing", "sign_in", "testing", "done"]);
    expect(ran[1]).toBe("grok login --device-auth");
  });

  it("shows a device code so the person can sign in on the phone", async () => {
    const seen: SetupState[] = [];
    const run: RunStep = async (_s, o) => {
      o.onOutput("To authenticate, visit https://github.com/login/device and enter code 12AB-5678.");
      return { code: 1, output: "" };
    };
    const { h, go } = host({ runStep: run });
    h.onChange = (s) => void seen.push(s);
    await go({ action: "link", vendor: "copilot" });
    await vi.waitFor(() => expect(seen.at(-1)!.job!.step).toBe("failed"));
    expect(seen.find((s) => s.job!.code)!.job).toEqual({ vendor: "copilot", step: "sign_in", url: "https://github.com/login/device", code: "12AB-5678" });
  });

  it("links several side by side, and cancel stops the one that is named", async () => {
    const run: RunStep = (_s, o) => new Promise((r) => o.signal.addEventListener("abort", () => r({ code: 1, output: "" })));
    const { h, go, steps, choices } = host({ runStep: run });
    const jobs = async () => Object.fromEntries((await h.state()).jobs!.map((j) => [j.vendor, j.step]));
    await go({ action: "link", vendor: "claude" });
    await vi.waitFor(() => expect(steps.at(-1)).toBe("sign_in"));
    await go({ action: "link", vendor: "claude" }); // already on it
    expect((await go({ action: "link", vendor: "grok" })).job).toEqual({ vendor: "grok", step: "checking" });
    await vi.waitFor(async () => expect(await jobs()).toEqual({ claude: "sign_in", grok: "confirm_install" }));
    await go({ action: "unlink", vendor: "copilot" });
    expect(choices).toEqual({ copilot: "off" });
    await go({ action: "cancel", vendor: "copilot" }); // nothing to stop
    expect(await jobs()).toEqual({ claude: "sign_in", grok: "confirm_install" });
    await go({ action: "cancel", vendor: "claude" });
    await vi.waitFor(async () => expect(await jobs()).toEqual({ claude: "cancelled", grok: "confirm_install" }));
    await vi.waitFor(() => expect(steps.at(-1)).toBe("cancelled"));
    // A phone that knows only one job means the one it sees.
    expect((await go({ action: "cancel" })).job).toMatchObject({ vendor: "grok", step: "confirm_install" });
    expect((await go({ action: "cancel" })).job).toBeUndefined();
    expect(h.busy).toBe(false);
    expect(h.session).toMatch(/^s_/);
  });

  it("installs one after the other", async () => {
    let now = 0;
    let most = 0;
    const missing = new Set(["claude", "copilot"]);
    const t = host({
      installed: async (bin) => !missing.has(bin),
      test: async () => null,
      runStep: async (s) => {
        most = Math.max(most, ++now);
        await new Promise((r) => setTimeout(r, 20));
        now--;
        const v = s.display.includes("copilot") ? "copilot" : "claude";
        missing.delete(v);
        t.world[v] = { linked: true, installed: true, detail: "signed in" };
        return { code: 0, output: "" };
      },
    });
    await t.go({ action: "link", vendor: "claude", install: true });
    await t.go({ action: "link", vendor: "copilot", install: true });
    await vi.waitFor(async () => expect((await t.h.state()).jobs!.map((j) => j.step)).toEqual(["done", "done"]));
    expect(most).toBe(1);
    expect(t.choices).toEqual({ claude: "on", copilot: "on" });
  });

  it("one that doesn't answer never holds up the next", async () => {
    let answer!: (problem: string) => void;
    const t = host({ test: (v) => (v === "opencode" ? new Promise((r) => (answer = r)) : Promise.resolve(null)) });
    t.world.opencode = { linked: false, installed: true, unchecked: true, detail: "" };
    await t.go({ action: "link", vendor: "opencode" });
    await vi.waitFor(() => expect(t.steps.at(-1)).toBe("testing"));
    await t.go({ action: "link", vendor: "copilot" });
    await vi.waitFor(() => expect(t.steps.at(-1)).toBe("done"));
    const s = await t.h.state();
    expect(s.jobs).toEqual([{ vendor: "opencode", step: "testing" }, { vendor: "copilot", step: "done" }]);
    expect(validate(makeEnvelope({ pair: "p_dev", from: "bridge", type: "setup.state", body: s })), JSON.stringify(validate.errors)).toBe(true);
    const note = "OpenCode can't reach its AI model x (y).";
    answer(note);
    await vi.waitFor(() => expect(t.steps.at(-1)).toBe("failed"));
    expect((await t.h.state()).job).toEqual({ vendor: "opencode", step: "failed", note });
  });

  it("unlinking ChatGPT deletes our sign-in; unlinking Claude leaves the person's own", async () => {
    const gone = vi.fn();
    const { ran, go, choices, world } = host({ chatGptUnlink: gone });
    world.claude = { linked: true, installed: true, detail: "signed in" };
    const s = await go({ action: "unlink", vendor: "claude" });
    expect(s.vendors[0]).toEqual({ id: "claude", state: "off" });
    expect(gone).not.toHaveBeenCalled();
    await go({ action: "unlink", vendor: "chatgpt" });
    expect(gone).toHaveBeenCalledOnce();
    expect(choices).toEqual({ claude: "off", chatgpt: "off" });
    expect(ran).toEqual([]);
  });
});

describe("ChatGPT with any plan, through Codex", () => {
  /** Codex as it is on this computer; `there` and `signedIn` change as it is installed and signed in to. */
  function codex(o: Partial<SetupHostOptions> = {}, now = { there: false, signedIn: false }) {
    const ran: string[] = [];
    const unlinked = vi.fn();
    const own = accountById("chatgpt")!;
    const status = async (): Promise<AccountStatus> => ({ installed: now.there, linked: now.signedIn, detail: now.signedIn ? "Logged in using ChatGPT" : "not signed in" });
    const accounts = ACCOUNTS.map((a): Account => (a.id === "chatgpt" ? { ...own, status, anyPlan: { ...own.anyPlan!, status } } : { ...a, status: async () => ({ linked: false, detail: "" }) }));
    const x = host({
      accounts,
      installed: async () => now.there,
      chatGptUnlink: unlinked,
      chatGptSignIn: async () => { throw new Error("the usual sign-in takes only Plus and Pro"); },
      test: async () => (now.signedIn ? null : "not signed in"),
      runStep: async (s, r) => {
        ran.push(s.display);
        if (s.cmd === "npm") now.there = true;
        else {
          if (s.args.includes("--device-auth")) r.onOutput("https://auth.openai.com/codex/device\nABCD-12345\n");
          now.signedIn = true;
        }
        return { code: 0, output: "" };
      },
      ...o,
    });
    return { ...x, ran, unlinked };
  }

  it("is offered for ChatGPT only", async () => {
    const s = await host().h.state();
    expect(s.vendors.filter((v) => v.anyPlan).map((v) => v.id)).toEqual(["chatgpt"]);
    expect(validate(makeEnvelope({ pair: "p_dev", from: "bridge", type: "setup.state", body: s })), JSON.stringify(validate.errors)).toBe(true);
  });

  it("asks before it installs Codex, then signs in with the browser there", async () => {
    const { go, ended, steps, ran, choices, unlinked } = codex();
    await go({ action: "link", vendor: "chatgpt", anyPlan: true });
    await vi.waitFor(() => expect(steps.at(-1)).toBe("confirm_install"));
    expect(ran).toEqual([]);
    steps.length = 0;
    await go({ action: "link", vendor: "chatgpt", anyPlan: true, install: true });
    await vi.waitFor(() => expect(steps.at(-1)).toBe("done"));
    await ended();
    expect(ran).toEqual(["npm install -g @openai/codex", "codex login"]);
    expect(steps.filter((s, i) => s !== steps[i - 1])).toEqual(["checking", "installing", "sign_in", "testing", "done"]);
    expect(choices.chatgpt).toBe("on");
    expect(unlinked).toHaveBeenCalledTimes(1);
  });

  it("shows a code on the phone when the computer has no screen", async () => {
    const seen: SetupState[] = [];
    const { h, go, ran } = codex({ noDesktop: () => true }, { there: true, signedIn: false });
    h.onChange = (s) => void seen.push(s);
    await go({ action: "link", vendor: "chatgpt", anyPlan: true });
    await vi.waitFor(() => expect(seen.at(-1)!.job!.step).toBe("done"));
    expect(ran).toEqual(["codex login --device-auth"]);
    expect(seen.find((s) => s.job!.code)!.job).toMatchObject({ url: "https://auth.openai.com/codex/device", code: "ABCD-12345" });
  });

  it("doesn't sign in again when Codex already is", async () => {
    const { go, ran, steps } = codex({}, { there: true, signedIn: true });
    await go({ action: "link", vendor: "chatgpt", anyPlan: true });
    await vi.waitFor(() => expect(steps.at(-1)).toBe("done"));
    expect(ran).toEqual([]);
  });

  it("keeps the usual sign-in when Codex's didn't finish", async () => {
    const { h, go, steps, unlinked } = codex({ runStep: async () => ({ code: 1, output: "" }) }, { there: true, signedIn: false });
    await go({ action: "link", vendor: "chatgpt", anyPlan: true });
    await vi.waitFor(() => expect(steps.at(-1)).toBe("failed"));
    expect((await h.state()).job).toEqual({ vendor: "chatgpt", step: "failed", note: "Codex's sign-in didn't finish." });
    expect(unlinked).not.toHaveBeenCalled();
  });

  it("refuses it for another AI, or together with switching", async () => {
    const { h, go, steps } = codex();
    await go({ action: "link", vendor: "chatgpt", anyPlan: true, again: true });
    await go({ action: "link", vendor: "chatgpt", anyPlan: true, switch: true });
    await go({ action: "unlink", vendor: "chatgpt", anyPlan: true });
    expect(steps).toEqual([]);
    await go({ action: "link", vendor: "claude", anyPlan: true });
    await vi.waitFor(() => expect(steps.at(-1)).toBe("failed"));
    expect((await h.state()).job!.vendor).toBe("claude");
  });
});

describe("sign-in codes", () => {
  it("only believes pages on the vendor's own hosts", () => {
    expect(findDeviceCode("go to https://github.com.evil.io/login/device code ABCD-1234", ["github.com"])).toBeNull();
    expect(findDeviceCode("go to http://github.com/login/device code ABCD-1234", ["github.com"])).toBeNull();
    expect(findDeviceCode("\x1b[1mhttps://accounts.x.ai/device?user_code=WXYZ-9876\x1b[0m", ["x.ai"])).toEqual({ url: "https://accounts.x.ai/device?user_code=WXYZ-9876", code: "WXYZ-9876" });
    expect(findDeviceCode("https://github.com/login/device", ["github.com"])).toBeNull();
  });

  it("takes Grok's link without a code, once it is all there", () => {
    const hosts = ["x.ai", "grok.com"];
    const link = "https://cursor.com/api/auth/login?redirect_uri=%2FloginDeepControl%3Fchallenge%3DAbC-123%26surface%3Dgrok-build&force_authkit=1";
    const out = `Open this URL in a browser to sign in:\n\n  ${link}`;
    expect(findDeviceCode(out, hosts, ["cursor.com"])).toBeNull();
    expect(findDeviceCode(`${out}\n\nWaiting for the sign-in to finish...`, hosts, ["cursor.com"])).toEqual({ url: link });
    expect(findDeviceCode(`${out}\n`, hosts)).toBeNull();
    expect(findDeviceCode("https://cursor.com.evil.io/api \n", hosts, ["cursor.com"])).toBeNull();
    // grok 1 still shows a code
    expect(findDeviceCode("https://accounts.x.ai/device?user_code=WXYZ-9876\n", hosts, ["cursor.com"])).toEqual({ url: "https://accounts.x.ai/device?user_code=WXYZ-9876", code: "WXYZ-9876" });
  });

  it("sends Grok's sign-in link to the phone", async () => {
    const seen: SetupState[] = [];
    const run: RunStep = async (_s, o) => {
      o.onOutput("Open this URL in a browser to sign in:\n\n  https://cursor.com/api/auth/login?x=1\n\nWaiting");
      return { code: 1, output: "" };
    };
    const { h, go } = host({ runStep: run, installed: async () => true });
    h.onChange = (s) => void seen.push(s);
    await go({ action: "link", vendor: "grok" });
    await vi.waitFor(() => expect(seen.at(-1)!.job!.step).toBe("failed"));
    expect(seen.find((s) => s.job!.url)!.job).toEqual({ vendor: "grok", step: "sign_in", url: "https://cursor.com/api/auth/login?x=1" });
  });

  const GROK: AccountStatus = { linked: false, installed: true, unchecked: true, signedIn: true, detail: "signed in (Free plan)", account: "me@example.com", plan: "Free" };

  it("says which account was refused, and doesn't count it as linked or log it", async () => {
    const lines: string[] = [];
    const { h, world, steps, choices, go, ended } = host({ test: async () => "Grok says: You've hit your usage limit", log: (m) => void lines.push(m) });
    world.grok = GROK;
    await go({ action: "link", vendor: "grok" });
    await ended();
    expect(steps).not.toContain("sign_in");
    expect(choices.grok).toBeUndefined();
    const s = await h.state();
    expect(s.vendors.find((v) => v.id === "grok")).toEqual({ id: "grok", state: "unknown", account: "me@example.com", plan: "Free", canSwitch: true });
    expect(validate(makeEnvelope({ pair: "p_dev", from: "bridge", type: "setup.state", body: s })), JSON.stringify(validate.errors)).toBe(true);
    expect(lines.join()).toContain("usage limit");
    expect(lines.join()).not.toContain("me@example.com");
  });

  it("signs in with another account: out first, then in, then a test", async () => {
    const order: string[] = [];
    const seen: SetupState[] = [];
    const { h, world, choices, go } = host({
      test: async () => (order.push("test"), null),
      runStep: async (s) => {
        order.push(s.display);
        if (s.args[0] === "login") world.grok = { ...GROK, account: "other@example.com", plan: "Super" };
        return { code: 0, output: "" };
      },
    });
    world.grok = GROK;
    choices.grok = "on";
    h.onChange = (s) => void seen.push(s);
    await go({ action: "link", vendor: "grok", switch: true });
    await vi.waitFor(() => expect(seen.at(-1)!.job!.step).toBe("done"));
    expect(order).toEqual(["grok logout", "grok login --device-auth", "test"]);
    // the new account shows while the test runs
    expect(seen.find((s) => s.job!.step === "testing")!.vendors.find((v) => v.id === "grok")).toMatchObject({ account: "other@example.com", plan: "Super" });
    expect(choices.grok).toBe("on");
  });

  it("the old account doesn't stay linked when switching is given up", async () => {
    const { h, world, choices, go, ended } = host({ runStep: async (s) => ({ code: s.args[0] === "login" ? 1 : 0, output: "" }) });
    world.grok = GROK;
    choices.grok = "on";
    await go({ action: "link", vendor: "grok", switch: true });
    await ended();
    expect(choices.grok).toBe("off");
    expect((await h.state()).job!.step).toBe("failed");
  });

  it("doesn't ask for a new sign-in when GitHub blocks the account, and the reason fits", async () => {
    const { h, world, steps, go, ended } = host({ test: async () => COPILOT_BLOCKED });
    world.copilot = { linked: false, installed: true, detail: "" };
    await go({ action: "link", vendor: "copilot" });
    await ended();
    expect(steps).not.toContain("sign_in");
    expect((await h.state()).job).toEqual({ vendor: "copilot", step: "failed", note: COPILOT_BLOCKED });
  });

  it("says when a code ran out, and trying again gives a new one", async () => {
    const seen: SetupState[] = [];
    let n = 0;
    const run: RunStep = async (_s, o) => {
      const code = `ABCD-000${++n}`;
      o.onOutput(`Enter code ${code} at https://github.com/login/device`);
      return { code: 1, output: "Login failed: Device code expired before authorization completed" };
    };
    const { h, go } = host({ runStep: run, installed: async () => true });
    h.onChange = (s) => void seen.push(s);
    for (const code of ["ABCD-0001", "ABCD-0002"]) {
      seen.length = 0;
      await go({ action: "link", vendor: "copilot" });
      await vi.waitFor(() => expect(seen.at(-1)!.job).toEqual({ vendor: "copilot", step: "failed", note: "The code ran out. Try again for a new one." }));
      expect(seen.find((s) => s.job!.code)!.job!.code).toBe(code);
    }
  });

  it("cancelling also stops what the command started", async () => {
    // The command starts a second process, which holds a connection to us for as long as it lives.
    const server = createServer().listen(0, "127.0.0.1");
    cleanups.push(() => server.close());
    await once(server, "listening");
    const inner = `require("node:net").connect(${(server.address() as AddressInfo).port}, "127.0.0.1").on("error", () => {})`;
    const outer = `require("node:child_process").spawn(process.execPath, ["-e", ${JSON.stringify(inner)}], { stdio: "ignore" }); setInterval(() => {}, 1000)`;
    const connected = once(server, "connection");
    const ctl = new AbortController();
    const p = runStep({ display: "", cmd: process.execPath, args: ["-e", outer] }, { signal: ctl.signal, timeoutMs: 60_000, onOutput: () => {} });
    const socket = (await connected)[0] as Socket;
    const gone = new Promise((r) => socket.on("error", () => {}).on("close", r).resume());
    ctl.abort();
    await p;
    await gone;
  });
});

it("linkedAdapters leaves out what the person unlinked", async () => {
  const a = new FakeAdapter("chatgpt");
  const b = new FakeAdapter("echo");
  expect(await linkedAdapters([a, b], { chatgpt: "off" })).toEqual([b]);
  expect(await linkedAdapters([a, b], {})).toEqual([a, b]);
});

it("linkedAdapters leaves out what is only installed", async () => {
  const copilot = new FakeAdapter("copilot");
  const status = vi.spyOn(accountById("copilot")!, "status");
  cleanups.push(() => status.mockRestore());
  status.mockResolvedValue({ linked: false, installed: true, signedOut: true, detail: "" });
  expect(await linkedAdapters([copilot], { copilot: "on" })).toEqual([]);
  // the tool can't say: only once it has answered a test message
  status.mockResolvedValue({ linked: false, installed: true, unchecked: true, detail: "" });
  expect(await linkedAdapters([copilot])).toEqual([]);
  expect(await linkedAdapters([copilot], { copilot: "on" })).toEqual([copilot]);
  status.mockResolvedValue({ linked: true, installed: true, detail: "" });
  expect(await linkedAdapters([copilot])).toEqual([copilot]);
});

describe("pairing proof", () => {
  async function computer(o: { log?: (m: string) => void; adapters?: FakeAdapter[]; setup?: SetupHost } = {}) {
    const keys = generateKeyPair();
    const p = await createPair(relay.url, { secure: true, bridgePub: keys.pub });
    const crypto = new BodyCrypto(true, p.pair, keys.priv);
    const agent = new FakeAdapter("fake");
    const joined: { verified: boolean }[] = [];
    const bridge = new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, bridgePub: keys.pub, claim: p.claim, adapters: o.adapters ?? [agent], proofWaitMs: 30, onDeviceJoined: (d) => void joined.push(d), ...o });
    cleanups.push(() => bridge.stop());
    await bridge.start();
    return { keys, p, crypto, bridge, agent, joined };
  }
  const phone = async (link: string) => {
    const d = await DeviceClient.claim(link, "phone");
    cleanups.push(() => d.close());
    return d;
  };
  const settle = () => new Promise((r) => setTimeout(r, 150));

  it("matches the protocol's fixture", () => {
    const e = fixture("valid", "pair-accept.json");
    const secret = Buffer.from([...Array(32).keys()]).toString("base64url");
    expect(pairProof({ secret, pair: e.pair, bridgePub: "pOCSkrZRwni5dyxWn1-puxPZBrRqtoyd-dwrRAn4ogk", devicePub: e.body.devicePub })).toBe(e.body.proof);
  });

  it("the relay never sees the QR's secret", async () => {
    const { p, joined } = await computer();
    const bodies: string[] = [];
    const orig = relay.hub.accept.bind(relay.hub);
    relay.hub.accept = (pair, side, env) => (bodies.push(JSON.stringify(env)), orig(pair, side, env));
    await phone(p.link);
    await vi.waitFor(() => expect(joined).toMatchObject([{ verified: true, deviceName: "phone" }]));
    const secret = parsePairingUrl(p.link).secret!;
    expect(bodies.join()).toContain("pair.accept");
    expect(bodies.join() + JSON.stringify([...relay.store.pairs.values()])).not.toContain(secret);
  });

  it("a key only the relay vouches for isn't trusted, and the log says what to do", async () => {
    const lines: string[] = [];
    const { p, crypto, joined } = await computer({ log: (m) => void lines.push(m) });
    const old = new URL(p.link);
    old.searchParams.delete("s"); // an older phone app, or a relay inventing a phone
    await phone(old.href);
    await vi.waitFor(() => expect(lines.join()).toMatch(/Update the OpenComs phone app/));
    expect(crypto.ready).toBe(false);
    expect(joined).toEqual([]);
  });

  it("refuses a proof made for another key, and a second use of the code", async () => {
    const { p, keys, crypto, bridge, joined } = await computer();
    const info = parsePairingUrl(p.link);
    const mine = generateKeyPair();
    const theirs = generateKeyPair();
    const proof = pairProof({ secret: info.secret!, pair: p.pair, bridgePub: keys.pub, devicePub: mine.pub });
    const accept = (devicePub: string) => bridge.handle(makeEnvelope({ pair: p.pair, from: "phone", type: "pair.accept", body: { devicePub, proof } }));
    await accept(theirs.pub);
    expect(crypto.ready).toBe(false);
    await accept(mine.pub);
    await accept(mine.pub);
    expect(joined).toHaveLength(1);
  });

  it("someone who only knows the bridge's public key can't talk to it", async () => {
    const { p, keys, agent, bridge } = await computer();
    const d = await phone(p.link);
    await d.agents();
    const forge = (type: string, body: object, enc: boolean) => {
      const env = makeEnvelope({ pair: p.pair, from: "phone", type, agent: "fake", body });
      return enc ? { ...env, body: sealBody(keys.pub, env, body) } : env;
    };
    await bridge.handle(forge("msg.user", { text: "sealed" }, true));
    await bridge.handle(forge("msg.user", { text: "plain" }, false));
    await bridge.handle({ ...forge("msg.user", { text: "plain mcp" }, false), from: "mcp" });
    expect(agent.turns).toEqual([]);
  });

  it("a phone links an AI over the encrypted relay, and only the phone can", async () => {
    const sent: Envelope[] = [];
    const next = new FakeAdapter("claude-code");
    const stays = new FakeAdapter("fake");
    const w = host({ refresh: async () => bridge.setAdapters([next, stays]) });
    const { bridge, p, keys } = await computer({ setup: w.h, adapters: [stays] });
    const send = bridge.send.bind(bridge);
    bridge.send = (async (type: string, body: unknown, extra: object) => {
      const e = await send(type, body, extra);
      sent.push(e as Envelope);
      return e;
    }) as typeof bridge.send;
    const d = await phone(p.link);
    await d.send("setup.get", {});
    const s = await d.next<SetupState>((e) => e.type === "setup.state");
    expect(s.body).toMatchObject({ control: "ok", computer: "desktop" });

    const body = { session: s.body.session, action: "link", vendor: "claude" };
    const env = makeEnvelope({ pair: p.pair, from: "watch", type: "setup.do", body });
    await d.link.send({ ...env, body: encryptBody(deriveKey(d.keys.priv, keys.pub, p.pair), env, body) });
    await settle();
    expect(w.ran).toEqual([]);

    await d.send("setup.do", body);
    await d.next<SetupState>((e) => e.type === "setup.state" && (e.body as SetupState).job?.step === "done");
    const list = await d.next<AgentsListResultBody>((e) => e.type === "agents.list.result");
    expect(list.body.agents.map((a) => a.id)).toEqual(["claude-code", "fake"]);
    expect((await d.chat("hi", "claude-code")).body.text).toContain("Got it: hi");
    for (const e of sent) expect(validate(e), `${e.type} ${JSON.stringify(validate.errors)}`).toBe(true);
  });

  it("scanning a new code replaces the phone, and relay messages go to the new one", async () => {
    const { p, keys, bridge } = await computer();
    const first = await phone(p.link);
    await first.agents();
    const code = await newCode(p, keys.pub);
    bridge.setClaim(code.claim);
    const second = await phone(code.link);
    await second.agents();
    const pair = relay.store.pairs.get(p.pair)!;
    relay.hub.deliver(pair, "device", relay.hub.mcpEnvelope(pair, "mood", { emotion: "happy" }, "mcp"));
    expect((await second.next((e) => e.type === "mood")).body).toEqual({ emotion: "happy" });
  });
});

describe("finding a tool that was installed a moment ago", () => {
  it("reads the folders a new Windows terminal would get", () => {
    const out = "\r\nHKEY_CURRENT_USER\\Environment\r\n    Path    REG_EXPAND_SZ    %USERPROFILE%\\.grok\\bin;C:\\Program Files\\nodejs\\;%NOPE%\\x\r\n\r\n";
    expect(pathFromRegistry(out, { UserProfile: "C:\\Users\\me" })).toEqual(["C:\\Users\\me\\.grok\\bin", "C:\\Program Files\\nodejs\\", "%NOPE%\\x"]);
    expect(pathFromRegistry("ERROR: The system was unable to find the specified registry key", {})).toEqual([]);
  });
  it("finds Grok again after a restart from a terminal older than its install", async () => {
    const home = mkdtempSync(join(tmpdir(), "home-"));
    mkdirSync(join(home, ".grok", "bin"), { recursive: true });
    const before = { PATH: process.env.PATH, HOME: process.env.HOME, USERPROFILE: process.env.USERPROFILE };
    cleanups.push(() => void Object.entries(before).forEach(([k, v]) => (v === undefined ? delete process.env[k] : (process.env[k] = v))));
    Object.assign(process.env, { HOME: home, USERPROFILE: home });
    await addInstallDirs();
    expect(process.env.PATH!.startsWith(before.PATH!)).toBe(true);
    expect(process.env.PATH!.split(delimiter)).toContain(join(home, ".grok", "bin"));
  });
  it("adds only what is missing, after what was there", () => {
    expect(withDirs("C:\\A;C:\\B", ["c:\\b\\", "C:\\C", "C:\\C"], ";", true)).toBe("C:\\A;C:\\B;C:\\C");
    expect(withDirs("/a:/b", ["/B"], ":", false)).toBe("/a:/b:/B");
  });
});
