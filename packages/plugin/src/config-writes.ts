import { updatePluginConfig } from "./host/services.js";
import type { SpriteCoreConfig } from "./types.js";

export type SpriteCoreConfigMutator = (current: SpriteCoreConfig) => SpriteCoreConfig;

/**
 * Read the live config, project SpriteCore's slice through [mutate], and write
 * it back atomically. Thin wrapper over the host services layer, which owns
 * the snapshot/write-options pairing, `${VAR}` preservation, and serialization
 * (see {@link import("./host/openclaw-services.js")}). Stays strictly inside
 * `plugins.entries["sprite-core"].config`.
 */
export function updateSpriteCoreConfig(
  mutate: SpriteCoreConfigMutator,
): Promise<void> {
  return updatePluginConfig(mutate);
}
