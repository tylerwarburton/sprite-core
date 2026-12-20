// Vendor marks: only files whose owner allows this use, each with its source and terms recorded.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, existsSync } from "node:fs";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";
import { execFileSync } from "node:child_process";

const ROOT = join(dirname(fileURLToPath(import.meta.url)), "..");
const spec = JSON.parse(readFileSync(join(ROOT, "logos/logos.json"), "utf8"));
const index = JSON.parse(readFileSync(join(ROOT, "index.json"), "utf8"));

test("every mark records owner, source, terms and the rule that allows it", () => {
  for (const [id, m] of Object.entries(spec.marks)) {
    for (const k of ["file", "owner", "source", "terms", "allows", "surface"]) assert.ok(m[k], `${id}.${k} missing`);
    assert.match(m.terms, /^https:\/\//, `${id}.terms must be a link`);
    assert.ok(existsSync(join(ROOT, "logos", m.file)), `${id}: ${m.file} missing`);
    assert.ok(m.brands.length > 0, `${id}: no brands`);
  }
});

test("a brand is either shown with a mark or listed as pending, never both", () => {
  const marked = Object.values(spec.marks).flatMap((m) => m.brands);
  for (const b of marked) assert.ok(!(b in spec.pending), `${b} is marked and pending`);
  for (const id of index.characters.filter((c) => c !== "agent")) {
    assert.ok(marked.includes(id) || id in spec.pending, `${id}: add a mark with its terms, or a pending note`);
  }
});

test("BrandMarks.kt matches logos/", () => {
  execFileSync("python3", [join(ROOT, "tools/logos.py"), "--check"], { stdio: "inherit" });
});
