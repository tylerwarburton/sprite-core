import { mkdirSync, readFileSync, writeFileSync, existsSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import type { AgentConfig } from "./adapters/index.js";

export interface PairState {
  relayUrl: string;
  pair: string;
  bridgeToken: string;
  secure: boolean;
  mcpUrl?: string;
  devicePub?: string;
  deviceName?: string;
}

export interface BridgeConfig {
  /** bridge X25519 key pair (base64url) */
  keys?: { priv: string; pub: string };
  relayUrl?: string;
  pairing?: PairState;
  agents?: AgentConfig;
  defaultAgent?: string;
}

export const configDir = () => process.env.OPENCOMS_HOME ?? join(homedir(), ".opencoms");
export const configPath = () => join(configDir(), "config.json");

export function loadConfig(): BridgeConfig {
  const p = configPath();
  if (!existsSync(p)) return {};
  return JSON.parse(readFileSync(p, "utf8")) as BridgeConfig;
}

export function saveConfig(c: BridgeConfig) {
  mkdirSync(configDir(), { recursive: true, mode: 0o700 });
  writeFileSync(configPath(), JSON.stringify(c, null, 2), { mode: 0o600 });
}

export function workDir() {
  const d = join(configDir(), "workspace");
  mkdirSync(d, { recursive: true });
  return d;
}
