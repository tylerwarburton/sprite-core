import { spawnSync } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { findStartup, makeStartup, type StartupWorld } from "../src/startup.js";
import { canUpdate } from "../src/update/worker.js";
import { installed } from "../src/update/versions.js";
import { pathToFileURL } from "node:url";

let home: string;
let settings: string;
let pkg: string;
beforeEach(() => {
  home = mkdtempSync(join(tmpdir(), "it's $me & "));
  settings = join(home, ".opencoms");
  process.env.OPENCOMS_HOME = settings;
  pkg = join(home, "npx", "node_modules", "opencoms");
  mkdirSync(join(pkg, "dist"), { recursive: true });
  writeFileSync(join(pkg, "package.json"), JSON.stringify({ version: "0.2.0", type: "module" }));
  // Says how it was started. It leaves the folder first and names the file when it is closed: Windows can't delete a folder that a program is still in.
  const ran = JSON.stringify(join(home, "ran.json"));
  writeFileSync(join(pkg, "dist", "cli.js"), `import { renameSync, writeFileSync } from "node:fs";
const how = JSON.stringify({ args: process.argv.slice(2), path: process.env.PATH, key: process.env.OPENROUTER_API_KEY, settings: process.env.OPENCOMS_HOME, cwd: process.cwd() });
process.chdir(${JSON.stringify(tmpdir())});
writeFileSync(${ran} + ".new", how);
renameSync(${ran} + ".new", ${ran});
`);
});
afterEach(() => {
  delete process.env.OPENCOMS_HOME;
  rmSync(home, { recursive: true, force: true });
});

const files = (dir = home): string[] => readdirSync(dir, { recursive: true }).map(String).sort();
const world = (o: Partial<StartupWorld> = {}): StartupWorld => ({
  platform: "linux", home, env: { PATH: process.env.PATH, OPENROUTER_API_KEY: "sk-secret" }, node: process.execPath, systemd: true, reg: async () => ({ code: 1, stdout: "" }), ...o,
});

/** A registry that answers like reg.exe. */
function registry(allow = true) {
  const values = new Map<string, string>();
  const reg = async ([act, key, , name, ...rest]: string[]) => {
    const at = `${key}\\${name}`;
    if (act === "add" && !allow) return { code: 1, stdout: "" };
    if (act === "add") return values.set(at, rest[3]!), { code: 0, stdout: "" };
    if (act === "delete") return { code: values.delete(at) ? 0 : 1, stdout: "" };
    const v = values.get(at);
    return v === undefined ? { code: 1, stdout: "" } : { code: 0, stdout: `\r\n${key}\r\n    ${name}    ${/^0\d0/.test(v) ? "REG_BINARY" : "REG_SZ"}    ${v}\r\n\r\n` };
  };
  return { values, reg };
}

