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
