import { definePluginEntry } from "openclaw/plugin-sdk/plugin-entry";
import { createOpenclawHostAdapter } from "./src/host/openclaw-adapter.js";
import { registerSpriteCore } from "./src/register.js";

const SPRITE_CORE_PLUGIN_ID = "sprite-core";

// OpenClaw entry point. The host-neutral wiring lives in `registerSpriteCore`;
// this file only builds an OpenClaw {@link HostAdapter} from the SDK `api` and
// hands it over. Other hosts (standalone server, MCP server) provide their own
// adapter and call the same `registerSpriteCore`.
export default definePluginEntry({
  id: SPRITE_CORE_PLUGIN_ID,
  name: "SpriteCore",
  description:
    "In-gateway data plane for multi-state sprite/atlas avatars: asset serving, TTS streaming, and character-manifest RPC.",
  register(api) {
    registerSpriteCore(createOpenclawHostAdapter(api));
  },
});
