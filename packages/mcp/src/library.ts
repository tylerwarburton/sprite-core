import { readdir, readFile } from "node:fs/promises";
import { homedir } from "node:os";
import path from "node:path";

/**
 * The character library — a standalone, host-agnostic directory of characters
 * the MCP server creates and renders. Configurable via `SPRITE_CORE_LIBRARY`;
 * defaults to a user-level dir so it persists across projects and isn't tied to
 * any one AI tool. Point it at a gateway's assets dir to share characters.
 *
 * Layout: `<library>/<id>/<id>.atlas.json` (+ `.webp`, `frames/`, `meta.json`).
 */
export function resolveLibraryDir(): string {
  const env = process.env.SPRITE_CORE_LIBRARY?.trim();
  if (env) {
    return path.resolve(env);
  }
  return path.join(homedir(), ".sprite-core", "characters");
}

export interface LibraryCharacter {
  id: string;
  name: string;
  /** Emotion/animation state names available on this character. */
  states: string[];
  /** Agent ids this character is linked to (from meta.json). */
  linkedAgents: string[];
}

type AtlasLike = {
  agent?: unknown;
  animations?: Record<string, unknown>;
  stateMap?: Record<string, unknown>;
};
type MetaLike = { name?: unknown; linkedAgents?: unknown };

async function readJson<T>(file: string): Promise<T | null> {
  try {
    return JSON.parse(await readFile(file, "utf-8")) as T;
  } catch {
    return null;
  }
}

/**
 * List characters in the library. Tolerates both atlas-source and wire-shape
 * manifests (states come from `animations` or `stateMap`), and a character
 * directory with no `meta.json`. Missing library dir → empty list.
 */
export async function listCharacters(
  libraryDir: string,
): Promise<LibraryCharacter[]> {
  let entries;
  try {
    entries = await readdir(libraryDir, { withFileTypes: true });
  } catch {
    return [];
  }

  const out: LibraryCharacter[] = [];
  for (const entry of entries) {
    if (!entry.isDirectory() || entry.name.startsWith(".")) {
      continue;
    }
    const id = entry.name;
    const atlas = await readJson<AtlasLike>(
      path.join(libraryDir, id, `${id}.atlas.json`),
    );
    if (!atlas) {
      continue; // not a character dir
    }
    const states = atlas.animations
      ? Object.keys(atlas.animations)
      : atlas.stateMap
        ? Object.keys(atlas.stateMap)
        : [];
    const meta = (await readJson<MetaLike>(path.join(libraryDir, id, "meta.json"))) ?? {};
    const name =
      (typeof meta.name === "string" && meta.name) ||
      (typeof atlas.agent === "string" && atlas.agent) ||
      id;
    const linkedAgents = Array.isArray(meta.linkedAgents)
      ? meta.linkedAgents.filter((a): a is string => typeof a === "string")
      : [];
    out.push({ id, name, states, linkedAgents });
  }
  return out;
}
