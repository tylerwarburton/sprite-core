import type { SecretInput } from "openclaw/plugin-sdk/secret-input";
import { resolveSecret } from "./host/services.js";

/**
 * Resolve the pixellab.ai API key from plugin config or environment.
 *
 * Resolution order:
 *  1. `pixellab.apiKey` from plugin config (string or env-backed SecretRef),
 *     via the shared host secret resolver.
 *  2. `process.env.PIXELLAB_API_KEY` as a fallback (matches the CLI scripts).
 *
 * Returns `undefined` when no key is available — callers should respond 503.
 */
export async function resolvePixellabApiKey(params: {
  apiKey: SecretInput | undefined;
  configPath: string;
}): Promise<string | undefined> {
  const fromConfig = await resolveSecret(params.apiKey, params.configPath);
  if (fromConfig) {
    return fromConfig;
  }
  const fallback = process.env.PIXELLAB_API_KEY;
  if (typeof fallback === "string" && fallback.trim().length > 0) {
    return fallback.trim();
  }
  return undefined;
}
