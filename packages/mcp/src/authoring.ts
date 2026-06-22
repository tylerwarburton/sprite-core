import type { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { PixellabBridge } from "@tylerwarburton/sprite-core-pixellab";
import { runExport } from "@tylerwarburton/sprite-core-pixellab/export";
import { z } from "zod";
import type { AssetStore } from "./asset-store.js";
import { listCharacters } from "./library.js";
import { linkAgent, readMeta, slugify, writeMeta } from "./library-write.js";

/** The render server's mutable active character (shared with server.ts). */
export interface ActiveCharacter {
  store: AssetStore | null;
}
export type LoadCharacter = (id: string) => Promise<AssetStore>;

export interface AuthoringOptions {
  /** Character library directory. */
  libraryDir: string;
  /** Pixellab API key — when absent, the credit-spending tools stay hidden. */
  apiKey?: string;
  /** Shared active-character holder so use_character can hot-swap the render. */
  active: ActiveCharacter;
  /** Load a library character into the active render target. */
  loadCharacter: LoadCharacter;
}

const CREATE_IMAGE_SIZE = { width: 96, height: 96 };

function textResult(structured: Record<string, unknown>, text: string) {
  return { structuredContent: structured, content: [{ type: "text" as const, text }] };
}

/**
 * Register the character-authoring tools. The read-only library tools are
 * always available; the Pixellab create/animate/export tools (which spend
 * credits) register only when an API key is configured.
 */
export function registerAuthoringTools(
  server: McpServer,
  opts: AuthoringOptions,
): void {
  const { libraryDir, apiKey } = opts;

  // ---- always-on, no spend ----

  server.registerTool(
    "pixellab_status",
    {
      title: "SpriteCore authoring status",
      description:
        "Report whether Pixellab character creation is configured and where the character library lives. No cost.",
    },
    async () => {
      const characters = await listCharacters(libraryDir);
      return textResult(
        {
          pixellabConfigured: Boolean(apiKey),
          library: libraryDir,
          characterCount: characters.length,
        },
        `Pixellab ${apiKey ? "configured" : "NOT configured"} · library ${libraryDir} · ${characters.length} characters`,
      );
    },
  );

  server.registerTool(
    "list_characters",
    {
      title: "List characters",
      description:
        "List avatar characters in the SpriteCore library — id, name, emotion states, linked agents. No cost.",
    },
    async () => {
      const characters = await listCharacters(libraryDir);
      return textResult(
        { characters },
        characters.length === 0
          ? "No characters in the library yet."
          : characters
              .map(
                (c) =>
                  `${c.name} (${c.id}) — ${c.states.length} states${c.linkedAgents.length ? `, linked: ${c.linkedAgents.join(", ")}` : ""}`,
              )
              .join("\n"),
      );
    },
  );

  server.registerTool(
    "link_character",
    {
      title: "Link character to an agent",
      description:
        "Attach a library character to an agent id (recorded in the library only — never edits any gateway config). No cost.",
      inputSchema: { id: z.string(), agentId: z.string() },
    },
    async ({ id, agentId }) => {
      const meta = await readMeta(libraryDir, id);
      if (!meta) {
        return textResult({ error: "unknown-character", id }, `No character "${id}" in the library.`);
      }
      await linkAgent(libraryDir, id, agentId);
      return textResult({ id, agentId, linked: true }, `Linked "${id}" to agent "${agentId}".`);
    },
  );

  server.registerTool(
    "use_character",
    {
      title: "Use character (set render target)",
      description:
        "Make a library character the active avatar — the express tool + on-screen widget render it from now on. No cost.",
      inputSchema: { id: z.string() },
    },
    async ({ id }) => {
      try {
        await opts.loadCharacter(id);
      } catch (err) {
        const m = err instanceof Error ? err.message : String(err);
        return textResult({ error: m, id }, `Could not load "${id}": ${m}`);
      }
      return textResult(
        { id, active: true },
        `Now rendering "${id}". Call express(state) to animate it.`,
      );
    },
  );

  if (!apiKey) {
    return; // create/animate/export need an API key
  }

  // ---- credit-spending Pixellab tools ----

  const bridge = new PixellabBridge();

  server.registerTool(
    "create_character",
    {
      title: "Create character (Pixellab)",
      description:
        "Create a new 4-direction pixel-art character on Pixellab from a name + description. SPENDS CREDITS. Returns a characterId + jobId; poll get_job until completed, then animate + export.",
      inputSchema: { name: z.string(), description: z.string() },
    },
    async ({ name, description }) => {
      try {
        const job = await bridge.startJob({
          apiKey,
          op: "create-character",
          label: `create: ${name}`,
          submit: async (fetcher) => {
            const r = await fetcher("/create-character-with-4-directions", {
              method: "POST",
              body: JSON.stringify({
                description: `${name}: ${description}`,
                image_size: CREATE_IMAGE_SIZE,
              }),
            });
            if (!r.ok) {
              throw new Error(`pixellab create failed: HTTP ${r.status} ${r.statusText}`);
            }
            const sr = (await r.json()) as {
              character_id?: string;
              background_job_id?: string;
            };
            if (!sr.background_job_id) {
              throw new Error("pixellab response missing background_job_id");
            }
            return { pixellabJobId: sr.background_job_id, submitResult: sr };
          },
        });
        const sr = job.submitResult as { character_id?: string } | undefined;
        return textResult(
          { characterId: sr?.character_id ?? null, jobId: job.id, status: job.status },
          `Creating "${name}" → character ${sr?.character_id}. Poll get_job("${job.id}") (or get_character_status) until completed, then animate_character + export_character.`,
        );
      } catch (err) {
        const m = err instanceof Error ? err.message : String(err);
        return textResult({ error: m }, `create_character failed: ${m}`);
      }
    },
  );

  server.registerTool(
    "get_job",
    {
      title: "Get job status",
      description: "Status of a Pixellab job started by create/animate. No cost.",
      inputSchema: { jobId: z.string() },
    },
    async ({ jobId }) => {
      const job = bridge.getJob(jobId);
      if (!job) {
        return textResult({ error: "unknown-job", jobId }, `No job ${jobId}.`);
      }
      return textResult(
        { id: job.id, op: job.op, status: job.status, error: job.error ?? null },
        `job ${job.id} (${job.op}): ${job.status}${job.error ? ` — ${job.error}` : ""}`,
      );
    },
  );

  server.registerTool(
    "list_jobs",
    {
      title: "List jobs",
      description: "List Pixellab jobs this server has started this session. No cost.",
    },
    async () => {
      const jobs = bridge.listJobs().map((j) => ({
        id: j.id,
        op: j.op,
        status: j.status,
        label: j.label,
      }));
      return textResult({ jobs }, jobs.map((j) => `${j.id} ${j.op}: ${j.status}`).join("\n") || "No jobs.");
    },
  );

  server.registerTool(
    "get_character_status",
    {
      title: "Get character status",
      description: "Fetch a Pixellab character's detail (rotations, animations). No cost.",
      inputSchema: { characterId: z.string() },
    },
    async ({ characterId }) => {
      try {
        const data = await bridge.getJson<Record<string, unknown>>(
          `/characters/${encodeURIComponent(characterId)}`,
          apiKey,
        );
        return textResult({ character: data }, JSON.stringify(data).slice(0, 800));
      } catch (err) {
        const m = err instanceof Error ? err.message : String(err);
        return textResult({ error: m }, `get_character_status failed: ${m}`);
      }
    },
  );

  server.registerTool(
    "animate_character",
    {
      title: "Animate character (Pixellab)",
      description:
        "Add emotion animations to a Pixellab character — one job per emotion. SPENDS CREDITS. Returns jobIds; poll get_job until each completes, then export_character.",
      inputSchema: {
        characterId: z.string(),
        emotions: z
          .array(z.object({ emotion: z.string(), prompt: z.string().optional() }))
          .min(1),
      },
    },
    async ({ characterId, emotions }) => {
      const jobs: Array<{ emotion: string; jobId: string; status: string }> = [];
      try {
        for (const e of emotions) {
          const job = await bridge.startJob({
            apiKey,
            op: "animate-character",
            label: `animate ${characterId.slice(0, 8)}: ${e.emotion}`,
            submit: async (fetcher) => {
              const r = await fetcher("/animate-character", {
                method: "POST",
                body: JSON.stringify({
                  character_id: characterId,
                  action_description: e.prompt ?? `${e.emotion} expression`,
                  mode: "v3",
                  frame_count: 8,
                }),
              });
              if (!r.ok) {
                throw new Error(`pixellab animate failed: HTTP ${r.status} ${r.statusText}`);
              }
              const sr = (await r.json()) as { background_job_ids?: string[] };
              const ids = sr.background_job_ids ?? [];
              if (ids.length === 0) {
                throw new Error("pixellab animate response had no job ids");
              }
              return { pixellabJobId: ids[0] as string, submitResult: sr };
            },
          });
          jobs.push({ emotion: e.emotion, jobId: job.id, status: job.status });
        }
        return textResult(
          { jobs },
          `Submitted ${jobs.length} animation job(s). Poll get_job for each; when all complete, export_character.`,
        );
      } catch (err) {
        const m = err instanceof Error ? err.message : String(err);
        return textResult({ jobs, error: m }, `animate_character failed after ${jobs.length} job(s): ${m}`);
      }
    },
  );

  server.registerTool(
    "export_character",
    {
      title: "Export character to the library",
      description:
        "Download a Pixellab character's finished animations and pack a renderable atlas + manifest into the library. Writes meta.json; links to an agent if agentId is given. SPENDS CREDITS (downloads).",
      inputSchema: {
        characterId: z.string(),
        name: z.string().optional(),
        agentId: z.string().optional(),
        overwrite: z.boolean().optional(),
      },
    },
    async ({ characterId, name, agentId, overwrite }) => {
      try {
        const id = name ? slugify(name) : characterId;
        const result = await runExport({
          characterId,
          agentId: id,
          assetsRoot: libraryDir,
          apiKey,
          overwrite: overwrite ?? true,
        });
        const states = result.animations.map((a) => a.name);
        await writeMeta(libraryDir, id, {
          id,
          name: name ?? id,
          pixellabCharacterId: characterId,
          createdAt: new Date().toISOString(),
          states,
          linkedAgents: [],
        });
        let linked = false;
        if (agentId) {
          await linkAgent(libraryDir, id, agentId);
          linked = true;
        }
        return textResult(
          {
            id,
            characterId,
            manifestPath: result.manifestPath,
            states,
            linked,
          },
          `Exported "${id}" (${states.length} states) to the library${linked ? `, linked to agent "${agentId}"` : ""}. Render with use_character("${id}").`,
        );
      } catch (err) {
        const m = err instanceof Error ? err.message : String(err);
        return textResult({ error: m }, `export_character failed: ${m}`);
      }
    },
  );
}
