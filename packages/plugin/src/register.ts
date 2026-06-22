import { AGENTS_ROUTE_PATH, handleAgentsRequest } from "./agents-route.js";
import {
  AGENTS_WRITE_ROUTE_PREFIX,
  handleAgentsWriteRequest,
} from "./agents-write-route.js";
import {
  ATLAS_WRITE_ROUTE_PREFIX,
  handleAtlasWriteRequest,
} from "./atlas-write-route.js";
import { ASSETS_ROUTE_PATH, handleAssetsRequest } from "./assets-route.js";
import { PixellabBridge } from "@tylerwarburton/sprite-core-pixellab";
import {
  handlePixellabExportRequest,
  handlePixellabLinkRequest,
  handlePixellabRequest,
  PIXELLAB_ROUTE_PREFIX,
} from "./pixellab-routes.js";
import { buildCharacterManifest } from "./character-manifest.js";
import {
  CHARACTER_MANIFEST_ROUTE_PATH,
  handleCharacterManifestRequest,
} from "./character-manifest-route.js";
import {
  buildPromptingInstruction,
  hasSpriteDisplayCapability,
  isAtlasAvatarConfig,
} from "./prompting.js";
import { handleSttRequest, STT_ROUTE_PATH } from "./stt-route.js";
import { handleTtsRequest, TTS_ROUTE_PATH } from "./tts-route.js";
import { handleUiRequest, UI_ROUTE_PATH } from "./ui-route.js";
import type { HostAdapter } from "./host/adapter.js";
import type { SpriteCoreConfig } from "./types.js";

/**
 * Host-neutral wiring for SpriteCore. Given any {@link HostAdapter}, registers
 * the asset / TTS / STT / agents / manifest / pixellab routes, the
 * `<<<state>>>` prompt contribution, and the avatar/manifest RPC methods.
 *
 * This is the single body shared by every host. The OpenClaw entry
 * (`index.ts`) builds an adapter from `definePluginEntry`'s `api` and calls
 * this; an MCP server or standalone host does the same with its own adapter.
 */
