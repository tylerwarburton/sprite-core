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
import { registerAuthoringTools } from "./authoring.js";
import { avatarHtml, loadWidgetBundle, SPRITE_WIDGET_URI } from "./widget.js";

const MANIFEST_RESOURCE_URI = "sprite://manifest";
const ASSET_RESOURCE_PREFIX = "sprite://asset/";

export interface CreateServerOptions {
  /** Render target. When set, the express tool + avatar widget are exposed. */
  store?: AssetStore;
  /** Character library dir for the authoring tools (always registered). */
  libraryDir: string;
  /** Pixellab API key — gates the credit-spending authoring tools. */
  pixellabApiKey?: string;
  /** Server version advertised to the host. Defaults to the package version. */
  version?: string;
}

/**
 * Build the SpriteCore MCP server. Two capability sets, either/both active:
 *  - **Render** (when `store` is set): the `express(state, count)` tool, the
 *    avatar app iframe, and the manifest/asset resources.
 *  - **Authoring** (always): library + Pixellab character tools (create/animate/
 *    export/link) — the spend tools gate on `pixellabApiKey`.
 *
 * So you can run it to *render* a character, to *create* characters, or both.
 */
export function createSpriteCoreServer(opts: CreateServerOptions): McpServer {
  const server = new McpServer({
    name: "sprite-core",
    version: opts.version ?? "0.5.10",
  });

  if (opts.store) {
    registerRenderTools(server, opts.store);
  }
  registerAuthoringTools(server, {
    libraryDir: opts.libraryDir,
    apiKey: opts.pixellabApiKey,
  });

  return server;
}

/** Render capability: express tool + avatar widget + manifest/asset resources. */
function registerRenderTools(server: McpServer, store: AssetStore): void {
  const manifest = store.manifest;
  const states = Object.keys(manifest.stateMap);
  if (states.length === 0) {
    throw new Error(
      `manifest for agent "${manifest.agentId}" has no states; nothing to express`,
    );
  }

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
}
