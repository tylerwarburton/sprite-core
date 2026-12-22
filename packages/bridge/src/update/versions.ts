import { existsSync, mkdirSync, readdirSync, readFileSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { configDir } from "../config.js";

/**
 * Versions of the bridge kept on this computer, one folder each, and what is
 * known about them. A folder only gets its final name once it is complete.
 */
export const versionsDir = () => join(configDir(), "versions");
export const versionDir = (v: string) => join(versionsDir(), v);
export const cliOf = (v: string) => join(versionDir(v), "dist", "cli.js");

const VERSION = /^(\d{1,9})\.(\d{1,9})\.(\d{1,9})$/;
/** Plain x.y.z only: test versions are never installed by themselves, and a version is also a folder name. */
export const isVersion = (v: unknown): v is string => typeof v === "string" && VERSION.test(v);

export function newer(a: string, b: string): boolean {
  const [x, y] = [a, b].map((v) => (VERSION.exec(v) ?? []).slice(1).map(Number)) as [number[], number[]];
  for (let i = 0; i < 3; i++) if ((x[i] ?? 0) !== (y[i] ?? 0)) return (x[i] ?? 0) > (y[i] ?? 0);
  return false;
}

export interface Known {
  /** versions that connected and kept running */
  good: string[];
  /** versions that didn't, and why */
  bad: Record<string, string>;
}

const knownPath = () => join(versionsDir(), "known.json");

export function readKnown(): Known {
  try {
    const k = JSON.parse(readFileSync(knownPath(), "utf8")) as Partial<Known>;
    return { good: k.good ?? [], bad: k.bad ?? {} };
  } catch {
    return { good: [], bad: {} };
  }
}

export function updateKnown(change: (k: Known) => void) {
  const k = readKnown();
  change(k);
  mkdirSync(versionsDir(), { recursive: true, mode: 0o700 });
  // Never leave a half-written file behind if the computer shuts down here.
  writeFileSync(knownPath() + ".new", JSON.stringify(k), { mode: 0o600 });
  renameSync(knownPath() + ".new", knownPath());
}

export function installed(): string[] {
  if (!existsSync(versionsDir())) return [];
  return readdirSync(versionsDir()).filter((v) => isVersion(v) && existsSync(cliOf(v)));
}

/** The newest version here that isn't known to fail. `own` is the one npx started. */
export function newest(own: string): string {
  const { bad } = readKnown();
  return installed().filter((v) => !(v in bad)).reduce((a, v) => (newer(v, a) ? v : a), own);
}

/** Delete all but these. A file still in use on Windows just stays until next time. */
export function keepOnly(keep: string[]) {
  for (const v of installed())
    if (!keep.includes(v)) {
      try {
        rmSync(versionDir(v), { recursive: true, force: true });
      } catch {}
    }
}
