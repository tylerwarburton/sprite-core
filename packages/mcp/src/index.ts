#!/usr/bin/env node
import path from "node:path";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { AssetStore } from "./asset-store.js";
import { createHandoffServer } from "./http-server.js";
import { resolveLibraryDir } from "./library.js";
import { loadManifestFromFile } from "./manifest-source.js";
import { createSpriteCoreServer } from "./server.js";

/**
 * SpriteCore MCP server entry. Two capability sets, either/both active:
 *  - **Render:** set `SPRITE_CORE_MANIFEST` (env or first CLI arg) to a manifest
 *    or Pixellab atlas.json → exposes the `express` tool + avatar widget. Set
 *    `SPRITE_CORE_HTTP_PORT` to also serve the native-kit HTTP handoff. Atlas
 *    files resolve under `SPRITE_CORE_ASSETS` (default: the manifest's dir).
 *  - **Authoring:** always on. `SPRITE_CORE_LIBRARY` sets the character library
 *    (default `~/.sprite-core/characters`); `PIXELLAB_API_KEY` enables the
 *    create/animate/export tools.
 *
 * Run it to render a character, to create characters, or both.
 */
async function main(): Promise<void> {
  const manifestPath =
    process.env.SPRITE_CORE_MANIFEST ?? process.argv[2] ?? "";
  const libraryDir = resolveLibraryDir();
  const pixellabApiKey = process.env.PIXELLAB_API_KEY?.trim() || undefined;

  let store: AssetStore | undefined;
  if (manifestPath) {
    const assetsDir =
      process.env.SPRITE_CORE_ASSETS ?? path.dirname(path.resolve(manifestPath));
    const manifest = await loadManifestFromFile(manifestPath, assetsDir);
    store = new AssetStore(manifest, assetsDir);

    // Optional HTTP handoff for the native phone/wearable/iPhone kits.
    const httpPort = Number.parseInt(process.env.SPRITE_CORE_HTTP_PORT ?? "", 10);
    if (Number.isInteger(httpPort) && httpPort > 0) {
      createHandoffServer(store).listen(httpPort, () => {
        process.stderr.write(
          `SpriteCore handoff HTTP listening on :${httpPort} (/manifest, /assets/*)\n`,
        );
      });
    }
  }

  process.stderr.write(
    `SpriteCore MCP: render=${store ? "on" : "off"} authoring=on ` +
      `(library ${libraryDir}, pixellab ${pixellabApiKey ? "configured" : "not configured"})\n`,
  );

  const server = createSpriteCoreServer({ store, libraryDir, pixellabApiKey });
  const transport = new StdioServerTransport();
  await server.connect(transport);
}

main().catch((err: unknown) => {
  const message = err instanceof Error ? err.message : String(err);
  process.stderr.write(`SpriteCore MCP failed to start: ${message}\n`);
  process.exit(1);
});
