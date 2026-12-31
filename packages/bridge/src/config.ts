import { existsSync, mkdirSync, readFileSync, realpathSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { join, resolve } from "node:path";
import type { AgentConfig } from "./adapters/index.js";
import type { AgentMode, Choice } from "./adapters/types.js";
import type { Claim } from "./pair-proof.js";

export interface PairState {
  relayUrl: string;
  pair: string;
  bridgeToken: string;
  secure: boolean;
  mcpUrl?: string;
  devicePub?: string;
  deviceName?: string;
  /** the phone proved it read our QR, so it may run setup here */
  verified?: boolean;
  /** the phone proves which agent each message is for, so one without that proof is refused */
  proves?: boolean;
  /** the code being shown now, until a phone uses it */
  claim?: Claim;
}

export interface BridgeConfig {
  /** bridge X25519 key pair (base64url) */
  keys?: { priv: string; pub: string };
  relayUrl?: string;
  pairing?: PairState;
  agents?: AgentConfig;
  defaultAgent?: string;
  /** AI accounts the person linked ("on") or told OpenComs not to use ("off") */
  accounts?: Record<string, "on" | "off">;
  /** how much each agent may do by itself, as chosen on the paired phone. Left out: it asks */
  modes?: Record<string, AgentMode>;
  /** connected (MCP) tools an agent that can't ask may use, by agent id: ["server__tool"]. Left out: none */
  tools?: Record<string, string[]>;
  /** agents that can't ask first and may still run commands and change files. No list yet: see `keepActing` */
  acts?: string[];
  /** the model and thinking chosen on the phone for each agent. Left out: as `quick` says */
  models?: Record<string, Choice>;
  /** the person's own words on how each agent should answer, as last sent by the phone */
  wishes?: Record<string, string>;
  /** the agents that may use the phone and watch, as last sent by the phone */
  hands?: string[];
  /** set up with a version that starts out fast: until the person chooses, agents use the recommended model and little thinking */
  quick?: true;
  /** the tools whose other chats may message the phone, by name (reach.ts), and the pairing whose address they have. Left out: that's off */
  reach?: { pair: string; agents: string[] };
  /** a page that shows this computer's screen, so a sign-in can be finished there from the phone (https only) */
  screen?: string;
  /** the person wants this computer to stay awake while it is plugged in (awake.ts) */
  awake?: true;
  /** this computer's key for answering OpenClaw's approval requests; there only while that's turned on */
  openclawKey?: string;
}

export const configDir = () => (process.env.OPENCOMS_HOME ? resolve(process.env.OPENCOMS_HOME) : join(homedir(), ".opencoms"));
export const configPath = () => join(configDir(), "config.json");

export function loadConfig(): BridgeConfig {
  const p = configPath();
  if (!existsSync(p)) return {};
  return JSON.parse(readFileSync(p, "utf8")) as BridgeConfig;
}

/** Puts a private file in place whole: whoever reads it, also after a power cut, finds the old one or the new one. Only when Windows won't let go of the old one is it written over. */
export function writeWhole(file: string, text: string) {
  const path = existsSync(file) ? realpathSync(file) : file;
  const tmp = `${path}.${process.pid}.tmp`;
  try {
    // A full disk stops it here, with the old file still whole.
    writeFileSync(tmp, text, { mode: 0o600, flush: true });
    for (let tries = 1; ; tries++) {
      try {
        return renameSync(tmp, path);
      } catch {
        // Windows refuses while someone has the file open, which is over in a moment.
        if (tries === 10) return writeFileSync(path, text, { mode: 0o600 });
        Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 20);
      }
    }
  } finally {
    rmSync(tmp, { force: true });
  }
}

export function saveConfig(c: BridgeConfig) {
  mkdirSync(configDir(), { recursive: true, mode: 0o700 });
  // `opencoms say` and `ask` read this while the running copy saves it.
  writeWhole(configPath(), JSON.stringify(c, null, 2));
}

/** Change the saved config without losing what another part of the program saved meanwhile. */
export function updateConfig(change: (c: BridgeConfig) => void): BridgeConfig {
  const c = loadConfig();
  change(c);
  saveConfig(c);
  return c;
}

/**
 * Until 0.1.10 such an agent could always act. One that was in use on this computer keeps that until the person
 * switches it off; everywhere else it starts without. Decided once, at the first start with a version that has the switch.
 */
export function keepActing(inUse: string[]): BridgeConfig {
  const c = loadConfig();
  return c.acts ? c : updateConfig((x) => (x.acts = inUse));
}

/** Pictures and files that go with messages (files.ts). Only this user can look inside. */
export function filesDir() {
  const d = join(configDir(), "files");
  mkdirSync(d, { recursive: true, mode: 0o700 });
  return d;
}

export function workDir() {
  const d = join(configDir(), "workspace");
  mkdirSync(d, { recursive: true });
  return d;
}
