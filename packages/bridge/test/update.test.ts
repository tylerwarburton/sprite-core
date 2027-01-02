import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { generateKeyPair, startRelay, type Envelope } from "@opencoms/relay";
import { BodyCrypto, Bridge, createPair, DeviceClient, FakeAdapter } from "../src/index.js";
import { launch, type LaunchOptions } from "../src/update/launcher.js";
import { checkProvenance, findNewer, install, shippedRoot, signers, untar } from "../src/update/release.js";
import { Updater, type UpdaterOptions } from "../src/update/updater.js";
import { installed, isVersion, newer, newest, readKnown, updateKnown, versionDir, versionsDir } from "../src/update/versions.js";
import { keepRelay } from "../src/relay-choice.js";

let home: string;
beforeEach(() => {
  home = mkdtempSync(join(tmpdir(), "opencoms-update-"));
  process.env.OPENCOMS_HOME = home;
});
afterEach(() => {
  delete process.env.OPENCOMS_HOME;
  rmSync(home, { recursive: true, force: true });
});

// The real 0.1.1 release: its package and the signed statement npm serves for it.
const at = (f: string) => fileURLToPath(new URL(`fixtures/release-0.1.1/${f}`, import.meta.url));
const statement = JSON.parse(readFileSync(at("attestations.json"), "utf8"));
const tgz = readFileSync(at("opencoms-0.1.1.tgz"));
const integrity = "sha512-WBPRxrOzu4A/mlixibQ2TX8pv72U8E5hQe5huBS4dUf2eg6EWICvBTHihD6NXDGPwLTfcKduxV/Hl4bkNND/uQ==";
const urls = { doc: "https://registry.npmjs.org/opencoms", tarball: "https://registry.npmjs.org/opencoms/-/opencoms-0.1.1.tgz", attestations: "https://registry.npmjs.org/-/npm/v1/attestations/opencoms@0.1.1" };
const registry = (over: object = {}, files: Record<string, unknown> = {}) =>
  (async (url: string) => {
    const doc = { "dist-tags": { latest: "0.1.1" }, versions: { "0.1.1": { engines: { node: ">=22" }, dist: { tarball: urls.tarball, integrity, attestations: { url: urls.attestations } }, ...over } } };
    const all: Record<string, unknown> = { [urls.doc]: doc, [urls.attestations]: statement, [urls.tarball]: tgz, ...files };
    const body = all[url];
    return new Response(Buffer.isBuffer(body) ? new Uint8Array(body) : JSON.stringify(body));
  }) as typeof fetch;
const root = async () => shippedRoot();

describe("versions", () => {
  it("compares numbers, not text, and accepts only plain versions", () => {
    expect(newer("0.1.10", "0.1.9")).toBe(true);
    expect(newer("0.1.9", "0.1.10")).toBe(false);
    expect(newer("1.0.0", "1.0.0")).toBe(false);
    for (const v of ["1.0.0-beta", "..", "1.0", "1.0.0/..", undefined]) expect(isVersion(v), String(v)).toBe(false);
  });
});

