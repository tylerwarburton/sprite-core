import { fork } from "node:child_process";
import { mkdtempSync, writeFileSync } from "node:fs";
import { createServer } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { lockPath, takeOver } from "../src/single.js";

const releases: (() => void)[] = [];
afterEach(() => releases.splice(0).forEach((f) => f()));
const folder = () => mkdtempSync(join(tmpdir(), "oc-"));

async function start(path: string, stopsWhenAsked = true, waitMs = 3000) {
  const onTakeover = vi.fn(() => stopsWhenAsked && me.release());
  const me = await takeOver({ path, onTakeover, waitMs });
  releases.push(me.release);
  return { ...me, onTakeover };
}

describe("one running bridge per config folder", () => {
  it("a second start stops the first and takes over", async () => {
    const path = lockPath(folder());
    const first = await start(path);
    expect(first.replaced).toBe(false);
    const second = await start(path);
    expect(first.onTakeover).toHaveBeenCalledOnce();
    expect(second.replaced).toBe(true);
    expect((await start(path)).replaced).toBe(true);
    expect(second.onTakeover).toHaveBeenCalledOnce();
  });

  it("leaves a bridge with another folder alone", async () => {
    const a = await start(lockPath(folder()));
    expect((await start(lockPath(folder()))).replaced).toBe(false);
    expect(a.onTakeover).not.toHaveBeenCalled();
  });

  it("starts normally after one that was killed", async () => {
    const dir = folder();
    const path = lockPath(dir);
    const script = join(dir, "hold.mjs");
    writeFileSync(script, `import { createServer } from "node:net"; createServer().listen(${JSON.stringify(path)}, () => process.send("up"));`);
    const child = fork(script, { execArgv: [] });
    await new Promise((r) => child.once("message", r));
    child.kill("SIGKILL");
    await new Promise((r) => child.once("exit", r));
    expect((await start(path)).replaced).toBe(false);
  });

  it("one started by the computer leaves the running one alone, and starts when there is none", async () => {
    const path = lockPath(folder());
    const polite = () => takeOver({ path, polite: true, onTakeover: () => {} });
    const first = await polite();
    releases.push(first!.release);
    expect(first).toMatchObject({ replaced: false });
    expect(await polite()).toBeNull();
    const other = lockPath(folder());
    const byHand = await start(other);
    expect(await takeOver({ path: other, polite: true, onTakeover: () => {} })).toBeNull();
    expect(byHand.onTakeover).not.toHaveBeenCalled();
  });

  it("says so when the running one won't stop", async () => {
    const path = lockPath(folder());
    const stuck = createServer((s) => s.on("error", () => {}).resume());
    await new Promise<void>((r) => stuck.listen(path, r));
    releases.push(() => stuck.close());
    await expect(start(path, true, 300)).rejects.toThrow(/already running in another window/);
  });
});
