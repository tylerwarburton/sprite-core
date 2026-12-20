import { existsSync, readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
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

/** Point each adapter at the character that `fronts` its kind, if one exists. */
export function assignCharacters(adapters: Adapter[], chars: Map<string, CharacterLite>) {
  for (const a of adapters) {
    const c = [...chars.values()].find((x) => x.fronts === a.kind || x.fronts === a.id);
    if (c) a.characterId = c.id;
  }
}
