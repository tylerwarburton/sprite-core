import type { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { listCharacters } from "./library.js";

export interface AuthoringOptions {
  /** Character library directory. */
  libraryDir: string;
  /** Pixellab API key — when absent, the credit-spending tools stay hidden. */
  apiKey?: string;
}

/**
 * Register the character-authoring tools. The read-only library tools are
 * always available; the Pixellab create/animate/export tools (which spend
 * credits) register only when an API key is configured — added in later phases.
 */
export function registerAuthoringTools(
  server: McpServer,
  opts: AuthoringOptions,
): void {
  server.registerTool(
    "pixellab_status",
    {
      title: "SpriteCore authoring status",
      description:
        "Report whether Pixellab character creation is configured and where the character library lives. No cost.",
    },
    async () => {
      const characters = await listCharacters(opts.libraryDir);
      const status = {
        pixellabConfigured: Boolean(opts.apiKey),
        library: opts.libraryDir,
        characterCount: characters.length,
      };
      return {
        structuredContent: status,
        content: [{ type: "text", text: JSON.stringify(status) }],
      };
    },
  );

  server.registerTool(
    "list_characters",
    {
      title: "List characters",
      description:
        "List avatar characters in the SpriteCore library — id, display name, emotion states, and linked agents. No cost.",
    },
    async () => {
      const characters = await listCharacters(opts.libraryDir);
      return {
        structuredContent: { characters },
        content: [
          {
            type: "text",
            text:
              characters.length === 0
                ? "No characters in the library yet."
                : characters
                    .map(
                      (c) =>
                        `${c.name} (${c.id}) — ${c.states.length} states${
                          c.linkedAgents.length
                            ? `, linked: ${c.linkedAgents.join(", ")}`
                            : ""
                        }`,
                    )
                    .join("\n"),
          },
        ],
      };
    },
  );

  // create_character / animate_character / export_character / link_character
  // register here when opts.apiKey is set — Phases 2-4.
  void opts.apiKey;
}
