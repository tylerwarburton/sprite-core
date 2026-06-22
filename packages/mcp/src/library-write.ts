import { mkdir, readFile, writeFile } from "node:fs/promises";
import path from "node:path";

/** Filesystem-safe slug for a library id derived from a display name. */
export function slugify(input: string): string {
  return (
    input
      .toLowerCase()
      .trim()
      .replace(/[^a-z0-9]+/g, "-")
      .replace(/^-+|-+$/g, "") || "character"
  );
}

export interface CharacterMeta {
  id: string;
  name: string;
  description?: string;
  /** Upstream Pixellab character UUID. */
  pixellabCharacterId?: string;
  createdAt?: string;
  states?: string[];
  linkedAgents: string[];
}

export async function writeMeta(
  libraryDir: string,
  id: string,
  meta: CharacterMeta,
): Promise<void> {
  await mkdir(path.join(libraryDir, id), { recursive: true });
  await writeFile(
    path.join(libraryDir, id, "meta.json"),
    `${JSON.stringify(meta, null, 2)}\n`,
  );
}

export async function readMeta(
  libraryDir: string,
  id: string,
): Promise<CharacterMeta | null> {
  try {
    return JSON.parse(
      await readFile(path.join(libraryDir, id, "meta.json"), "utf-8"),
    ) as CharacterMeta;
  } catch {
    return null;
  }
}

interface LibraryIndex {
  /** agentId -> character library id */
  links: Record<string, string>;
}

async function readIndex(libraryDir: string): Promise<LibraryIndex> {
  try {
    const parsed = JSON.parse(
      await readFile(path.join(libraryDir, "index.json"), "utf-8"),
    ) as { links?: Record<string, string> };
    return { links: parsed.links ?? {} };
  } catch {
    return { links: {} };
  }
}

async function writeIndex(libraryDir: string, index: LibraryIndex): Promise<void> {
  await mkdir(libraryDir, { recursive: true });
  await writeFile(
    path.join(libraryDir, "index.json"),
    `${JSON.stringify(index, null, 2)}\n`,
  );
}

/**
 * Link a library character to an agent: record it in `index.json` and append to
 * the character's `meta.linkedAgents`. The library stays the source of truth —
 * this never touches any gateway config.
 */
export async function linkAgent(
  libraryDir: string,
  characterLibraryId: string,
  agentId: string,
): Promise<void> {
  const index = await readIndex(libraryDir);
  index.links[agentId] = characterLibraryId;
  await writeIndex(libraryDir, index);

  const meta = await readMeta(libraryDir, characterLibraryId);
  if (meta) {
    if (!meta.linkedAgents.includes(agentId)) {
      meta.linkedAgents.push(agentId);
    }
    await writeMeta(libraryDir, characterLibraryId, meta);
  }
}
