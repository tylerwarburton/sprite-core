import { afterEach, expect, it, vi } from "vitest";
import { awakeHelper, makeAwake, type Awake, type Helper } from "../src/awake.js";

let awake: Awake | undefined;
afterEach(() => awake?.set(false));

/** Something that runs like the real helper. */
const fake = (js: string, speaks = true): Helper => ({ cmd: process.execPath, args: ["-e", js], speaks });
const STAYS = "console.log('awake'); setInterval(() => {}, 1000)";

it("is on once the helper says so, and off again", async () => {
  awake = makeAwake(fake(STAYS))!;
  expect(awake.isOn()).toBe(false);
  await awake.set(true);
  await awake.set(true); // twice is fine
  expect(awake.isOn()).toBe(true);
  awake.onEnd = vi.fn();
  await awake.set(false);
  await new Promise((r) => setTimeout(r, 200));
  expect(awake.isOn()).toBe(false);
  expect(awake.onEnd).not.toHaveBeenCalled();
});

it("a helper that says nothing is on while it runs", async () => {
  awake = makeAwake(fake("setInterval(() => {}, 1000)", false), 5_000, 50)!;
  await awake.set(true);
  expect(awake.isOn()).toBe(true);
});

it.each([
  ["it fails", fake("process.exit(1)")],
  ["it never says it works", fake("setInterval(() => {}, 1000)")],
  ["it isn't there", { cmd: "/no/such/helper", args: [], speaks: false }],
])("says so when %s", async (_why, helper) => {
  awake = makeAwake(helper, 1_000, 1_000)!;
  await expect(awake.set(true)).rejects.toThrow("didn't allow it");
  expect(awake.isOn()).toBe(false);
});

it("notices when the helper ends by itself", async () => {
  awake = makeAwake(fake("console.log('awake'); setTimeout(() => {}, 300)"))!;
  const onEnd = vi.fn();
  awake.onEnd = onEnd;
  await awake.set(true);
  await vi.waitFor(() => expect(onEnd).toHaveBeenCalledTimes(1), 5_000);
  expect(awake.isOn()).toBe(false);
});

it("asks only while plugged in and ends with OpenComs, and isn't offered on Linux", () => {
  expect(awakeHelper("darwin", 42)).toEqual({ cmd: "/usr/bin/caffeinate", args: ["-s", "-w", "42"], speaks: false });
  expect(awakeHelper("win32", 42)!.args.at(-1)).toContain("Get-Process -Id 42");
  expect(awakeHelper("linux")).toBeUndefined();
});

it.runIf(process.platform === "win32" || process.platform === "darwin")("the real helper of this system works", async () => {
  awake = makeAwake()!;
  await awake.set(true);
  expect(awake.isOn()).toBe(true);
}, 60_000);
