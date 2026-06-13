import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";

export const SPRITE_WIDGET_URI = "ui://sprite-core/avatar.html";

/**
 * The esbuild bundle of `widget/avatar.ts` (engine + App bridge), produced by
 * `pnpm --filter @tylerwarburton/sprite-core-mcp build` into `ui-dist/`. Loaded
 * once at server start and inlined into the app-resource HTML.
 */
export function loadWidgetBundle(): string {
  const bundleUrl = new URL("../ui-dist/avatar.js", import.meta.url);
  try {
    return readFileSync(fileURLToPath(bundleUrl), "utf-8");
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    throw new Error(
      `avatar widget bundle missing (${message}). Run the package build to ` +
        `produce ui-dist/avatar.js before starting the server.`,
    );
  }
}

/** Assemble the self-contained app-resource HTML with the bundle inlined. */
export function avatarHtml(bundleJs: string): string {
  return `<!doctype html>
<html lang="en">
  <head>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1" />
    <title>SpriteCore Avatar</title>
    <style>
      :root { color-scheme: light dark; }
      html, body { margin: 0; height: 100%; }
      body {
        display: grid;
        place-items: center;
        min-height: 200px;
        font: 500 12px/1.4 system-ui, sans-serif;
      }
      .wrap { display: grid; place-items: center; gap: 6px; }
      /* Intrinsic backing-store resolution is set as canvas attributes; CSS
         scales it up with crisp nearest-neighbour for pixel art. */
      #avatar {
        width: 160px;
        height: 160px;
        image-rendering: pixelated;
      }
      #status { opacity: 0.55; text-transform: lowercase; letter-spacing: 0.04em; }
    </style>
  </head>
  <body>
    <div class="wrap">
      <canvas id="avatar" width="64" height="64"></canvas>
      <div id="status">connecting…</div>
    </div>
    <script type="module">${bundleJs}</script>
  </body>
</html>
`;
}
