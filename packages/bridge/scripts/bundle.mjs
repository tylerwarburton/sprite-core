// Builds the published `opencoms` package: the CLI and library as ESM, with
// the workspace relay (@opencoms/relay) bundled in so only one package is
// published. npm dependencies stay external and are installed by npm.
import { build } from "esbuild";
import { cpSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync } from "node:fs";

const pkg = JSON.parse(readFileSync(new URL("../package.json", import.meta.url), "utf8"));
const external = Object.keys(pkg.dependencies ?? {});
rmSync(new URL("../dist", import.meta.url), { recursive: true, force: true });

await build({
  entryPoints: { cli: "src/cli.ts", index: "src/index.ts" },
  outdir: "dist",
  bundle: true,
  splitting: true,
  format: "esm",
  platform: "node",
  target: "node22",
  external,
  // qrcode-terminal is CommonJS; give bundled code a require() for Node builtins
  banner: { js: 'import { createRequire as __cr } from "node:module"; const require = __cr(import.meta.url);' },
  logLevel: "info",
});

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
