#!/usr/bin/env node
/**
 * End-to-end smoke test for the SpriteCore MCP server, run through a real MCP
 * client over stdio — the same handshake every host (Claude, Codex, VS Code,
 * Goose, OpenClaw) performs. Exercises both capability sets plus the HTTP
 * handoff the native kits use.
 *
 *   node packages/mcp/scripts/smoke.mjs [manifestPath]
 *
 * Defaults to `avatars/ginger/ginger.atlas.json`. Exits non-zero on failure.
 */
import { spawn } from "node:child_process";
import path from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";

const here = path.dirname(fileURLToPath(import.meta.url));
const pkgDir = path.resolve(here, "..");
const repoRoot = path.resolve(pkgDir, "../..");
const entry = path.join(pkgDir, "dist", "index.js");
const manifestPath = path.resolve(
  process.argv[2] ?? path.join(repoRoot, "avatars", "ginger", "ginger.atlas.json"),
);
const httpPort = Number(process.env.SMOKE_HTTP_PORT ?? 8787);

let failures = 0;
function check(label, ok, detail = "") {
  const mark = ok ? "PASS" : "FAIL";
  if (!ok) failures++;
  console.log(`  [${mark}] ${label}${detail ? ` — ${detail}` : ""}`);
}
function section(name) {
  console.log(`\n${name}`);
}

const transport = new StdioClientTransport({
  command: process.execPath,
  args: [entry],
  env: {
    ...process.env,
    SPRITE_CORE_MANIFEST: manifestPath,
    SPRITE_CORE_HTTP_PORT: String(httpPort),
  },
  stderr: "pipe",
});

const client = new Client({ name: "sprite-core-smoke", version: "1.0.0" });

try {
  await client.connect(transport);
  transport.stderr?.on("data", (b) => process.stderr.write(`  [server] ${b}`));

  section("1. Handshake");
  const info = client.getServerVersion();
  check("initialize", Boolean(info?.name), `${info?.name} v${info?.version}`);
  const caps = client.getServerCapabilities();
  check("advertises tools", Boolean(caps?.tools));
  check("advertises resources", Boolean(caps?.resources));
  check("advertises prompts", Boolean(caps?.prompts));

  section("2. Tool surface");
  const { tools } = await client.listTools();
  const names = tools.map((t) => t.name).sort();
  check("tools/list", tools.length > 0, names.join(", "));
  check("render: express", names.includes("express"));
  for (const t of ["list_characters", "use_character", "link_character", "pixellab_status"]) {
    check(`authoring: ${t}`, names.includes(t));
  }
  const express = tools.find((t) => t.name === "express");
  check(
    "express declares a UI resource",
    Boolean(express?._meta?.ui?.resourceUri),
    String(express?._meta?.ui?.resourceUri ?? "missing"),
  );

  section("3. Resources");
  const { resources } = await client.listResources();
  const uris = resources.map((r) => r.uri);
  check("resources/list", resources.length > 0, uris.join(", "));

  const manifestRes = await client.readResource({ uri: "sprite://manifest" });
  const envelope = JSON.parse(manifestRes.contents[0].text);
  const states = Object.keys(envelope.manifest.stateMap ?? {});
  check(
    "read sprite://manifest",
    Boolean(envelope.manifest?.agentId) && states.length > 0,
    `agentId=${envelope.manifest.agentId} rev=${envelope.revision} states=${states.join("/")}`,
  );

  const refKeys = Object.keys(envelope.manifest.assets?.refs ?? {});
  check("manifest declares asset refs", refKeys.length > 0, refKeys.join(", "));
  const assetRes = await client.readResource({
    uri: `sprite://asset/${encodeURIComponent(refKeys[0])}`,
  });
  const blob = assetRes.contents[0];
  const bytes = Buffer.from(blob.blob ?? "", "base64");
  check(
    `read sprite://asset/${refKeys[0]}`,
    bytes.length > 0,
    `${blob.mimeType}, ${bytes.length} bytes`,
  );

  const widgetUri = express?._meta?.ui?.resourceUri;
  const widget = await client.readResource({ uri: widgetUri });
  const html = widget.contents[0].text ?? "";
  check(
    "read widget resource",
    html.includes("<") && html.length > 1000,
    `${widget.contents[0].mimeType}, ${html.length} chars`,
  );
  check("widget bundles the render engine", /sprite|avatar/i.test(html));

  section("4. Prompts");
  const { prompts } = await client.listPrompts();
  check(
    "prompts/list",
    prompts.some((p) => p.name === "sprite-avatar"),
    prompts.map((p) => p.name).join(", "),
  );
  const prompt = await client.getPrompt({ name: "sprite-avatar" });
  const promptText = prompt.messages[0].content.text;
  check(
    "sprite-avatar names the live states",
    states.every((s) => promptText.includes(s)),
    promptText.slice(0, 90) + "…",
  );

  section("5. express (the emotion signal)");
  const first = states[0];
  const res = await client.callTool({
    name: "express",
    arguments: { state: first, count: 2 },
  });
  check(
    `express(${first}, 2)`,
    res.structuredContent?.state === first && res.structuredContent?.count === 2,
    JSON.stringify(res.structuredContent),
  );
  check(
    "express echoes the active character",
    res.structuredContent?.agentId === envelope.manifest.agentId,
  );

  section("6. Authoring tools");
  const status = await client.callTool({ name: "pixellab_status", arguments: {} });
  check(
    "pixellab_status",
    Boolean(status.content?.[0]?.text ?? status.structuredContent),
    JSON.stringify(status.structuredContent ?? status.content?.[0]?.text).slice(0, 120),
  );
  const chars = await client.callTool({ name: "list_characters", arguments: {} });
  check(
    "list_characters",
    !chars.isError,
    JSON.stringify(chars.structuredContent ?? chars.content?.[0]?.text).slice(0, 120),
  );

  section("7. HTTP handoff (phone / wearable / iOS kits)");
  const base = `http://127.0.0.1:${httpPort}`;
  const health = await fetch(`${base}/health`).then((r) => r.json());
  check("GET /health", health.ok === true, JSON.stringify(health));
  const httpEnvelope = await fetch(`${base}/manifest`).then((r) => r.json());
  check(
    "GET /manifest matches the MCP envelope",
    JSON.stringify(httpEnvelope) === JSON.stringify(envelope),
  );
  const relPath = envelope.manifest.assets.refs[refKeys[0]];
  const assetResp = await fetch(`${base}/assets/${relPath}`);
  const httpBytes = Buffer.from(await assetResp.arrayBuffer());
  check(
    `GET /assets/${relPath} is byte-identical to the MCP resource`,
    httpBytes.equals(bytes),
    `${assetResp.headers.get("content-type")}, ${httpBytes.length} bytes`,
  );
  check(
    "CORS open for browser/native clients",
    assetResp.headers.get("access-control-allow-origin") === "*",
  );
  const missing = await fetch(`${base}/assets/../secret`);
  check("path traversal rejected", missing.status >= 400, `status ${missing.status}`);
} catch (err) {
  failures++;
  console.error(`\nFATAL: ${err?.stack ?? err}`);
} finally {
  await client.close().catch(() => {});
}

console.log(
  failures === 0
    ? "\nAll checks passed — server is host-ready.\n"
    : `\n${failures} check(s) failed.\n`,
);
process.exit(failures === 0 ? 0 : 1);
