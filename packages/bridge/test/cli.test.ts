import { spawn, spawnSync } from "node:child_process";
import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { expect, it } from "vitest";

const at = (p: string) => fileURLToPath(new URL(`../${p}`, import.meta.url));

it("the first line says which version is running", async () => {
  const child = spawn(process.execPath, ["--import", "tsx", at("src/cli.ts"), "--local", "--no-browser"], {
    cwd: at("."),
    env: { ...process.env, OPENCOMS_HOME: mkdtempSync(join(tmpdir(), "oc-")), OPENCOMS_NO_UPDATE: "1" },
    stdio: ["ignore", "pipe", "inherit"],
  });
  try {
    let out = "";
    await new Promise<void>((resolve, reject) => {
      child.stdout.on("data", (d) => (out += d).includes("\n") && resolve());
      child.on("exit", (code) => reject(new Error(`stopped with ${code} before saying anything`)));
    });
    const { version } = JSON.parse(readFileSync(at("package.json"), "utf8"));
    expect(out.split("\n")[0]).toMatch(new RegExp(`  OpenComs ${version.replaceAll(".", "\\.")}$`));
  } finally {
    child.removeAllListeners("exit");
    child.kill();
  }
}, 20_000);

it("shows a new code when the relay dropped a pairing that never got a phone", async () => {
  const { startRelay } = await import("@opencoms/relay");
  const relay = await startRelay({ port: 0, host: "127.0.0.1", log: () => {} });
  const home = mkdtempSync(join(tmpdir(), "oc-"));
  const saved = () => JSON.parse(readFileSync(join(home, "config.json"), "utf8")).pairing as { pair: string; deviceName?: string };
  const run = async () => {
    const child = spawn(process.execPath, ["--import", "tsx", at("src/cli.ts"), "--relay", relay.url, "--agent", "echo", "--no-browser"], {
      cwd: at("."), env: { ...process.env, OPENCOMS_HOME: home, OPENCOMS_NO_UPDATE: "1" }, stdio: ["ignore", "pipe", "inherit"],
    });
    let out = "";
    await new Promise<void>((resolve, reject) => {
      child.stdout.on("data", (d) => (out += d).includes("opencoms mcp-url") && resolve());
      child.on("exit", (code) => reject(new Error(`stopped with ${code}: ${out}`)));
    });
    child.removeAllListeners("exit");
    await new Promise((r) => (child.on("exit", r), child.kill()));
    return saved().pair;
  };
  try {
    const first = await run();
    expect(await run()).toBe(first);

    const address = (...args: string[]) => new Promise<string>((resolve) => {
      const child = spawn(process.execPath, ["--import", "tsx", at("src/cli.ts"), "mcp-url", ...args], { cwd: at("."), env: { ...process.env, OPENCOMS_HOME: home, OPENCOMS_NO_UPDATE: "1" }, stdio: ["ignore", "pipe", "inherit"] });
      let out = "";
      child.stdout.on("data", (d) => (out += d));
      child.on("close", () => resolve(out.split("\n")[0]!));
    });
    const now = () => `${relay.url}/mcp/${first}/${relay.store.pairs.get(first)!.mcpSecret}`;
    const before = now();
    expect(await address()).toBe(before);
    expect(await address("--new")).toBe(now());
    expect(now()).not.toBe(before);
    relay.store.pairs.get(first)!.mcpSecret = "replaced-from-the-phone";
    expect(await address()).toBe(now());

    relay.store.deletePair(first);
    const second = await run();
    expect(second).not.toBe(first);
    expect(relay.store.pairs.has(second)).toBe(true);
  } finally {
    await relay.close();
  }
}, 60_000);

it("started by the computer, it stays out of the way: no phone, or already running", async () => {
  const { generateKeyPair, startRelay } = await import("@opencoms/relay");
  const relay = await startRelay({ port: 0, host: "127.0.0.1", log: () => {} });
  const home = mkdtempSync(join(tmpdir(), "oc-"));
  const config = join(home, "config.json");
  const start = (...args: string[]) => {
    const child = spawn(process.execPath, ["--import", "tsx", at("src/cli.ts"), "--relay", relay.url, "--agent", "echo", "--no-browser", ...args], {
      cwd: at("."), env: { ...process.env, OPENCOMS_HOME: home, OPENCOMS_NO_UPDATE: "1" }, stdio: ["ignore", "pipe", "inherit"],
    });
    let out = "";
    child.stdout.on("data", (d) => (out += d));
    const ended = new Promise<number | null>((r) => child.on("exit", r));
    return { child, ended, says: (t: string) => expect.poll(() => out, { timeout: 20_000 }).toContain(t), out: () => out };
  };
  try {
    expect(await start("--background").ended).toBe(0);
    expect(relay.store.pairs.size).toBe(0);

    const hand = start();
    await hand.says("connected to relay");
    const c = JSON.parse(readFileSync(config, "utf8"));
    c.pairing.deviceName = "Phone";
    c.pairing.devicePub = generateKeyPair().pub;
    writeFileSync(config, JSON.stringify(c));
    expect(await start("--background").ended).toBe(0);
    expect(hand.child.exitCode).toBeNull();
    hand.child.kill();
    await hand.ended;

    const auto = start("--background");
    await auto.says("connected to relay");
    expect(auto.out()).not.toMatch(/MCP connector|opencoms:\/\//);
    expect(JSON.parse(readFileSync(config, "utf8")).pairing.pair).toBe(c.pairing.pair);
    // Run by hand, it takes over as always.
    const again = start();
    expect(await auto.ended).toBe(0);
    await again.says("connected to relay");
    again.child.kill();
    await again.ended;
  } finally {
    await relay.close();
  }
}, 60_000);

const once = (...args: string[]) =>
  spawnSync(process.execPath, ["--import", "tsx", at("src/cli.ts"), ...args], {
    cwd: at("."), env: { ...process.env, OPENCOMS_HOME: mkdtempSync(join(tmpdir(), "oc-")), OPENCOMS_NO_UPDATE: "1" }, encoding: "utf8", timeout: 15_000,
  });

it("--version says only the version, and starts nothing", () => {
  const { version } = JSON.parse(readFileSync(at("package.json"), "utf8"));
  for (const flag of ["--version", "-v"]) expect(once(flag)).toMatchObject({ status: 0, stdout: `${version}\n` });
}, 40_000);

it("an option it doesn't know gets a short answer instead of a crash", () => {
  const r = once("--nonsense");
  expect(r.status).toBe(2);
  expect(r.stderr).toBe("Unknown option '--nonsense'.\nSee npx opencoms --help\n");
}, 20_000);