describe("getting a release", () => {
  it("finds only newer versions that weren't withdrawn", async () => {
    expect((await findNewer("0.1.0", registry()))?.version).toBe("0.1.1");
    expect(await findNewer("0.1.1", registry())).toBeNull();
    expect(await findNewer("0.2.0", registry())).toBeNull(); // never goes back
    expect(await findNewer("0.1.0", registry({ deprecated: "broken" }))).toBeNull();
    expect((await findNewer("0.1.0", registry({ engines: { node: ">=99" } })))?.problem).toMatch(/Node.js 99/);
  });

  it("installs the real release after checking who built it", async () => {
    await install((await findNewer("0.1.0", registry()))!, { fetch: registry(), root });
    expect(installed()).toEqual(["0.1.1"]);
    expect(JSON.parse(readFileSync(join(versionDir("0.1.1"), "package.json"), "utf8")).version).toBe("0.1.1");
    expect(readdirSync(versionsDir())).toEqual(["0.1.1"]);
  });

  it("refuses a changed download, and leaves nothing behind", async () => {
    const evil = Buffer.from(tgz);
    evil[evil.length - 20]! ^= 1;
    const f = registry({}, { [urls.tarball]: evil });
    await expect(install((await findNewer("0.1.0", f))!, { fetch: f, root })).rejects.toThrow(/doesn't match its signature/);
    expect(installed()).toEqual([]);
  });

  it("refuses what our release workflow didn't build", () => {
    const r = { version: "0.1.1", integrity };
    const change = (fn: (b: any) => void) => {
      const s = structuredClone(statement);
      fn(s.attestations.find((a: any) => a.predicateType.includes("slsa")).bundle);
      return s;
    };
    checkProvenance(r, statement, shippedRoot());
    // published with a stolen token: npm's own statement only
    expect(() => checkProvenance(r, { attestations: statement.attestations.filter((a: any) => !a.predicateType.includes("slsa")) }, shippedRoot())).toThrow(/isn't signed/);
    // an old signature reused for another version, or for another package
    expect(() => checkProvenance({ ...r, version: "0.1.2" }, statement, shippedRoot())).toThrow(/certificate identity/);
    expect(() => checkProvenance({ ...r, integrity: "sha512-" + Buffer.alloc(64).toString("base64") }, statement, shippedRoot())).toThrow(/different package/);
    expect(() => checkProvenance({ ...r, integrity: "" }, statement, shippedRoot())).toThrow(/different package/);
    // an edited statement
    expect(() => checkProvenance(r, change((b) => (b.dsseEnvelope.payload = Buffer.from(Buffer.from(b.dsseEnvelope.payload, "base64").toString().replace("sprite-core", "other-repos")).toString("base64"))), shippedRoot())).toThrow();
  });

  it("accepts our workflow in this repository and in the one we move to, and nothing that looks like it", () => {
    const by = (repo: string, tag = "opencoms-v0.2.0", file = "release-bridge.yml") => signers("0.2.0").test(`https://github.com/${repo}/.github/workflows/${file}@refs/tags/${tag}`);
    expect(by("tylerwarburton/sprite-core")).toBe(true);
    expect(by("tylerwarburton/OpenComs")).toBe(true);
    for (const repo of ["someone/OpenComs", "tylerwarburton/OpenComs-x", "tylerwarburton/opencoms", "tylerwarburton/other", "x/tylerwarburton/OpenComs"]) expect(by(repo), repo).toBe(false);
    expect(by("tylerwarburton/OpenComs", "opencoms-v0.2.01")).toBe(false);
    expect(by("tylerwarburton/OpenComs", "opencoms-v0x2.0")).toBe(false);
    expect(by("tylerwarburton/OpenComs", undefined, "ci.yml")).toBe(false);
  });

  it("accepts the new repository's main branch too, but no other branch and not this repository's", () => {
    const by = (repo: string, ref: string, file = "release-bridge.yml") => signers("0.2.0").test(`https://github.com/${repo}/.github/workflows/${file}@${ref}`);
    expect(by("tylerwarburton/OpenComs", "refs/heads/main")).toBe(true);
    expect(by("tylerwarburton/sprite-core", "refs/heads/main")).toBe(false);
    expect(by("someone/OpenComs", "refs/heads/main")).toBe(false);
    for (const ref of ["refs/heads/main2", "refs/heads/x/main", "refs/heads/dev", "refs/pull/1/merge", "refs/tags/main"]) expect(by("tylerwarburton/OpenComs", ref), ref).toBe(false);
    expect(by("tylerwarburton/OpenComs", "refs/heads/main", "ci.yml")).toBe(false);
  });

  it("refuses archives that write outside their folder", () => {
    const dir = join(home, "x");
    mkdirSync(join(dir, "package"), { recursive: true });
    writeFileSync(join(dir, "evil"), "x");
    const pack = (...args: string[]) => execFileSync("tar", ["-czf", "-", ...args], { cwd: join(dir, "package") });
    writeFileSync(join(dir, "package", "a.txt"), "a");
    expect(() => untar(pack("-P", "../evil"))).toThrow(/unexpected path/);
    expect(() => untar(pack("a.txt"))).toThrow(/unexpected path/);
  });
});

/** An installed version whose cli.js is this script. */
function fake(version: string, body: string) {
  mkdirSync(join(versionDir(version), "dist"), { recursive: true });
  writeFileSync(join(versionDir(version), "package.json"), '{"type":"module"}');
  writeFileSync(join(versionDir(version), "dist", "cli.js"), SCRIPT + body);
  return join(versionDir(version), "dist", "cli.js");
}
const SCRIPT = `
import { appendFileSync, writeFileSync } from "node:fs";
import { basename, dirname } from "node:path";
const v = basename(dirname(import.meta.dirname));
const home = process.env.OPENCOMS_HOME;
const init = await new Promise((r) => { process.once("message", r); process.send({ t: "hello" }); });
appendFileSync(home + "/log", JSON.stringify({ v, args: process.argv.slice(2), ...init }) + "\\n");
const say = (m) => process.send(m);
const stay = () => setInterval(() => {}, 1000);
`;
const ran = () => readFileSync(join(home, "log"), "utf8").trim().split("\n").map((l) => JSON.parse(l) as { v: string; args: string[]; relaunched: boolean; memory?: unknown; failed?: { version: string; note: string } });

describe("launcher", () => {
  const go = (o: Partial<LaunchOptions> = {}) =>
    launch({ own: { version: "0.1.2", cli: join(versionDir("0.1.2"), "dist", "cli.js") }, args: [], longRunning: true, log: () => {}, readyMs: 1500, settleMs: 100, online: async () => true, ...o });
  const OLD_OK = `say({ t: "ready" }); setTimeout(() => process.exit(7), 300);`;

  it("switches to the version it is given, and hands over the conversations", async () => {
    fake("0.1.2", `say({ t: "ready" }); process.send({ t: "restart", version: "0.1.3", memory: { a: 1 } }, () => process.exit(0));`);
    fake("0.1.3", `say({ t: "ready" }); setTimeout(() => process.exit(0), 400);`);
    updateKnown((k) => void (k.bad["0.1.3"] = "x")); // so 0.1.2 starts first
    const start = go();
    await vi.waitFor(() => expect(ran().length).toBe(2), 5000);
    expect(await start).toBe(0);
    expect(ran()[1]).toMatchObject({ v: "0.1.3", relaunched: true, memory: { a: 1 } });
    expect(readKnown().good).toEqual(["0.1.3"]);
  });

  it.each([
    ["crashes at once", `process.exit(1);`, /didn't start/],
    ["breaks with an error", `throw new Error("boom");`, /didn't start/],
    ["never connects", `stay();`, /didn't connect/],
    ["stops right after connecting", `say({ t: "ready" }); setTimeout(() => process.exit(1), 20);`, /right after starting/],
  ])("goes back when a new version %s", async (_, body, why) => {
    fake("0.1.2", OLD_OK);
    fake("0.1.3", body);
    expect(await go()).toBe(7);
    expect(ran().map((r) => r.v)).toEqual(["0.1.3", "0.1.2"]);
    expect(ran()[1]!.failed).toMatchObject({ version: "0.1.3", note: expect.stringMatching(why) });
    // and it isn't tried again on the next start
    expect(newest("0.1.2")).toBe("0.1.2");
  });

  it("makes a new pairing only once: not again after an update, but again when the first try never connected", async () => {
    fake("0.1.2", OLD_OK);
    fake("0.1.3", `process.exit(1);`);
    await go({ args: ["--new", "--agent", "echo"] });
    expect(ran().map((r) => r.args[0])).toEqual(["--new", "--new"]);

    rmSync(join(home, "log"));
    fake("0.1.2", `say({ t: "ready" }); process.send({ t: "restart", version: "0.1.3" }, () => process.exit(0));`);
    fake("0.1.3", `say({ t: "ready" }); setTimeout(() => process.exit(0), 400);`);
    await go({ args: ["--new", "--agent", "echo"] });
    expect(ran().map((r) => r.args)).toEqual([["--new", "--agent", "echo"], ["--agent", "echo"]]);
  });

  it("keeps the pairing when a failed version damaged the settings", async () => {
    writeFileSync(join(home, "config.json"), '{"pairing":"mine"}');
    fake("0.1.2", OLD_OK);
    fake("0.1.3", `writeFileSync(home + "/config.json", "{}"); process.exit(1);`);
    await go();
    expect(readFileSync(join(home, "config.json"), "utf8")).toBe('{"pairing":"mine"}');
  });

  it("doesn't blame a new version for missing internet", async () => {
    let online = false;
    fake("0.1.2", OLD_OK);
    fake("0.1.3", `setTimeout(() => { say({ t: "ready" }); setTimeout(() => process.exit(0), 300); }, 800);`);
    setTimeout(() => (online = true), 700);
    expect(await go({ readyMs: 250, online: async () => online })).toBe(0);
    expect(ran().map((r) => r.v)).toEqual(["0.1.3"]);
  });

  it("leaves one-time commands to this process, unless a newer version is here", async () => {
    fake("0.1.2", "");
    expect(await go({ longRunning: false })).toBeNull();
    mkdirSync(join(versionDir("0.1.3"), "dist"), { recursive: true });
    writeFileSync(join(versionDir("0.1.3"), "package.json"), '{"type":"module"}');
    writeFileSync(join(versionDir("0.1.3"), "dist", "cli.js"), "process.exit(process.argv[2] === 'agents' ? 5 : 1)");
    expect(await go({ longRunning: false, args: ["agents"] })).toBe(5);
  });
});

describe("when to update", () => {
  const release = { version: "0.1.3", tarball: "", integrity: "", attestations: "" };
  function make(o: Partial<UpdaterOptions> = {}) {
    const restart = vi.fn(async () => {});
    const u = new Updater({ version: "0.1.2", busy: () => false, lastActive: () => 0, restart, find: async () => release, install: async () => {}, badNote: () => undefined, pollMs: 10, ...o });
    const seen: string[] = [];
    u.onChange = () => void seen.push(u.state().state);
    return { u, restart, seen };
  }

  it("waits for a pause in the conversation", async () => {
    let last = Date.now();
    const { u, restart, seen } = make({ lastActive: () => last });
    await u.check();
    expect(u.state()).toEqual({ state: "waiting", version: "0.1.3" });
    last = 0;
    await vi.waitFor(() => expect(restart).toHaveBeenCalledWith("0.1.3", false));
    expect(seen).toEqual(["waiting", "updating"]);
  });

  it("goes when the person asks, but never in the middle of an answer", async () => {
    let busy = true;
    const { u, restart } = make({ busy: () => busy, lastActive: () => Date.now() });
    u.now();
    await vi.waitFor(() => expect(u.state().state).toBe("waiting"));
    await new Promise((r) => setTimeout(r, 40));
    expect(restart).not.toHaveBeenCalled();
    busy = false;
    await vi.waitFor(() => expect(restart).toHaveBeenCalledTimes(1));
    u.now(); // a repeated request changes nothing
    expect(restart).toHaveBeenCalledTimes(1);
  });

  it("retries a version that failed here only when asked", async () => {
    const { u, restart } = make({ badNote: () => "it didn't connect" });
    await u.check();
    expect(u.state()).toEqual({ state: "failed", version: "0.1.3", note: "it didn't connect" });
    expect(restart).not.toHaveBeenCalled();
    u.now();
    await vi.waitFor(() => expect(restart).toHaveBeenCalledWith("0.1.3", true));
  });

  it("says nothing about being offline unless someone is waiting", async () => {
    const { u } = make({ find: async () => Promise.reject(new Error("fetch failed")) });
    await u.check();
    expect(u.state().state).toBe("current");
    u.now();
    await vi.waitFor(() => expect(u.state()).toMatchObject({ state: "failed", note: expect.stringContaining("fetch failed") }));
  });
});

describe("the bridge around an update", () => {
  it("remembers conversations, and says when a message is too new for it", async () => {
    const relay = await startRelay({ port: 0, host: "127.0.0.1", allowInsecure: true, log: () => {} });
    const keys = generateKeyPair();
    const p = await createPair(relay.url, { secure: true, bridgePub: keys.pub });
    const make = (memory?: any) => {
      const echo = Object.assign(new FakeAdapter("echo"), { sessions: new Map<string, string>() });
      return { echo, bridge: new Bridge({ relayUrl: relay.url, pair: p.pair, token: p.bridgeToken, crypto, bridgePub: keys.pub, claim: p.claim, adapters: [echo], memory }) };
    };
    const crypto = new BodyCrypto(true, p.pair, keys.priv);
    const one = make();
    await one.bridge.start();
    const phone = await DeviceClient.claim(p.link, "phone");
    await vi.waitFor(() => expect(crypto.ready).toBe(true));
    await phone.chat("hello", "echo", { thread: "t1" });
    one.echo.sessions.set("t1", "claude-session");
    const memory = JSON.parse(JSON.stringify(one.bridge.memory()));
    one.bridge.stop();

    const two = make(memory);
    await two.bridge.start();
    expect(two.echo.sessions.get("t1")).toBe("claude-session");
    await phone.send("msg.user", { text: "again" }, { agent: "echo", thread: "t1" });
    const reply = await phone.next((e: Envelope) => e.type === "msg.agent" && (e.body as any).text.includes("again"));
    expect((reply.body as any).text).toContain("Turn 2");

    await phone.send("future.thing", {});
    expect((await phone.next((e: Envelope) => e.type === "unsupported")).body).toMatchObject({ type: "future.thing" });
    // An app from when a speech key could live on the computer stops asking when it hears this.
    await phone.send("voice.get", { listen: 1 });
    expect((await phone.next((e: Envelope) => e.type === "unsupported" && (e.body as any).type === "voice.get")).body).toBeTruthy();
    two.bridge.stop();
    phone.close();
    await relay.close();
  });

  it("stays on the relay it was paired on when the default moves", () => {
    const hosted = { mode: "hosted", url: "https://new.example" } as const;
    const pairing = (relayUrl: string) => ({ relayUrl, deviceName: "phone" });
    expect(keepRelay(hosted, pairing("https://old.example"), "")).toEqual({ mode: "hosted", url: "https://old.example" });
    expect(keepRelay(hosted, pairing("https://a-b.trycloudflare.com"), "")).toEqual(hosted);
    expect(keepRelay(hosted, pairing("http://192.168.1.2:8787"), "")).toEqual(hosted);
    expect(keepRelay(hosted, undefined, "")).toEqual(hosted);
    expect(keepRelay({ mode: "custom", url: "https://mine" }, pairing("https://old.example"), "")).toEqual({ mode: "custom", url: "https://mine" });
  });
});
