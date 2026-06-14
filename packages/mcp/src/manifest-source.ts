import { readFile } from "node:fs/promises";
import path from "node:path";
import { Value } from "@sinclair/typebox/value";
import {
  CharacterManifestSchema,
  type CharacterManifest,
} from "@tylerwarburton/sprite-core-schema/display";
import { atlasToWireManifest, isAtlasShape } from "./atlas-to-manifest.js";

/**
 * Load a renderable {@link CharacterManifest} from disk. Accepts, transparently:
 *  - a Pixellab / plugin `*.atlas.json` (atlas source shape) — synthesized into
 *    the wire manifest on the fly (same output as the OpenClaw plugin);
 *  - a bare wire `CharacterManifest`;
 *  - the gateway's `{ manifest, revision }` envelope (from
 *    GET /sprite-core/character-manifest or node.getCharacterManifest).
 *
 * `assetsDir` is the root atlas files resolve under; it's used to compute the
 * manifest-relative asset path for the atlas-source case so it matches how the
 * {@link import("./asset-store.js").AssetStore} serves bytes.
 */
export async function loadManifestFromFile(
  manifestPath: string,
  assetsDir?: string,
): Promise<CharacterManifest> {
  let raw: string;
  try {
    raw = await readFile(manifestPath, "utf-8");
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    throw new Error(`could not read manifest at ${manifestPath}: ${message}`);
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    throw new Error(`manifest at ${manifestPath} is not valid JSON: ${message}`);
  }

  let candidate: unknown;
  if (isAtlasShape(parsed)) {
    // Atlas source — synthesize the wire manifest. The asset path must be the
    // manifest's directory relative to assetsDir (so AssetStore finds it).
    const resolvedAssetsDir = path.resolve(assetsDir ?? path.dirname(manifestPath));
    const relDir =
      path
        .relative(resolvedAssetsDir, path.dirname(path.resolve(manifestPath)))
        .split(path.sep)
        .join("/") || ".";
    const agentId =
      (typeof parsed.agent === "string" && parsed.agent.trim()) ||
      path.basename(manifestPath).replace(/\.atlas\.json$/i, "").replace(/\.json$/i, "");
    candidate = atlasToWireManifest(parsed, { agentId, assetsRelDir: relDir }).manifest;
  } else {
    // Bare wire manifest or `{ manifest, revision }` envelope.
    candidate =
      parsed && typeof parsed === "object" && "manifest" in parsed
        ? (parsed as { manifest: unknown }).manifest
        : parsed;
  }

  if (!Value.Check(CharacterManifestSchema, candidate)) {
    const detail = [...Value.Errors(CharacterManifestSchema, candidate)]
      .slice(0, 5)
      .map((e) => `${e.path || "/"}: ${e.message}`)
      .join("; ");
    throw new Error(
      `manifest at ${manifestPath} is not a valid CharacterManifest: ${detail}`,
    );
  }
  return candidate;
}

/** The emotion states the model may express — keys of the manifest's stateMap. */
export function manifestStates(manifest: CharacterManifest): readonly string[] {
  return Object.keys(manifest.stateMap);
}
