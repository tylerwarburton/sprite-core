import { fork, type ChildProcess, type ForkOptions } from "node:child_process";
import { copyFileSync, existsSync, rmSync } from "node:fs";
import { join } from "node:path";
import { configPath, loadConfig } from "../config.js";
import { relayReachable } from "../relay-choice.js";
import { cliOf, installed, isVersion, keepOnly, newest, readKnown, updateKnown, versionsDir } from "./versions.js";

/**
 * `npx opencoms` starts here. This process stays small and does one job: run
 * the newest version on this computer, switch when that one has a newer one
 * ready, and go back to the last one that worked if the new one doesn't.
 *
 * An old launcher runs new versions, so these messages can only be added to.
 */
export type ToLauncher =
  | { t: "hello" }
  /** connected to the relay */
  | { t: "ready" }
  /** `version` is installed: run it instead of me. `memory` is given to it untouched. */
  | { t: "restart"; version: string; memory?: unknown; retry?: boolean };

export interface FromLauncher {
  t: "init";
  /** started because of an update, not by a person */
  relaunched: boolean;
  memory?: unknown;
  /** the update that didn't work, if that's why this version is running */
  failed?: { version: string; note: string };
}

export const LAUNCHED = "OPENCOMS_LAUNCHED";

export interface LaunchOptions {
  /** the version npx started, and its file */
  own: { version: string; cli: string };
  args: string[];
  /** stays running and connected, so it gets watched */
  longRunning: boolean;
  /** started by the computer: no window, now or later */
  background?: boolean;
  log: (m: string) => void;
  /** how long a new version has to connect */
  readyMs?: number;
  /** and then to keep running, before it counts as good */
  settleMs?: number;
  online?: () => Promise<boolean>;
}

/** Can the relay be reached at all? If not, a new version that can't connect isn't to blame. */
async function relayUp(): Promise<boolean> {
  try {
    const url = loadConfig().pairing?.relayUrl;
    return !url?.startsWith("https://") || (await relayReachable(url));
  } catch {
    return true;
  }
}

const backup = () => join(versionsDir(), "config.before-update.json");

/** Returns the exit code to finish with, or null when this very process should do the work. */
export async function launch(o: LaunchOptions): Promise<number | null> {
  // Its own file moves to the other versions when starting with the computer is turned off (startup.ts).
  const cli = (v: string) => (v === o.own.version && existsSync(o.own.cli) ? o.own.cli : cliOf(v));
  // On Windows a program without a window gets one for its child, unless nothing is passed on to it.
  const stdio = o.background ? "ignore" : "inherit";
  let version = newest(o.own.version);
  if (!o.longRunning) {
    if (version === o.own.version) return null;
    const child = fork(cli(version), o.args, { stdio: "inherit", env: { ...process.env, [LAUNCHED]: "1" }, execArgv: [] });
    return new Promise((resolve) => child.on("exit", (c) => resolve(c ?? 1)).on("error", () => resolve(1)));
  }

  let child: ChildProcess | undefined;
  let quitting = false;
  // Ctrl+C reaches the child too: let it finish, then follow.
  process.on("SIGINT", () => (quitting = true));
  for (const s of ["SIGTERM", "SIGHUP"] as const)
    process.on(s, () => {
      quitting = true;
      child?.kill(s);
    });

  let next: Omit<FromLauncher, "t"> = { relaunched: false };
  let args = o.args;
  for (;;) {
    const running = version;
    const trial = running !== o.own.version && !readKnown().good.includes(running);
    if (trial && existsSync(configPath())) copyFileSync(configPath(), backup());
    child = fork(cli(running), args, { stdio: [stdio, stdio, stdio, "ipc"], windowsHide: o.background, env: { ...process.env, [LAUNCHED]: "1" }, execArgv: [] } as ForkOptions);
    const end = await watch(child, next, trial, o, () => updateKnown((k) => void (k.good = [...k.good, running])));
    if (quitting) return 0;
    // That pairing is made by now: another one would cut off the phone that scanned it.
    if (end.ready) args = args.filter((a) => a !== "--new");

    if (end.why === "restart") {
      if (!isVersion(end.version) || !installed().includes(end.version)) return 1;
      const to = end.version;
      if (end.retry) updateKnown((k) => void delete k.bad[to]);
      o.log(`Updating OpenComs from ${running} to ${to}…`);
      keepOnly([running, to]);
      version = to;
      next = { relaunched: true, memory: end.memory };
      continue;
    }
    if (end.why === "failed") {
      updateKnown((k) => void (k.bad[running] = end.note));
      // It never got going, so whatever it did to the settings wasn't wanted.
      if (!end.ready && existsSync(backup())) copyFileSync(backup(), configPath());
      rmSync(backup(), { force: true });
      version = newest(o.own.version);
      o.log(`OpenComs ${running} didn't work here (${end.note}). Going back to ${version}.`);
      next = { relaunched: true, memory: next.memory, failed: { version: running, note: end.note } };
      continue;
    }
    return end.code;
  }
}

type End =
  | { why: "exit"; code: number; ready: boolean }
  | { why: "failed"; note: string; ready: boolean }
  | { why: "restart"; version: string; memory?: unknown; retry?: boolean; ready: boolean };

function watch(child: ChildProcess, init: Omit<FromLauncher, "t">, trial: boolean, o: LaunchOptions, onGood: () => void): Promise<End> {
  return new Promise((resolve) => {
    let ready = false;
    let settled = !trial;
    let restart: Extract<ToLauncher, { t: "restart" }> | undefined;
    let failed: string | undefined;
    let timer: NodeJS.Timeout | undefined;
    const giveUp = (note: string) => {
      failed = note;
      child.kill("SIGKILL");
    };
    const readyMs = o.readyMs ?? 90_000;
    // Once the internet is back it gets its full time again.
    const judge = async (offline = 0) => {
      const online = await (o.online ?? relayUp)();
      if (ready || failed) return;
      if ((online && !offline) || offline >= 100) giveUp("it didn't connect");
      else timer = setTimeout(() => void judge(online ? 0 : offline + 1), readyMs);
    };
    if (trial) timer = setTimeout(() => void judge(), readyMs);

    child.on("message", (m: ToLauncher) => {
      if (m?.t === "hello") child.send({ t: "init", ...init } satisfies FromLauncher, () => {});
      if (m?.t === "ready" && !ready) {
        ready = true;
        clearTimeout(timer);
        if (trial)
          timer = setTimeout(() => {
            settled = true;
            onGood();
          }, o.settleMs ?? 60_000);
      }
      if (m?.t === "restart" && !restart) {
        restart = m;
        settled = true;
        // It stops by itself. If it hangs, the update still goes on.
        timer = setTimeout(() => child.kill("SIGKILL"), 10_000);
      }
    });
    let done = false;
    const finish = (code: number, note: string) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      if (failed) resolve({ why: "failed", note: failed, ready });
      else if (restart) resolve({ why: "restart", version: restart.version, memory: restart.memory, retry: restart.retry, ready });
      // Stopped by the person (exit 0) is fine at any time; anything else during the trial is not.
      else if (!settled && code !== 0) resolve({ why: "failed", note, ready });
      else resolve({ why: "exit", code, ready });
    };
    child.on("exit", (code, signal) => finish(code ?? 1, ready ? "it stopped right after starting" : `it didn't start${signal ? `, ${signal}` : ""}`));
    child.on("error", () => finish(1, "it didn't start"));
  });
}

