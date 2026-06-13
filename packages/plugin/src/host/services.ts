import type { SecretInput } from "openclaw/plugin-sdk/secret-input";
import type { SpriteCoreConfig } from "../types.js";
import { openclawHostServices } from "./openclaw-services.js";

/**
 * Ambient host services the route handlers depend on but that aren't tied to a
 * single request: the state directory root, secret resolution, and the config
 * write path. Each host (OpenClaw, a standalone server, an MCP server) provides
 * its own implementation; handlers call the free functions below and stay
 * host-neutral.
 *
 * The default backing is OpenClaw's SDK so this package — which *is* the
 * OpenClaw plugin — works with no setup and the test suite needs no host
 * bootstrap. A different host calls {@link setHostServices} at startup. When
 * the handlers are later extracted into a standalone core package, the default
 * goes away and every host sets services explicitly.
 */
export interface HostServices {
  /** Root dir for resolving a relative `assetsDir` (OpenClaw: `~/.openclaw`). */
  stateDir(): string;
  /** Resolve a config secret (plain string or env-backed ref) to its value. */
  resolveSecret(
    input: SecretInput | undefined,
    configPath: string,
  ): Promise<string | undefined>;
  /** Atomically read-modify-write SpriteCore's slice of the host config. */
  updatePluginConfig(
    mutate: (current: SpriteCoreConfig) => SpriteCoreConfig,
  ): Promise<void>;
}

let active: HostServices = openclawHostServices;

export function setHostServices(services: HostServices): void {
  active = services;
}

export function stateDir(): string {
  return active.stateDir();
}

export function resolveSecret(
  input: SecretInput | undefined,
  configPath: string,
): Promise<string | undefined> {
  return active.resolveSecret(input, configPath);
}

export function updatePluginConfig(
  mutate: (current: SpriteCoreConfig) => SpriteCoreConfig,
): Promise<void> {
  return active.updatePluginConfig(mutate);
}
