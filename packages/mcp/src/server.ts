import path from "node:path";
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
import { AssetStore } from "./asset-store.js";
import {
  registerAuthoringTools,
  type ActiveCharacter,
} from "./authoring.js";
import { loadManifestFromFile } from "./manifest-source.js";
import { avatarHtml, loadWidgetBundle, SPRITE_WIDGET_URI } from "./widget.js";

const MANIFEST_RESOURCE_URI = "sprite://manifest";
const ASSET_RESOURCE_PREFIX = "sprite://asset/";

export interface CreateServerOptions {
  /** Initial render target (e.g. SPRITE_CORE_MANIFEST). Optional. */
  store?: AssetStore;
  /** Character library dir (authoring tools + use_character resolve here). */
  libraryDir: string;
  /** Pixellab API key — gates the credit-spending authoring tools. */
  pixellabApiKey?: string;
  /** Server version advertised to the host. Defaults to the package version. */
  version?: string;
}

/**
 * Build the SpriteCore MCP server. One unified server:
 *  - **Render** (always): the `express` tool + avatar iframe + manifest/asset
 *    resources read a *mutable active character*. `use_character` (and the
 *    initial `store`) sets it, so a freshly-created character can be rendered in
 *    the same session — no restart.
 *  - **Authoring** (always): library tools; Pixellab create/animate/export
 *    register only when `pixellabApiKey` is set.
 */
export function createSpriteCoreServer(opts: CreateServerOptions): McpServer {
  const server = new McpServer({
    name: "sprite-core",
    version: opts.version ?? "0.5.10",
  });

  const active: ActiveCharacter = { store: opts.store ?? null };

  const loadCharacter = async (id: string): Promise<AssetStore> => {
    const manifestPath = path.join(opts.libraryDir, id, `${id}.atlas.json`);
    const manifest = await loadManifestFromFile(manifestPath, opts.libraryDir);
    const store = new AssetStore(manifest, opts.libraryDir);
    active.store = store;
    return store;
  };

  registerRenderTools(server, active);
  registerAuthoringTools(server, {
    libraryDir: opts.libraryDir,
    apiKey: opts.pixellabApiKey,
    active,
    loadCharacter,
  });

  return server;
}

/** Render capability: express tool + avatar widget + manifest/asset resources. */
function registerRenderTools(server: McpServer, active: ActiveCharacter): void {
  const widgetHtml = avatarHtml(loadWidgetBundle());
  registerAppResource(
    server,
    "SpriteCore Avatar",
    SPRITE_WIDGET_URI,
    { description: "Animated pixel-art avatar" },
    async () => ({
      contents: [
        { uri: SPRITE_WIDGET_URI, mimeType: RESOURCE_MIME_TYPE, text: widgetHtml },
      ],
    }),
  );

  // State is a free string (the active character varies); the sprite-avatar
  // prompt + list_characters surface the current character's valid states.
  registerAppTool(
    server,
    "express",
    {
      title: "Express emotion",
      description:
        `Set the active avatar's emotion so the on-screen sprite reflects how ` +
        `you feel. Call this whenever your emotional state changes. Use the ` +
        `sprite-avatar prompt or list_characters to see the active character's ` +
        `states. Optional \`count\` repeats a short animation.`,
      inputSchema: {
        state: z.string(),
        count: z.number().int().positive().max(20).optional(),
      },
      _meta: { ui: { resourceUri: SPRITE_WIDGET_URI } },
    },
    async ({ state, count }) => {
      const store = active.store;
      if (!store) {
        return {
          structuredContent: { active: false },
          content: [
            {
              type: "text",
              text: "No active character. Call use_character(id) or create one first.",
            },
          ],
        };
      }
      return {
        structuredContent: {
          state,
          count: count ?? 1,
          agentId: store.manifest.agentId,
          revision: store.revision,
        },
        content: [
          { type: "text", text: `avatar → ${state}${count ? ` ×${count}` : ""}` },
        ],
      };
    },
  );

  server.registerResource(
    "character-manifest",
    MANIFEST_RESOURCE_URI,
    {
      title: "Character manifest",
      description: "Active character's render-ready envelope.",
      mimeType: "application/json",
    },
    async (uri) => {
      const store = active.store;
      if (!store) {
        throw new Error("no active character");
      }
      return {
        contents: [
          {
            uri: uri.href,
            mimeType: "application/json",
            text: JSON.stringify(store.envelope()),
          },
        ],
      };
    },
  );

  server.registerResource(
    "character-asset",
    new ResourceTemplate(`${ASSET_RESOURCE_PREFIX}{ref}`, { list: undefined }),
    { title: "Character atlas asset", description: "Active character atlas bytes." },
    async (uri, variables) => {
      const store = active.store;
      if (!store) {
        throw new Error("no active character");
      }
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

  // Opt-in personality prompt — reads the active character's states at call time.
  server.registerPrompt(
    "sprite-avatar",
    {
      title: "Enable sprite avatar personality",
      description:
        "Prime the agent to drive its animated avatar through the express tool.",
    },
    () => {
      const store = active.store;
      const states = store ? Object.keys(store.manifest.stateMap) : [];
      const guidance =
        states.length > 0
          ? `with one of these states: ${states.join(", ")}`
          : "(call list_characters / use_character to pick a character and see its states)";
      return {
        messages: [
          {
            role: "user",
            content: {
              type: "text",
              text:
                `You have an animated pixel-art avatar on screen. Call the ` +
                `\`express\` tool whenever your mood changes, ${guidance}. Use ` +
                `the optional \`count\` to repeat a brief animation. Keep ` +
                `expressing naturally as you talk.`,
            },
          },
        ],
      };
    },
  );
}
