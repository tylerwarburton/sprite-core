// Vendor marks: official files kept unchanged, each with its source and the vendor's rules recorded.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, existsSync } from "node:fs";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";
import { execFileSync } from "node:child_process";

const ROOT = join(dirname(fileURLToPath(import.meta.url)), "..");
const spec = JSON.parse(readFileSync(join(ROOT, "logos/logos.json"), "utf8"));
const index = JSON.parse(readFileSync(join(ROOT, "index.json"), "utf8"));

test("every mark records owner, terms, rules and a downloaded source", () => {
  for (const [id, m] of Object.entries(spec.marks)) {
    for (const k of ["file", "owner", "terms", "allows", "surface"]) assert.ok(m[k], `${id}.${k} missing`);
    assert.equal(typeof m.cleared, "boolean", `${id}.cleared`);
    assert.match(m.terms, /^https:\/\//, `${id}.terms must be a link`);
    assert.ok(m.file.startsWith("vendor-kits/"), `${id}: use the vendor's file from vendor-kits/`);
    assert.ok(existsSync(join(ROOT, "logos", m.file)), `${id}: ${m.file} missing`);
    const kit = m.file.split("/")[1];
    const sources = readFileSync(join(ROOT, "logos/vendor-kits", kit, "SOURCES.txt"), "utf8");
    assert.match(sources, /https:\/\//, `${kit}/SOURCES.txt must list download URLs`);
    assert.ok(m.brands.length > 0, `${id}: no brands`);
  }
});

test("every agent has a mark or a reason it has none", () => {
  const marked = Object.values(spec.marks).flatMap((m) => m.brands);
  for (const id of index.characters.filter((c) => c !== "agent")) {
    assert.ok(marked.includes(id) || id in spec.none, `${id}: add its official mark, or say why not under "none"`);
  }
});

test("every agent's start screen has a text colour that stands out", () => {
  const light = (hex) => {
    const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255).map((v) => (v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4));
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
  };
  for (const [id, m] of Object.entries(spec.marks)) {
    if (id === "elevenlabs") continue; // lends voices, never talks itself
    assert.ok(m.face, `${id}.face missing`);
    const [lo, hi] = [light(m.face.ink), light(m.face.surface ?? m.surface)].sort((a, b) => a - b);
    assert.ok((hi + 0.05) / (lo + 0.05) >= 4.5, `${id}: ink is too close to the surface`);
  }
});

// Windows installs Python as `python` or `py`, not `python3`.
function python() {
  for (const cmd of ["python3", "python", "py"]) {
    try {
      execFileSync(cmd, ["--version"], { stdio: "ignore" });
      return cmd;
    } catch {}
  }
  throw new Error("Python 3 not found (tried python3, python, py)");
}

test("generated PNGs and Kotlin match logos/", () => {
  execFileSync(python(), [join(ROOT, "tools/logos.py"), "--check"], { stdio: "inherit" });
});
