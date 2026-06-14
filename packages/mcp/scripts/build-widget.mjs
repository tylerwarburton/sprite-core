import { build } from "esbuild";
import { fileURLToPath } from "node:url";

// Bundle the iframe widget (engine + App bridge) into a single browser module
// that the server inlines into the app-resource HTML.
const root = fileURLToPath(new URL("..", import.meta.url));

const common = {
  bundle: true,
  format: "esm",
  platform: "browser",
  target: "es2022",
  minify: true,
  sourcemap: false,
  legalComments: "none",
};

await build({
  ...common,
  entryPoints: [`${root}/widget/avatar.ts`],
  outfile: `${root}/ui-dist/avatar.js`,
});

await build({
  ...common,
  entryPoints: [`${root}/widget/preview.ts`],
  outfile: `${root}/ui-dist/preview.js`,
});

process.stdout.write("built ui-dist/avatar.js + preview.js\n");
