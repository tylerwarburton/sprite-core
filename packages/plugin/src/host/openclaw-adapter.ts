import { loadConfig } from "openclaw/plugin-sdk/config-runtime";
import { definePluginEntry } from "openclaw/plugin-sdk/plugin-entry";
import type { HostAdapter, HostRpcContext } from "./adapter.js";
import type { SpriteCoreConfig } from "../types.js";

const SPRITE_CORE_PLUGIN_ID = "sprite-core";

// The `api` handed to `definePluginEntry`'s `register` callback, derived from
// the SDK so this stays in lockstep with the host's published surface.
type DefinePluginEntryArg = Parameters<typeof definePluginEntry>[0];
type OpenclawRegisterApi = Parameters<
  NonNullable<DefinePluginEntryArg["register"]>
>[0];

function readPluginConfig(): SpriteCoreConfig | undefined {
  const cfg = loadConfig();
  return cfg.plugins?.entries?.[SPRITE_CORE_PLUGIN_ID]?.config as
    | SpriteCoreConfig
    | undefined;
}

/**
 * Adapt OpenClaw's plugin `api` to the host-neutral {@link HostAdapter}. All
 * `openclaw/plugin-sdk/*` registration + config access for the OpenClaw host
 * lives here, so `registerSpriteCore` and the route handlers stay portable.
 */
export function createOpenclawHostAdapter(
  api: OpenclawRegisterApi,
): HostAdapter {
  // `registerSystemPromptContribution` is exposed by the plugin runtime but
  // not yet in the published plugin-sdk d.ts surface. Narrow through the known
  // shape rather than `any` so the contribution callback stays typed.
  const promptApi = api as unknown as {
    registerSystemPromptContribution?: (
      fn: (ctx: {
        agentId?: string;
        runtimeCapabilities?: readonly string[];
      }) => { stablePrefix: string } | undefined,
    ) => void;
  };

  const adapter: HostAdapter = {
    pluginConfig: (api.pluginConfig ?? undefined) as
      | SpriteCoreConfig
      | undefined,
    readPluginConfig,
    logger: {
      warn: (m) => api.logger.warn?.(m),
      info: (m) => api.logger.info?.(m),
      error: (m) => api.logger.error?.(m),
    },
    registerHttpRoute: (spec) => api.registerHttpRoute(spec),
    registerRpcMethod: (name, handler, opts) =>
      api.registerGatewayMethod(
        name,
        async (ctx) => {
          const hostCtx: HostRpcContext = {
            params: ctx.params,
            caps: ctx.client?.connect?.caps,
            respond: (ok, result, error) => ctx.respond(ok, result, error),
          };
          await handler(hostCtx);
        },
        // Host-neutral `{ scope: string }` narrowed to the SDK's OperatorScope
        // union at the adapter boundary. Values used ("operator.read") are
        // valid members; this cast is where host-specific typing is allowed.
        opts as Parameters<typeof api.registerGatewayMethod>[2],
      ),
  };

  if (typeof promptApi.registerSystemPromptContribution === "function") {
    adapter.registerSystemPromptContribution = (fn) =>
      promptApi.registerSystemPromptContribution!((promptCtx) =>
        fn({
          agentId: promptCtx?.agentId,
          runtimeCapabilities: promptCtx?.runtimeCapabilities,
        }),
      );
  }

  return adapter;
}
