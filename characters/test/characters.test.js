// Validates the starter cast against SPEC.md §5 with no dependencies.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, existsSync, statSync } from "node:fs";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = join(dirname(fileURLToPath(import.meta.url)), "..");
const CORE = ["idle", "listening", "thinking", "talking", "happy", "sad", "surprised", "focused"];
const MARKERS = /<<<([a-z]+)(?:-\d+)?>>>/g;
const RETIRED = ["pip", "sage", "spark", "jinx", "atlas", "pinch"]; // invented cast, replaced by real agent names
const MAX_SHEET_BYTES = 600 * 1024; // keep the Wear APK small

const json = (p) => JSON.parse(readFileSync(join(ROOT, p), "utf8"));
const index = json("index.json");
const presets = json("voices/presets.json").presets;

function pngInfo(path) {
  const b = readFileSync(path);
  assert.equal(b.toString("hex", 0, 8), "89504e470d0a1a0a", `${path} is not a PNG`);
  return { width: b.readUInt32BE(16), height: b.readUInt32BE(20), colorType: b[25] };
}

test("index lists a default and one character per day-one agent", () => {
  assert.ok(index.characters.includes(index.default));
  for (const kind of ["any", "claude", "openai", "codex", "gemini", "grok", "openrouter", "openclaw", "hermes"]) {
    assert.ok(index.characters.includes(index.fronts[kind]), `no character fronts ${kind}`);
  }
  assert.equal(new Set(index.characters).size, index.characters.length);
});

for (const id of index.characters) {
  const c = json(`${id}/character.json`);
  const dir = join(ROOT, id);

  test(`${id}: required fields and id`, () => {
    assert.equal(c.id, id);
    for (const k of ["name", "version", "fronts", "bio", "behavior", "voice", "emotions", "sprites", "headshot", "accent"]) {
      assert.ok(c[k] !== undefined, `missing ${k}`);
    }
    assert.match(c.accent, /^#[0-9A-Fa-f]{6}$/);
    assert.equal(index.fronts[c.fronts], id);
  });

  test(`${id}: shown under the agent's own name, no invented persona`, () => {
    assert.ok(!RETIRED.includes(c.id));
    assert.match(c.behavior, new RegExp(`You are (${c.name}|the user's AI agent)\\b`));
    assert.match(c.badge.colors[0], /^#[0-9A-F]{6}$/);
  });

  test(`${id}: has every core emotion with a sprite row`, () => {
    for (const e of CORE) {
      assert.ok(c.emotions.includes(e), `emotion ${e} missing`);
      const s = c.sprites.states[e];
      assert.ok(s, `sprite state ${e} missing`);
      assert.ok(s.frames >= 1);
    }
  });

  test(`${id}: sprite sheet matches the declared grid`, () => {
    const sheet = join(dir, c.sprites.sheet);
    const { width, height, colorType } = pngInfo(sheet);
    const [fw, fh] = c.sprites.frame;
    assert.equal(colorType, 6, "sheet must be RGBA");
    for (const [name, s] of Object.entries(c.sprites.states)) {
      assert.ok((s.row + 1) * fh <= height, `${name} row outside sheet`);
      assert.ok(s.frames * fw <= width, `${name} frames outside sheet`);
    }
    const rows = new Set(Object.values(c.sprites.states).map((s) => s.row));
    assert.equal(rows.size, Object.keys(c.sprites.states).length, "two states share a row");
    assert.ok(statSync(sheet).size <= MAX_SHEET_BYTES, "sheet too large for the watch");
  });

  test(`${id}: headshot and icon exist at round-screen sizes`, () => {
    const h = pngInfo(join(dir, c.headshot));
    assert.equal(h.width, h.height);
    assert.ok(h.width >= 144);
    const i = pngInfo(join(dir, c.icon));
    assert.equal(i.width, 96);
  });

  test(`${id}: voice is on-device and sane`, () => {
    const v = c.voice;
    assert.equal(v.engine, "android-tts");
    assert.ok(v.rate >= 0.5 && v.rate <= 2);
    assert.ok(v.pitch >= 0.5 && v.pitch <= 2);
    assert.ok(presets[v.preset], `preset ${v.preset} not in voices/presets.json`);
    assert.equal(presets[v.preset].voiceId, v.voiceId);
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