describe("starting with the computer", () => {
  it.each(["linux", "darwin", "win32"] as const)("%s: off at first, on when asked, and off leaves nothing behind", async (platform) => {
    const { values, reg } = registry();
    const before = files();
    const s = makeStartup(pkg, world({ platform, reg }));
    expect(await s.isOn()).toBe(false);
    await s.turnOn([]);
    await s.turnOn([]); // twice is fine
    expect(await s.isOn()).toBe(true);
    expect(values.size).toBe(platform === "win32" ? 1 : 0);
    await s.turnOff(false);
    expect(await s.isOn()).toBe(false);
    expect(values.size).toBe(0);
    // Two folders every Mac or OpenComs has may stay, empty.
    expect(files().filter((f) => !before.includes(f) && ![".opencoms", "Library", join("Library", "LaunchAgents"), ".config"].includes(f))).toEqual([]);
    await s.turnOff(false);
  });

  it.skipIf(process.platform === "win32")("Mac and Linux: starts the copy with the same folders to search, and saves no keys", async () => {
    await makeStartup(pkg, world({ node: join(home, "node-that-is-gone") })).turnOn(["--agent", "it's; $(touch oops)"]);
    rmSync(join(home, "npx"), { recursive: true }); // npx emptied its cache
    const script = join(settings, "start", "opencoms");
    expect(readFileSync(script, "utf8")).not.toContain("sk-secret");
    const r = spawnSync(script, { env: { PATH: "/usr/bin:/bin" }, encoding: "utf8" });
    expect(r).toMatchObject({ status: 0, stderr: "" });
    expect(JSON.parse(readFileSync(join(home, "ran.json"), "utf8"))).toMatchObject({ args: ["--background", "--agent", "it's; $(touch oops)"], path: process.env.PATH });
    expect(files()).not.toContain("oops");
  });

  it.skipIf(process.platform === "win32")("Mac: two settings folders start side by side, and one can be turned off alone", async () => {
    const mac = (dir?: string) => {
      process.env.OPENCOMS_HOME = dir ?? settings;
      return makeStartup(pkg, world({ platform: "darwin", env: { PATH: process.env.PATH, OPENCOMS_HOME: dir } }));
    };
    const second = join(home, ".opencoms-two");
    await mac().turnOn([]);
    await mac(second).turnOn([]);
    const agents = join(home, "Library", "LaunchAgents");
    const plists = readdirSync(agents).sort();
    expect(plists).toEqual([expect.stringMatching(/^opencoms-[0-9a-f]{8}\.plist$/), "opencoms.plist"]);
    for (const p of plists) expect(readFileSync(join(agents, p), "utf8")).toContain(`<key>Label</key><string>${p.replace(".plist", "")}</string>`);
    const r = spawnSync(join(second, "start", "opencoms"), { env: { PATH: "/usr/bin:/bin" }, encoding: "utf8" });
    expect(r).toMatchObject({ status: 0, stderr: "" });
    expect(JSON.parse(readFileSync(join(home, "ran.json"), "utf8"))).toMatchObject({ settings: second });
    await mac(second).turnOff(false);
    expect(readdirSync(agents)).toEqual(["opencoms.plist"]);
    expect(await mac().isOn()).toBe(true);
    // The usual folder by its full name is still the usual one.
    expect(await mac(settings).isOn()).toBe(true);
  });

  it("Windows: the script starts OpenComs by itself and ends", async () => {
    const { reg, values } = registry();
    await makeStartup(pkg, world({ platform: "win32", reg })).turnOn(["--agent", "a b"]);
    const script = join(settings, "start", "opencoms.mjs");
    expect([...values.values()]).toEqual([`"${process.execPath}" "${script}"`]);
    expect(spawnSync(process.execPath, [script]).status).toBe(0);
    await expect.poll(() => existsSync(join(home, "ran.json")) && readFileSync(join(home, "ran.json"), "utf8"), { timeout: 10_000 }).toContain('"--background","--agent","a b"');
  });

  it("Windows: knows when it was switched off in Task Manager, and turns that back on", async () => {
    const { reg, values } = registry();
    const s = makeStartup(pkg, world({ platform: "win32", reg }));
    await s.turnOn([]);
    const approved = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\Run\\OpenComs";
    values.set(approved, "020000000000000000000000");
    expect(await s.isOn()).toBe(true);
    values.set(approved, "030000008A2F1C3D4E5F0000");
    expect(await s.isOn()).toBe(false);
    await s.turnOn([]);
    expect(await s.isOn()).toBe(true);
  });

  it("Windows: says why when it isn't allowed, and leaves nothing", async () => {
    const { reg } = registry(false);
    const s = makeStartup(pkg, world({ platform: "win32", reg }));
    await expect(s.turnOn([])).rejects.toThrow(/organization/);
    expect(existsSync(join(settings, "start"))).toBe(false);
  });

  it("Linux: sees when the service was disabled there", async () => {
    const s = makeStartup(pkg, world());
    await s.turnOn([]);
    const units = join(home, ".config", "systemd", "user");
    expect(readFileSync(join(units, "opencoms.service"), "utf8")).toContain("it's $$me & ");
    expect(readFileSync(join(units, "opencoms.service"), "utf8")).toContain("\nRestart=on-failure\n");
    rmSync(join(units, "default.target.wants", "opencoms.service"));
    expect(await s.isOn()).toBe(false);
  });

  it("the copy updates itself, and while it runs its version stays available", async () => {
    const s = makeStartup(pkg, world());
    await s.turnOn([]);
    const copy = join(settings, "start", "node_modules", "opencoms");
    expect(canUpdate(pathToFileURL(join(copy, "dist", "cli.js")).href)).toBe(true);
    const fromCopy = makeStartup(copy, world());
    await fromCopy.turnOn([]); // doesn't copy onto itself
    await fromCopy.turnOff(true);
    expect(installed()).toEqual(["0.2.0"]);
    expect(existsSync(join(settings, "start"))).toBe(false);
  });

  it("isn't offered where it can't work", () => {
    expect(findStartup(pkg, world())).toBeDefined();
    expect(findStartup(join(settings, "versions", "0.2.0"), world())).toBeDefined();
    expect(findStartup(join(home, "sprite-core", "packages", "bridge"), world())).toBeUndefined();
    expect(findStartup(pkg, world({ systemd: false }))).toBeUndefined();
    expect(findStartup(pkg, world({ platform: "freebsd" }))).toBeUndefined();
    expect(findStartup(pkg, world({ env: { OPENCOMS_HOME: "/else" } }))).toBeUndefined();
    expect(findStartup(pkg, world({ platform: "win32", env: { OPENCOMS_HOME: "/else" } }))).toBeUndefined();
    expect(findStartup(pkg, world({ platform: "darwin", env: { OPENCOMS_HOME: "/else" } }))).toBeDefined();
  });
});
