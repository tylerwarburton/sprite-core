// Builds the published `opencoms` package: the CLI and library as ESM, with
// everything they need bundled in. The package has no dependencies on purpose:
// it updates itself, and its signature must cover every byte that will run
// (src/update/release.ts).
import { build } from "esbuild";
import { cpSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";

const pkg = JSON.parse(readFileSync(new URL("../package.json", import.meta.url), "utf8"));
if (Object.keys(pkg.dependencies ?? {}).length) throw new Error("opencoms must not have dependencies: add them to devDependencies, they get bundled");
rmSync(new URL("../dist", import.meta.url), { recursive: true, force: true });

const { metafile } = await build({
  metafile: true,
  // optional native speed-ups of ws; it works without them
  external: ["bufferutil", "utf-8-validate"],
  entryPoints: { cli: "src/cli.ts", index: "src/index.ts" },
  outdir: "dist",
  bundle: true,
  splitting: true,
  format: "esm",
  platform: "node",
  target: "node22",
  // Its main file loads its own parts in a way that can't be bundled; this is the same code as modules.
  alias: { "jsonc-parser": "jsonc-parser/lib/esm/main.js" },
  // qrcode-terminal is CommonJS; give bundled code a require() for Node builtins
  banner: { js: 'import { createRequire as __cr } from "node:module"; const require = __cr(import.meta.url);' },
  logLevel: "info",
});

// The licenses of what got bundled have to travel with it.
const bundled = new Map();
for (const file of Object.keys(metafile.inputs)) {
  const at = file.match(/^(.*node_modules\/((?:@[^/]+\/)?[^/]+))\//);
  if (!at || bundled.has(at[1])) continue;
  const p = JSON.parse(readFileSync(join(at[1], "package.json"), "utf8"));
  const name = readdirSync(at[1]).find((f) => /^(licen[sc]e|copying)/i.test(f));
  const text = name ? readFileSync(join(at[1], name), "utf8").trim() : `License: ${p.license ?? "see package"}`;
  bundled.set(at[1], `${p.name} ${p.version}\n\n${text}\n`);
}
writeFileSync("dist/THIRD_PARTY_LICENSES.txt", [...new Set(bundled.values())].sort().join(`\n${"-".repeat(70)}\n\n`));

// Ship the agents' character files (reply style, emotions) so `npx opencoms`
// gives short watch-sized replies outside the repo too. JSON only, no art.
const chars = new URL("../../../characters/", import.meta.url);
for (const id of readdirSync(chars)) {
  const f = new URL(`${id}/character.json`, chars);
  if (!existsSync(f)) continue;
  const out = new URL(`../dist/characters/${id}/`, import.meta.url);
  mkdirSync(out, { recursive: true });
  cpSync(f, new URL("character.json", out));
}
