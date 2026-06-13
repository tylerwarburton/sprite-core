import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import {
  registerAppResource,
  registerAppTool,
  RESOURCE_MIME_TYPE,
} from "@modelcontextprotocol/ext-apps/server";
import { z } from "zod";
import type { CharacterManifest } from "@tylerwarburton/sprite-core-schema/display";
import { manifestStates } from "./manifest-source.js";
import { SPRITE_WIDGET_URI, spriteWidgetHtml } from "./widget.js";

const MANIFEST_RESOURCE_URI = "sprite://manifest";

export interface CreateServerOptions {
  manifest: CharacterManifest;
  /** Server version advertised to the host. Defaults to the package version. */
  version?: string;
}

/**
 * Build the SpriteCore MCP server for a single character manifest.
 *
 * Exposes three primitives so any MCP Apps host (Claude, ChatGPT, VS Code,
 * Goose) can give its agent an animated pixel-art personality:
 *  - `express(state, count)` tool — the emotion signal. Its `state` enum is the
 *    manifest's own states, so the model learns the vocabulary from the tool
 *    schema (no system-prompt injection required). References the avatar
 *    widget, so calling it renders/updates the sprite in the chat.
 *  - `ui://sprite-core/avatar.html` app resource — the iframe that draws the
 *    sprite (placeholder renderer for now; client-js engine next).
 *  - `sprite-avatar` prompt — an opt-in that primes the model to drive its
 *    avatar via `express`.
 */
export function createSpriteCoreServer(opts: CreateServerOptions): McpServer {
  const { manifest } = opts;
  const states = manifestStates(manifest);
  if (states.length === 0) {
    throw new Error(
      `manifest for agent "${manifest.agentId}" has no states; nothing to express`,
    );
  }

  const server = new McpServer({
    name: "sprite-core",
    version: opts.version ?? "0.5.10",
  });

  // The avatar iframe.
  registerAppResource(
    server,
    "SpriteCore Avatar",
    SPRITE_WIDGET_URI,
    { description: `Animated pixel-art avatar for ${manifest.agentId}` },
    async () => ({
      contents: [
        {
          uri: SPRITE_WIDGET_URI,
          mimeType: RESOURCE_MIME_TYPE,
          text: spriteWidgetHtml,
        },
      ],
    }),
  );

  // The emotion signal. z.enum over the manifest's states tells the model
  // exactly which emotions exist (surfaced as a JSON-schema enum).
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

  // The manifest itself, so the widget renderer can fetch frame/animation data.
  server.registerResource(
    "character-manifest",
    MANIFEST_RESOURCE_URI,
    {
      title: "Character manifest",
      description: "Wire-shape CharacterManifest the avatar widget renders.",
      mimeType: "application/json",
    },
    async (uri) => ({
      contents: [
        {
          uri: uri.href,
          mimeType: "application/json",
          text: JSON.stringify(manifest),
        },
      ],
    }),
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
