import type { SecretInput } from "openclaw/plugin-sdk/secret-input";
import { resolveSecret } from "./host/services.js";

/**
 * Shared ElevenLabs API key resolver used by both the TTS and STT proxy
 * routes. Accepts a raw `SecretInput` from plugin config and returns the
 * resolved string or `undefined` when the key can't be sourced.
 *
 * Resolution (plain-string then env-backed `SecretRef`) lives in the host
 * services layer so it stays consistent across hosts; `configPath` is the
 * dotted path used for diagnostic messages.
 */
export async function resolveElevenLabsApiKey(params: {
  apiKey: SecretInput | undefined;
  configPath: string;
}): Promise<string | undefined> {
  return resolveSecret(params.apiKey, params.configPath);
}