export function registerSpriteCore(host: HostAdapter): void {
  const cfg = (host.pluginConfig ?? {}) as SpriteCoreConfig;
  const assetsCfg = cfg.assets;
  const ttsCfg = cfg.streamTts;
  const sttCfg = cfg.streamStt;

  const readPluginConfig = (): SpriteCoreConfig | undefined =>
    host.readPluginConfig();

  // Single-process pixellab bridge with a 3-job concurrency cap (the
  // pixellab account-wide limit). Both /sprite-core/pixellab/* routes and
  // future agent-scoped actions (animate-then-export) share this instance
  // so concurrent UI flows + CLI scripts (when run against the gateway)
  // don't race into a 429.
  const pixellabBridge = new PixellabBridge({
    apiBase: cfg.pixellab?.apiBase,
  });

  if (assetsCfg?.enabled === true) {
    const assetsAuth = assetsCfg.publicAssets === true ? "plugin" : "gateway";
    host.registerHttpRoute({
      path: ASSETS_ROUTE_PATH,
      match: "prefix",
      auth: assetsAuth,
      handler: (req, res) => handleAssetsRequest(req, res, { config: assetsCfg }),
    });
  }

  if (ttsCfg?.enabled === true) {
    const ttsHandler = (
      req: Parameters<typeof handleTtsRequest>[0],
      res: Parameters<typeof handleTtsRequest>[1],
    ) => handleTtsRequest(req, res, { config: ttsCfg });
    host.registerHttpRoute({
      path: TTS_ROUTE_PATH,
      match: "exact",
      auth: "gateway",
      handler: ttsHandler,
    });
    host.registerHttpRoute({
      path: "/tts",
      match: "exact",
      auth: "gateway",
      handler: ttsHandler,
    });
  }

  if (sttCfg?.enabled === true) {
    const sttHandler = (
      req: Parameters<typeof handleSttRequest>[0],
      res: Parameters<typeof handleSttRequest>[1],
    ) => handleSttRequest(req, res, { config: sttCfg });
    host.registerHttpRoute({
      path: STT_ROUTE_PATH,
      match: "exact",
      auth: "gateway",
      handler: sttHandler,
    });
    host.registerHttpRoute({
      path: "/stt",
      match: "exact",
      auth: "gateway",
      handler: sttHandler,
    });
  }

  host.registerHttpRoute({
    path: AGENTS_ROUTE_PATH,
    match: "exact",
    auth: "gateway",
    handler: (req, res) => {
      const fresh = readPluginConfig();
      return handleAgentsRequest(req, res, {
        agents: fresh?.agents,
        assets: fresh?.assets,
      });
    },
  });

  // Dashboard UI (browser SPA). Serves the built bundle shipped inside the
  // plugin package. Prefix match so nested asset paths resolve through the
  // same handler. auth: "plugin" — the static HTML + JS bundle has no secrets
  // and must be servable to a fresh browser so the SPA can bootstrap; the SPA
  // then authenticates its own same-origin API calls to /sprite-core/*.
  host.registerHttpRoute({
    path: UI_ROUTE_PATH,
    match: "prefix",
    auth: "plugin",
    handler: (req, res) => handleUiRequest(req, res),
  });

  // HTTP sibling of node.getCharacterManifest — the dashboard UI consumes
  // this to drive the client SDK's AssetSource without speaking the gateway
  // WebSocket.
  host.registerHttpRoute({
    path: CHARACTER_MANIFEST_ROUTE_PATH,
    match: "exact",
    auth: "gateway",
    handler: (req, res) =>
      handleCharacterManifestRequest(req, res, { readPluginConfig }),
  });

  // Write endpoints sharing the /sprite-core/agents/ prefix. The host runtime
  // rejects duplicate prefix registrations, so one handler dispatches by path
  // shape: atlas-writer first, pixellab-link writer + export next, agent/
  // emotion writer last.
  host.registerHttpRoute({
    path: AGENTS_WRITE_ROUTE_PREFIX,
    match: "prefix",
    auth: "gateway",
    handler: async (req, res) => {
      if (await handleAtlasWriteRequest(req, res, { readPluginConfig })) {
        return;
      }
      if (await handlePixellabExportRequest(req, res, { readPluginConfig })) {
        return;
      }
      if (await handlePixellabLinkRequest(req, res)) {
        return;
      }
      await handleAgentsWriteRequest(req, res);
    },
  });

  // PixelLab passthroughs + bridge-backed create/animate/jobs.
  host.registerHttpRoute({
    path: PIXELLAB_ROUTE_PREFIX,
    match: "prefix",
    auth: "gateway",
    handler: (req, res) =>
      handlePixellabRequest(req, res, {
        bridge: pixellabBridge,
        readPluginConfig,
      }),
  });

  // ATLAS_WRITE_ROUTE_PREFIX is intentionally unused now — kept exported by
  // the route module for tests; the dispatch lives above.
  void ATLAS_WRITE_ROUTE_PREFIX;

  // System-prompt contribution: teach the model the `<<<state>>>` marker
  // vocabulary, but only for sessions whose connected client can render a
  // sprite. Config is read fresh per turn so reloads take effect immediately.
  // Omitted on hosts with no prompt plane.
  if (host.registerSystemPromptContribution) {
    host.registerSystemPromptContribution((promptCtx) => {
      if (!promptCtx.agentId) {
        return undefined;
      }
      if (!hasSpriteDisplayCapability(promptCtx.runtimeCapabilities)) {
        return undefined;
      }
      const fresh = readPluginConfig();
      const agent = fresh?.agents?.[promptCtx.agentId];
      if (!agent?.avatar || !isAtlasAvatarConfig(agent.avatar)) {
        return undefined;
      }
      const text = buildPromptingInstruction({
        avatar: agent.avatar,
        prompting: agent.prompting,
        emotions: agent.emotions,
      });
      return text ? { stablePrefix: text } : undefined;
    });
  }

  // RPC plane: per-agent descriptors + ready-to-render manifest. Omitted on
  // hosts with no RPC surface. Scope `operator.read` so phone/watch relays can
  // call these (the gateway defaults unclassified methods to operator.admin,
  // which would silently deny every client call and break sprite rendering).
  if (host.registerRpcMethod) {
    host.registerRpcMethod(
      "sprite-core.agents",
      async (ctx) => {
        const fresh = readPluginConfig();
        const publicBaseUrl = fresh?.assets?.publicBaseUrl?.trim() || undefined;
        const agentsOut: Record<string, unknown> = {};
        for (const [id, entry] of Object.entries(fresh?.agents ?? {})) {
          if (!entry) {
            continue;
          }
          agentsOut[id] = {
            ...(entry.avatar ? { avatar: entry.avatar } : {}),
            ...(entry.voice ? { voice: entry.voice } : {}),
            ...(entry.prompting ? { prompting: entry.prompting } : {}),
            ...(entry.emotions ? { emotions: entry.emotions } : {}),
            ...(entry.pixellab ? { pixellab: entry.pixellab } : {}),
          };
        }
        ctx.respond(
          true,
          { agents: agentsOut, ...(publicBaseUrl ? { publicBaseUrl } : {}) },
          undefined,
        );
      },
      { scope: "operator.read" },
    );

    host.registerRpcMethod(
      "node.getCharacterManifest",
      async (ctx) => {
        const params = ctx.params as { agentId?: unknown; modes?: unknown };
        const agentId =
          typeof params.agentId === "string" && params.agentId.trim().length > 0
            ? params.agentId.trim()
            : null;
        if (!agentId) {
          ctx.respond(false, undefined, {
            code: "INVALID_REQUEST",
            message: "agentId required",
          });
          return;
        }
        const modes = Array.isArray(params.modes)
          ? params.modes.filter((m): m is string => typeof m === "string")
          : undefined;
        const caps = ctx.caps;
        const pluginConfig = readPluginConfig();
        try {
          const result = await buildCharacterManifest({
            pluginConfig,
            agentId,
            modes,
            caps,
          });
          if (!result.ok) {
            const code =
              result.code === "unknown-agent" ? "INVALID_REQUEST" : "UNAVAILABLE";
            ctx.respond(false, undefined, { code, message: result.message });
            return;
          }
          ctx.respond(
            true,
            { manifest: result.manifest, revision: result.revision },
            undefined,
          );
        } catch (err) {
          const message = err instanceof Error ? err.message : String(err);
          host.logger.warn(
            `sprite-core: node.getCharacterManifest failed — ${message}`,
          );
          ctx.respond(false, undefined, {
            code: "UNAVAILABLE",
            message: "character manifest unavailable",
          });
        }
      },
      { scope: "operator.read" },
    );
  }
}
