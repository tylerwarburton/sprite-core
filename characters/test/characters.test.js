// Validates every character against SPEC.md §5 with no dependencies.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, existsSync } from "node:fs";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = join(dirname(fileURLToPath(import.meta.url)), "..");
const CORE = ["idle", "listening", "thinking", "talking", "happy", "sad", "surprised", "focused"];
const MARKERS = /<<<([a-z]+)(?:-\d+)?>>>/g;
const RETIRED = ["pip", "sage", "spark", "jinx", "atlas", "pinch"]; // invented cast, replaced by real agent names

const json = (p) => JSON.parse(readFileSync(join(ROOT, p), "utf8"));
const index = json("index.json");

test("index lists a default and one character per day-one agent", () => {
  assert.ok(index.characters.includes(index.default));
  for (const kind of ["any", "claude", "openai", "codex", "gemini", "grok", "openrouter", "openclaw", "hermes"]) {
    assert.ok(index.characters.includes(index.fronts[kind]), `no character fronts ${kind}`);
  }
  assert.equal(new Set(index.characters).size, index.characters.length);
});

for (const id of index.characters) {
  const c = json(`${id}/character.json`);

  test(`${id}: required fields and id`, () => {
    assert.equal(c.id, id);
    for (const k of ["name", "version", "fronts", "bio", "behavior", "emotions", "accent"]) {
      assert.ok(c[k] !== undefined, `missing ${k}`);
    }
    assert.match(c.accent, /^#[0-9A-Fa-f]{6}$/);
    assert.equal(index.fronts[c.fronts], id);
  });

  test(`${id}: shown under the agent's own name, no invented persona`, () => {
    assert.ok(!RETIRED.includes(c.id));
    assert.match(c.behavior, new RegExp(`You are (${c.name}|the user's AI agent)\\b`));
  });

  test(`${id}: has every core emotion`, () => {
    for (const e of CORE) assert.ok(c.emotions.includes(e), `emotion ${e} missing`);
  });

  test(`${id}: behavior only mentions emotions the character has`, () => {
    for (const [, emo] of c.behavior.matchAll(MARKERS)) {
      assert.ok(c.emotions.includes(emo), `behavior uses unknown emotion ${emo}`);
    }
    assert.match(c.behavior, /watch/i);
  });
}

test("index entries exist and retired characters are gone", () => {
  for (const id of index.characters) assert.ok(existsSync(join(ROOT, id, "character.json")));
  for (const id of RETIRED) assert.ok(!existsSync(join(ROOT, id)), `${id} should be removed`);
});
