import { createServer, type Server } from "node:http";
import type { IncomingMessage, ServerResponse } from "node:http";
import type { AssetStore } from "./asset-store.js";
import { loadPreviewBundle, previewHtml } from "./widget.js";

/**
 * HTTP handoff for the native kits (Android phone + Wear OS, iPhone + Apple
 * Watch, desktop). They render the same animated avatar as the MCP iframe by
 * pointing their `fetchManifest`/`fetchAsset` hooks at:
 *
 *   GET /manifest          -> NodeGetCharacterManifestResult envelope (JSON)
 *   GET /assets/<relPath>  -> atlas bytes for a manifest-declared asset path
 *   GET /health            -> { ok, agentId }
 *
 * Byte-identical to what the iframe pulls over the MCP bridge — one source of
 * truth (the {@link AssetStore}) feeds every surface. CORS is open so browser
 * and on-device clients can fetch directly.
 */
export function createHandoffServer(store: AssetStore): Server {
  return createServer((req, res) => {
    void handle(req, res, store);
  });
}

async function handle(
  req: IncomingMessage,
  res: ServerResponse,
  store: AssetStore,
): Promise<void> {
  res.setHeader("Access-Control-Allow-Origin", "*");
  res.setHeader("Access-Control-Allow-Methods", "GET, OPTIONS");

  if (req.method === "OPTIONS") {
    res.statusCode = 204;
    res.end();
    return;
  }
  if (req.method !== "GET") {
    res.statusCode = 405;
    res.end("method not allowed");
    return;
  }

  const url = new URL(req.url ?? "/", "http://localhost");

  if (url.pathname === "/" || url.pathname === "/health") {
    res.setHeader("Content-Type", "application/json");
    res.end(JSON.stringify({ ok: true, agentId: store.manifest.agentId }));
    return;
  }

  // Standalone browser preview — no MCP host needed.
  if (url.pathname === "/preview") {
    res.setHeader("Content-Type", "text/html; charset=utf-8");
    res.end(previewHtml(loadPreviewBundle()));
    return;
  }

  if (url.pathname === "/manifest") {
    res.setHeader("Content-Type", "application/json");
    res.end(JSON.stringify(store.envelope()));
    return;
  }

  const assetMatch = url.pathname.match(/^\/assets\/(.+)$/);
  if (assetMatch) {
    const relPath = decodeURIComponent(assetMatch[1] ?? "");
    const asset = await store.readAsset(relPath);
    if (!asset) {
      res.statusCode = 404;
      res.end("not found");
      return;
    }
    res.setHeader("Content-Type", asset.mimeType);
    res.setHeader("Cache-Control", "public, max-age=300");
    res.end(asset.bytes);
    return;
  }

  res.statusCode = 404;
  res.end("not found");
}
