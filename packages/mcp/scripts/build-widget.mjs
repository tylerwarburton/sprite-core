import { build } from "esbuild";
import { fileURLToPath } from "node:url";

// Bundle the iframe widget (engine + App bridge) into a single browser module
// that the server inlines into the app-resource HTML.
const root = fileURLToPath(new URL("..", import.meta.url));

await build({
  entryPoints: [`${root}/widget/avatar.ts`],
  outfile: `${root}/ui-dist/avatar.js`,
  bundle: true,
  format: "esm",
  platform: "browser",
  target: "es2022",
  minify: true,
  sourcemap: false,
  legalComments: "none",
});

process.stdout.write("built ui-dist/avatar.js\n");
