import {
  McpServer,
  ResourceTemplate,
} from "@modelcontextprotocol/sdk/server/mcp.js";
import {
  registerAppResource,
  registerAppTool,
  RESOURCE_MIME_TYPE,
} from "@modelcontextprotocol/ext-apps/server";
import { z } from "zod";
import type { AssetStore } from "./asset-store.js";
import { avatarHtml, loadWidgetBundle, SPRITE_WIDGET_URI } from "./widget.js";

const MANIFEST_RESOURCE_URI = "sprite://manifest";
const ASSET_RESOURCE_PREFIX = "sprite://asset/";

export interface CreateServerOptions {
  store: AssetStore;
  /** Server version advertised to the host. Defaults to the package version. */
  version?: string;
}

/**
 * Build the SpriteCore MCP server for one character.
 *
 * Primitives exposed to any MCP Apps host (Claude, ChatGPT, VS Code, Goose):
 *  - `express(state, count)` tool — the emotion signal. Its `state` enum is the
 *    manifest's own states, so the model learns the vocabulary from the tool
 *    schema. References the avatar widget, so calling it animates the sprite.
 *  - `ui://sprite-core/avatar.html` app resource — the iframe that runs the
 *    client-js engine and swaps animation on each `express` result.
 *  - `sprite://manifest` + `sprite://asset/{ref}` resources — the render-ready
 *    envelope + atlas bytes the widget pulls over the bridge (byte-identical to
 *    what the phone/wearable/iPhone kits fetch over the HTTP handoff).
 *  - `sprite-avatar` prompt — an opt-in that primes the model to drive its
 *    avatar via `express`.
 */
export function createSpriteCoreServer(opts: CreateServerOptions): McpServer {
  const { store } = opts;
  const manifest = store.manifest;
  const states = Object.keys(manifest.stateMap);
  if (states.length === 0) {
    throw new Error(
      `manifest for agent "${manifest.agentId}" has no states; nothing to express`,
    );
  }

  const server = new McpServer({
    name: "sprite-core",
    version: opts.version ?? "0.5.10",
  });

  // The avatar iframe (engine + App bridge inlined).
  const widgetHtml = avatarHtml(loadWidgetBundle());
  registerAppResource(
    server,
    "SpriteCore Avatar",
    SPRITE_WIDGET_URI,
    { description: `Animated pixel-art avatar for ${manifest.agentId}` },
    async () => ({
      contents: [
        { uri: SPRITE_WIDGET_URI, mimeType: RESOURCE_MIME_TYPE, text: widgetHtml },
      ],
    }),
  );

  // The emotion signal. z.enum over the manifest's states surfaces the exact
  // vocabulary to the model as a JSON-schema enum.
  const stateSchema = z.enum(states as [string, ...string[]]);
  registerAppTool(
    server,
    "express",
    {
      title: "Express emotion",
      description:
        `Set the agent's avatar emotion so the on-screen sprite reflects how ` +
        `you feel. Call this whenever your emotional state changes. Available ` +
        `states: ${states.join(", ")}. Optional \`count\` repeats a short ` +
        `animation (e.g. a double wink).`,
      inputSchema: {
        state: stateSchema,
        count: z.number().int().positive().max(20).optional(),
      },
      _meta: { ui: { resourceUri: SPRITE_WIDGET_URI } },
    },
    async ({ state, count }) => ({
      structuredContent: {
        state,
        count: count ?? 1,
        agentId: manifest.agentId,
      },
      content: [
        { type: "text", text: `avatar → ${state}${count ? ` ×${count}` : ""}` },
      ],
    }),
  );

  // Render-ready envelope for the widget.
  server.registerResource(
    "character-manifest",
    MANIFEST_RESOURCE_URI,
    {
      title: "Character manifest",
      description: "Render-ready CharacterManifest envelope the avatar renders.",
      mimeType: "application/json",
    },
    async (uri) => ({
      contents: [
        {
          uri: uri.href,
          mimeType: "application/json",
          text: JSON.stringify(store.envelope()),
        },
      ],
    }),
  );

  // Atlas bytes, one resource per asset ref key (base64 blob). Keyed by the
  // slash-free ref key (not the relative path) so it survives URI-template
  // matching.
  server.registerResource(
    "character-asset",
    new ResourceTemplate(`${ASSET_RESOURCE_PREFIX}{ref}`, { list: undefined }),
    { title: "Character atlas asset", description: "Atlas image bytes." },
    async (uri, variables) => {
      const raw = variables.ref;
      const refKey = decodeURIComponent(
        Array.isArray(raw) ? (raw[0] ?? "") : (raw ?? ""),
      );
      const asset = await store.readByRef(refKey);
      if (!asset) {
        throw new Error(`unknown asset ref: ${refKey}`);
      }
      return {
        contents: [
          {
            uri: uri.href,
            mimeType: asset.mimeType,
            blob: asset.bytes.toString("base64"),
          },
        ],
      };
    },
  );

  // Opt-in personality prompt.
  server.registerPrompt(
    "sprite-avatar",
    {
      title: "Enable sprite avatar personality",
      description:
        "Prime the agent to drive its animated avatar through the express tool.",
    },
    () => ({
      messages: [
        {
          role: "user",
          content: {
            type: "text",
            text:
              `You have an animated pixel-art avatar on screen. Call the ` +
              `\`express\` tool whenever your mood changes, with one of these ` +
              `states: ${states.join(", ")}. Use the optional \`count\` to ` +
              `repeat a brief animation. Keep expressing naturally as you talk.`,
          },
        },
      ],
    }),
  );

  return server;
}
