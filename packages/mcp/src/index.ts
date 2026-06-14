#!/usr/bin/env node
import path from "node:path";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { AssetStore } from "./asset-store.js";
import { createHandoffServer } from "./http-server.js";
import { loadManifestFromFile } from "./manifest-source.js";
import { createSpriteCoreServer } from "./server.js";

/**
 * SpriteCore MCP server entry. Loads one CharacterManifest (from
 * `SPRITE_CORE_MANIFEST` env or the first CLI arg) and serves it over stdio so
 * any MCP Apps host can render an animated avatar driven by the `express` tool.
 *
 * Set `SPRITE_CORE_HTTP_PORT` to also expose the HTTP handoff so the phone /
 * wearable / iPhone kits can render the same avatar. Atlas files resolve under
 * `SPRITE_CORE_ASSETS` (defaults to the manifest's directory).
 */
async function main(): Promise<void> {
  const manifestPath =
    process.env.SPRITE_CORE_MANIFEST ?? process.argv[2] ?? "";
  if (!manifestPath) {
    process.stderr.write(
      "SpriteCore MCP: set SPRITE_CORE_MANIFEST or pass a manifest path as the first argument.\n",
    );
    process.exit(1);
  }

  const assetsDir =
    process.env.SPRITE_CORE_ASSETS ?? path.dirname(path.resolve(manifestPath));
  const manifest = await loadManifestFromFile(manifestPath, assetsDir);
  const store = new AssetStore(manifest, assetsDir);

  // Optional HTTP handoff for the native phone/wearable/iPhone kits.
  const httpPort = Number.parseInt(process.env.SPRITE_CORE_HTTP_PORT ?? "", 10);
  if (Number.isInteger(httpPort) && httpPort > 0) {
    createHandoffServer(store).listen(httpPort, () => {
      process.stderr.write(
        `SpriteCore handoff HTTP listening on :${httpPort} (/manifest, /assets/*)\n`,
      );
    });
  }

  const server = createSpriteCoreServer({ store });
  const transport = new StdioServerTransport();
  await server.connect(transport);
}

main().catch((err: unknown) => {
  const message = err instanceof Error ? err.message : String(err);
  process.stderr.write(`SpriteCore MCP failed to start: ${message}\n`);
  process.exit(1);
});
