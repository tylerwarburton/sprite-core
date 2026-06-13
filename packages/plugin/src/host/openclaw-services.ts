import {
  readConfigFileSnapshotForWrite,
  writeConfigFile,
} from "openclaw/plugin-sdk/config-runtime";
import {
  isSecretRef,
  resolveSecretInputString,
} from "openclaw/plugin-sdk/secret-input";
import type { SecretInput } from "openclaw/plugin-sdk/secret-input";
import { resolveStateDir } from "openclaw/plugin-sdk/state-paths";
import type { HostServices } from "./services.js";
import type { SpriteCoreConfig } from "../types.js";

const SPRITE_CORE_PLUGIN_ID = "sprite-core";

/**
 * Resolve a SecretInput to its value.
 *
 * `resolveSecretInputString` defaults to `mode: "strict"`, which throws on
 * SecretRefs. We opt into `mode: "inspect"` to get a status record, then walk
 * env-backed refs manually — without that, a SecretRef config (the normal
 * case) would throw before the env fallback ran, turning the TTS/STT proxies
 * into 500s.
 */
async function resolveSecret(
  input: SecretInput | undefined,
  configPath: string,
): Promise<string | undefined> {
  if (input === undefined || input === null) {
    return undefined;
  }
  const resolved = resolveSecretInputString({
    value: input,
    path: configPath,
    mode: "inspect",
  });
  if (resolved.status === "available") {
    return resolved.value;
  }
  if (isSecretRef(input) && input.source === "env" && typeof input.id === "string") {
    const value = process.env[input.id];
    if (typeof value === "string" && value.trim().length > 0) {
      return value;
    }
  }
  return undefined;
}

// Serial write lock. Two concurrent PUTs to different agent fields can still
// clobber each other because each reads the full snapshot, mutates its slice,
// then writes. Serializing through this queue makes the read-modify-write
// atomic at the plugin layer. (OpenClaw itself doesn't guarantee cross-write
// ordering.)
let writeChain: Promise<unknown> = Promise.resolve();

/**
 * Read the live config, project our plugin slice through [mutate], and write
 * back using the SDK's read-for-write snapshot. Pairing the read snapshot's
 * `writeOptions` with the write is essential — it carries the env-snapshot
 * needed to re-preserve `${VAR}` interpolations. Reading with `loadConfig()`
 * and writing with `writeConfigFile(...)` loses that and re-persists secrets
 * as plaintext.
 *
 * Stays strictly inside `plugins.entries["sprite-core"].config`. Other plugin
 * slices, channel config, provider config, etc. are never touched.
 */
async function updatePluginConfig(
  mutate: (current: SpriteCoreConfig) => SpriteCoreConfig,
): Promise<void> {
  const run = async () => {
    const { snapshot, writeOptions } = await readConfigFileSnapshotForWrite();
    // Mutate `resolved`, not `config`. `resolved` is the post-include,
    // post-${VAR} form without runtime defaults baked in — that's what the
    // write path expects so it can re-wrap env substitutions.
    const cfg = snapshot.resolved;
    const plugins = cfg.plugins ?? {};
    const entries = plugins.entries ?? {};
    const ourEntry = entries[SPRITE_CORE_PLUGIN_ID] ?? {};
    const currentPluginCfg = (ourEntry.config ?? {}) as SpriteCoreConfig;

    const nextPluginCfg = mutate(currentPluginCfg);

    const nextCfg = {
      ...cfg,
      plugins: {
        ...plugins,
        entries: {
          ...entries,
          [SPRITE_CORE_PLUGIN_ID]: {
            ...ourEntry,
            // SpriteCoreConfig has named optional fields; the slot type wants
            // Record<string, unknown>. Structurally compatible; cast through
            // unknown.
            config: nextPluginCfg as unknown as Record<string, unknown>,
          },
        },
      },
    };

    await writeConfigFile(nextCfg, writeOptions);
  };
  const next = writeChain.then(run, run);
  writeChain = next.catch(() => {
    /* swallow so the chain doesn't get wedged by a single failure */
  });
  await next;
}

/** OpenClaw's implementation of the ambient {@link HostServices}. */
export const openclawHostServices: HostServices = {
  stateDir: () => resolveStateDir(),
  resolveSecret,
  updatePluginConfig,
};
