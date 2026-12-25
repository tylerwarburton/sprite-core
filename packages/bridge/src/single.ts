import { createHash } from "node:crypto";
import { rmSync } from "node:fs";
import { connect, createServer, type Server } from "node:net";
import { join, resolve } from "node:path";
import { configDir } from "./config.js";

/**
 * One running bridge per config folder. Two on the same pairing would both
 * answer the phone, take each other's messages and overwrite each other's settings.
 *
 * The running one listens on a local socket (a named pipe on Windows), which
 * the system frees however the program ends. A new one asks it to stop.
 */
export function lockPath(dir = configDir()): string {
  if (process.platform !== "win32") return join(dir, "bridge.sock");
  return `\\\\.\\pipe\\opencoms-${createHash("sha256").update(resolve(dir).toLowerCase()).digest("hex").slice(0, 24)}`;
}

export interface SingleOptions {
  /** a newer one is starting: stop, and end the program */
  onTakeover: () => void;
  /** nobody asked for this one, the computer started it: leave a running one alone */
  polite?: boolean;
  path?: string;
  /** how long the running one has to stop */
  waitMs?: number;
}

/**
 * Become the running bridge. `replaced` is true when another one stopped for it.
 * Where the system can't give us the socket, the bridge runs without this check.
 */
export async function takeOver(o: SingleOptions & { polite?: false }): Promise<{ replaced: boolean; release: () => void }>;
/** null: another one is running, so this one shouldn't. */
export async function takeOver(o: SingleOptions): Promise<{ replaced: boolean; release: () => void } | null>;
export async function takeOver(o: SingleOptions): Promise<{ replaced: boolean; release: () => void } | null> {
  const path = o.path ?? lockPath();
  const end = Date.now() + (o.waitMs ?? 10_000);
  let replaced = false;
  for (;;) {
    const server = await listen(path, o.onTakeover);
    if (server === "unavailable") return { replaced, release: () => {} };
    if (server) return { replaced, release: () => server.close() };
    if (o.polite && (await isRunning(path))) return null;
    if (!o.polite && (await askToStop(path, end - Date.now()))) replaced = true;
    // Left behind by one that was killed: nobody is listening on it.
    else if (process.platform !== "win32") rmSync(path, { force: true });
    if (Date.now() >= end) throw new Error("OpenComs is already running in another window and didn't stop. Close that window, then start it again.");
    await new Promise((r) => setTimeout(r, 50));
  }
}

function listen(path: string, onTakeover: () => void): Promise<Server | null | "unavailable"> {
  return new Promise((resolve) => {
    const server = createServer((s) => {
      s.on("error", () => {});
      s.once("data", (d) => {
        if (String(d).startsWith("stop")) onTakeover();
        s.destroy();
      });
    });
    server.once("error", (e: NodeJS.ErrnoException) => resolve(e.code === "EADDRINUSE" ? null : "unavailable"));
    server.listen(path, () => {
      server.unref();
      resolve(server);
    });
  });
}

/** Is a bridge running with these settings? */
export function isRunning(path = lockPath()): Promise<boolean> {
  return new Promise((resolve) => {
    const s = connect(path, () => (s.destroy(), resolve(true)));
    s.on("error", () => resolve(false));
  });
}

/** True once the running one has gone, or time is up; false when there is none. */
function askToStop(path: string, waitMs: number): Promise<boolean> {
  return new Promise((resolve) => {
    let there = false;
    const s = connect(path, () => {
      there = true;
      s.write("stop\n");
    });
    s.setTimeout(Math.max(waitMs, 1), () => s.destroy());
    s.on("error", () => {});
    s.on("close", () => resolve(there));
    s.resume();
  });
}
