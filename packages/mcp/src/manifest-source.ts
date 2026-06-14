import { readFile } from "node:fs/promises";
import { Value } from "@sinclair/typebox/value";
import {
  CharacterManifestSchema,
  type CharacterManifest,
} from "@tylerwarburton/sprite-core-schema/display";

/**
 * Load a wire-shape {@link CharacterManifest} from disk and validate it against
 * the shared TypeBox schema — the same contract every client SDK renders. The
 * MCP server stays a thin transport: it serves a manifest the Pixellab export
 * (or the OpenClaw plugin's exporter) already produced.
 */
export async function loadManifestFromFile(
  path: string,
): Promise<CharacterManifest> {
  let raw: string;
  try {
    raw = await readFile(path, "utf-8");
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    throw new Error(`could not read manifest at ${path}: ${message}`);
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    throw new Error(`manifest at ${path} is not valid JSON: ${message}`);
  }
  // Accept either a bare CharacterManifest or the gateway's
  // `{ manifest, revision }` envelope (what GET /sprite-core/character-manifest
  // and node.getCharacterManifest return) — unwrap the latter.
  const candidate =
    parsed && typeof parsed === "object" && "manifest" in parsed
      ? (parsed as { manifest: unknown }).manifest
      : parsed;
  if (!Value.Check(CharacterManifestSchema, candidate)) {
    const detail = [...Value.Errors(CharacterManifestSchema, candidate)]
      .slice(0, 5)
      .map((e) => `${e.path || "/"}: ${e.message}`)
      .join("; ");
    throw new Error(`manifest at ${path} is not a valid CharacterManifest: ${detail}`);
  }
  return candidate;
}

/** The emotion states the model may express — keys of the manifest's stateMap. */
export function manifestStates(manifest: CharacterManifest): readonly string[] {
  return Object.keys(manifest.stateMap);
}
