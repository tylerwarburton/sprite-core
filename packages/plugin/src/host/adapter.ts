import type { IncomingMessage, ServerResponse } from "node:http";
import type { SpriteCoreConfig } from "../types.js";

/**
 * Host-neutral abstraction over the agent gateway that loads SpriteCore.
 *
 * The handlers in `src/*-route.ts` are already plain Node HTTP functions; this
 * interface captures the *registration* + *ambient services* surface that the
 * rest of SpriteCore needs from its host. The OpenClaw plugin entry builds one
 * of these from `definePluginEntry`'s `api`; future hosts (a standalone server,
 * an MCP server, …) implement the same interface and reuse `registerSpriteCore`
 * unchanged.
 *
 * Optional members (`registerRpcMethod`, `registerSystemPromptContribution`)
 * map to host capabilities that not every host has. `registerSpriteCore`
 * guards on their presence, so a host that only serves HTTP can omit them.
 */

export type HostRouteAuth = "gateway" | "plugin";
export type HostRouteMatch = "prefix" | "exact";

export interface HostHttpRouteSpec {
  path: string;
  match: HostRouteMatch;
  /**
   * `"gateway"` → the host enforces operator auth before the handler runs.
   * `"plugin"` → the route is public; the handler owns any further checks.
   */
  auth: HostRouteAuth;
  /**
   * Returns whether this handler consumed the request — prefix routes that
   * dispatch by path shape return `false` to fall through. Matches the host's
   * route-handler contract; hosts that don't multiplex can ignore the value.
   */
  handler: (
    req: IncomingMessage,
    res: ServerResponse,
  ) => Promise<boolean | void> | boolean | void;
}

/** RPC invocation context — the host-neutral shape of an incoming gateway call. */
export interface HostRpcContext {
  params: unknown;
  /** Capabilities advertised by the connected client (phone, watch relay, …). */
  caps?: readonly string[];
  respond(
    ok: boolean,
    result?: unknown,
    error?: { code: string; message: string },
  ): void;
}

/** Context handed to a system-prompt contribution when a turn is being built. */
export interface HostPromptContext {
  agentId?: string;
  runtimeCapabilities?: readonly string[];
}

export interface HostLogger {
  warn(message: string): void;
  info?(message: string): void;
  error?(message: string): void;
}

export interface HostAdapter {
  /** Register-time config snapshot (used for static route-enable decisions). */
  readonly pluginConfig: SpriteCoreConfig | undefined;
  /** Fresh read of SpriteCore's config slice — call per request so reloads land. */
  readPluginConfig(): SpriteCoreConfig | undefined;
  readonly logger: HostLogger;

  registerHttpRoute(spec: HostHttpRouteSpec): void;

  /** RPC plane (gateway WebSocket). Omitted by hosts with no RPC surface. */
  registerRpcMethod?(
    name: string,
    handler: (ctx: HostRpcContext) => Promise<void> | void,
    opts: { scope: string },
  ): void;

  /** LLM system-prompt plane. Omitted by hosts that don't build prompts. */
  registerSystemPromptContribution?(
    fn: (ctx: HostPromptContext) => { stablePrefix: string } | undefined,
  ): void;
}
