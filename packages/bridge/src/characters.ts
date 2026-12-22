import { existsSync, readdirSync, readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import type { Adapter } from "./adapters/types.js";

export interface CharacterLite { id: string; name: string; fronts?: string; behavior?: string }

/** Load characters/<id>/character.json files (SPEC.md §5); missing dir is fine. */
export function loadCharacters(dir?: string): Map<string, CharacterLite> {
  const out = new Map<string, CharacterLite>();
  if (!dir || !existsSync(dir)) return out;
  for (const id of readdirSync(dir)) {
    const f = join(dir, id, "character.json");
    if (!existsSync(f)) continue;
    try {
      const c = JSON.parse(readFileSync(f, "utf8")) as CharacterLite;
      if (c.id) out.set(c.id, c);
    } catch {}
  }
  return out;
}

/**
 * Where the character files are: ./characters when run inside the repo, the
 * copy bundled into the published package (dist/characters), or the repo's
 * characters/ when running from source.
 */
export function defaultCharactersDir(cwd = process.cwd(), here = dirname(fileURLToPath(import.meta.url))): string | undefined {
  return [join(cwd, "characters"), join(here, "characters"), join(here, "..", "..", "..", "characters")].find((d) => loadCharacters(d).size > 0);
}

/** Provider names a character may use in `fronts` for each adapter kind. */
const FRONTS_ALIASES: Record<string, string[]> = {
  claude: ["claude-code", "anthropic"],
  openai: ["codex", "chatgpt"],
  mock: ["echo"],
  grok: ["xai"],
};

/**
 * Point each adapter at the character that `fronts` its kind (or a provider
 * alias); adapters with no match get the `fronts: "any"` default character.
 */
export function assignCharacters(adapters: Adapter[], chars: Map<string, CharacterLite>) {
  const list = [...chars.values()];
  const fallback = list.find((x) => x.fronts === "any");
  for (const a of adapters) {
    const names = [a.kind, a.id, ...(FRONTS_ALIASES[a.kind] ?? [])];
    const c = list.find((x) => x.fronts && names.includes(x.fronts)) ?? fallback;
    if (c) a.characterId = c.id;
  }
}
