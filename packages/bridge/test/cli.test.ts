import { spawn, spawnSync } from "node:child_process";
import { once as event } from "node:events";
import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { type AddressInfo, createServer } from "node:net";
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

// Linux refuses such a port by itself. A Mac lets both have it.
it("--local sees a program that has the port only on this computer", async () => {
  const other = createServer().listen(0, "127.0.0.1");
  await event(other, "listening");
  const { port } = other.address() as AddressInfo;
  const child = spawn(process.execPath, ["--import", "tsx", at("src/cli.ts"), "--local", "--no-browser", "--port", String(port)], {
    cwd: at("."), env: { ...process.env, OPENCOMS_HOME: mkdtempSync(join(tmpdir(), "oc-")), OPENCOMS_NO_UPDATE: "1" }, stdio: ["ignore", "pipe", "pipe"],
  });
  try {
    let out = "";
    child.stdout.on("data", (d) => (out += d));
    child.stderr.on("data", (d) => (out += d));
    const [code] = await event(child, "close");
    expect(out).toContain(`Port ${port} is in use.`);
    expect(code).not.toBe(0);
  } finally {
    child.kill();
    other.close();
  }
}, 20_000);

it("shows a new code when the relay dropped a pairing that never got a phone", async () => {
  const { authInPair, mcpSecret, renewMcpSecret, startRelay } = await import("@opencoms/relay");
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
    const pair = relay.store.pairs.get(first)!;
    const token = JSON.parse(readFileSync(join(home, "config.json"), "utf8")).pairing.bridgeToken as string;
    const key = authInPair(pair, token)!.key;
    const now = () => `${relay.url}/mcp/${first}/${mcpSecret(pair, key)}`;
    const before = now();
    expect(await address()).toBe(before);
    expect(await address("--new")).toBe(now());
    expect(now()).not.toBe(before);
    renewMcpSecret(pair, key); // from the phone
    expect(await address()).toBe(now());

    relay.store.deletePair(first);
    const second = await run();
    expect(second).not.toBe(first);
    expect(relay.store.pairs.has(second)).toBe(true);
  } finally {
    await relay.close();
  }
}, 60_000);

it("a new pairing, and reset, end the former one at the relay and get a new key", async () => {
  const { startRelay } = await import("@opencoms/relay");
  const relay = await startRelay({ port: 0, host: "127.0.0.1", log: () => {} });
  const home = mkdtempSync(join(tmpdir(), "oc-"));
  const o = { cwd: at("."), env: { ...process.env, OPENCOMS_HOME: home, OPENCOMS_NO_UPDATE: "1" } };
  const saved = () => JSON.parse(readFileSync(join(home, "config.json"), "utf8")) as { keys: { priv: string; pub: string }; pairing?: { pair: string } };
  const run = async (...args: string[]) => {
    const child = spawn(process.execPath, ["--import", "tsx", at("src/cli.ts"), "--relay", relay.url, "--agent", "echo", "--no-browser", ...args], { ...o, stdio: ["ignore", "pipe", "inherit"] });
    let out = "";
    child.stdout.on("data", (d) => (out += d));
    await expect.poll(() => out, { timeout: 20_000 }).toContain("opencoms mcp-url");
    await new Promise((r) => (child.on("exit", r), child.kill()));
    return saved();
  };
  try {
    const first = await run();
    expect((await run()).keys).toEqual(first.keys);
    const second = await run("--new");
    expect([...relay.store.pairs.keys()]).toEqual([second.pairing!.pair]);
    expect(second.keys.priv).not.toBe(first.keys.priv);
    expect(relay.store.pairs.get(second.pairing!.pair)!.bridgePub).toBe(second.keys.pub);

    const child = spawn(process.execPath, ["--import", "tsx", at("src/cli.ts"), "reset"], { ...o, stdio: "ignore" });
    await event(child, "close");
    expect(relay.store.pairs.size).toBe(0);
    expect(saved().pairing).toBeUndefined();
    expect(saved().keys.priv).not.toBe(second.keys.priv);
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

it("`say` and `ask` beside a running bridge don't stop it", async () => {
  const { startRelay } = await import("@opencoms/relay");
  const relay = await startRelay({ port: 0, host: "127.0.0.1", log: () => {} });
  const env = { ...process.env, OPENCOMS_HOME: mkdtempSync(join(tmpdir(), "oc-")), OPENCOMS_NO_UPDATE: "1" };
  const cli = (...args: string[]) => spawn(process.execPath, ["--import", "tsx", at("src/cli.ts"), ...args], { cwd: at("."), env, stdio: ["ignore", "pipe", "inherit"] });
  const running = cli("--relay", relay.url, "--agent", "echo", "--no-browser");
  const { DeviceClient } = await import("../src/index.js");
  let device: InstanceType<typeof DeviceClient> | undefined;
  try {
    let out = "";
    running.stdout.on("data", (d) => (out += d));
    const until = async (f: () => unknown) => { while (!f()) await new Promise((r) => setTimeout(r, 50)); };
    await until(() => /opencoms:\/\/pair\S+/.test(out));
    device = await DeviceClient.claim(out.match(/opencoms:\/\/pair\S+/)![0], "fake phone");
    await until(() => out.includes("Paired with"));
    const said = cli("say", "hello", "--agent", "echo");
    await new Promise((r) => said.on("close", r));
    expect((await device.next((e) => e.type === "msg.agent")).body).toMatchObject({ text: "hello" });
    const ask = cli("ask", "Tea or coffee?", "--options", "Tea,Coffee", "--agent", "echo");
    let answer = "";
    ask.stdout.on("data", (d) => (answer += d));
    const closed = new Promise((r) => ask.on("close", r));
    const q = await device.next<{ questionId: string }>((e) => e.type === "ask", 15_000);
    await device.send("answer", { questionId: q.body.questionId, choice: "Tea" });
    await closed;
    expect(answer.trim()).toBe("Tea");
    expect(running.exitCode).toBeNull();
    expect((await device.agents()).map((a) => a.id)).toContain("echo");
  } finally {
    device?.close();
    running.kill();
    await relay.close();
  }
}, 60_000);
