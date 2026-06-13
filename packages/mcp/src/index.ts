#!/usr/bin/env node
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { loadManifestFromFile } from "./manifest-source.js";
import { createSpriteCoreServer } from "./server.js";

/**
 * SpriteCore MCP server entry. Loads one CharacterManifest (from
 * `SPRITE_CORE_MANIFEST` env or the first CLI arg) and serves it over stdio so
 * any MCP Apps host can render an animated avatar driven by the `express` tool.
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

  const manifest = await loadManifestFromFile(manifestPath);
  const server = createSpriteCoreServer({ manifest });
  const transport = new StdioServerTransport();
  await server.connect(transport);
}

main().catch((err: unknown) => {
  const message = err instanceof Error ? err.message : String(err);
  process.stderr.write(`SpriteCore MCP failed to start: ${message}\n`);
  process.exit(1);
});
