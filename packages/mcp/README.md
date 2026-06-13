# @tylerwarburton/sprite-core-mcp

SpriteCore as a **Model Context Protocol server** — give any MCP Apps host
(Claude, ChatGPT, VS Code, Goose) an animated pixel-art avatar personality from
a single build. Write once, run everywhere an agent does.

It serves one character (a [`CharacterManifest`](../../schema) + its Pixellab
atlas) and exposes:

| Primitive | What it does |
|---|---|
| `express(state, count)` **tool** | The emotion signal. Its `state` enum is the manifest's own states, so the model learns the vocabulary from the tool schema — no system-prompt hacks. Calling it animates the sprite in-chat. |
| `ui://sprite-core/avatar.html` **app resource** | The sandboxed iframe. Runs the host-neutral [`sprite-core-client`](../client-js) engine and swaps animation on every `express` result. |
| `sprite://manifest` + `sprite://asset/{path}` **resources** | The render-ready envelope + atlas bytes the widget pulls over the MCP bridge. |
| `sprite-avatar` **prompt** | Opt-in that primes the model to drive its avatar via `express`. |

## Run it

```bash
pnpm --filter @tylerwarburton/sprite-core-mcp build      # bundles the widget + compiles
SPRITE_CORE_MANIFEST=/path/to/agent.atlas.json \
  node packages/mcp/dist/index.js
```

`SPRITE_CORE_ASSETS` overrides where atlas files resolve (defaults to the
manifest's directory).

### Add to an MCP Apps host

Claude Desktop / VS Code / Goose config (stdio):

```jsonc
{
  "mcpServers": {
    "sprite-core": {
      "command": "node",
      "args": ["/abs/path/packages/mcp/dist/index.js"],
      "env": { "SPRITE_CORE_MANIFEST": "/abs/path/agent.atlas.json" }
    }
  }
}
```

Then ask the agent to enable the `sprite-avatar` prompt (or just let it call
`express`) and the avatar renders inline.

## Handoff to phone / wearable / iPhone

Set `SPRITE_CORE_HTTP_PORT` and the server also exposes an HTTP endpoint the
native kits ([Kotlin](../client-kotlin) for Android + Wear OS,
[Swift](../client-swift) for iOS + Apple Watch) point their
`fetchManifest`/`fetchAsset` hooks at — the **same bytes** the iframe renders:

```bash
SPRITE_CORE_MANIFEST=/path/agent.atlas.json \
SPRITE_CORE_HTTP_PORT=8787 \
  node packages/mcp/dist/index.js
```

| Route | Returns |
|---|---|
| `GET /manifest` | `NodeGetCharacterManifestResult` envelope (JSON) |
| `GET /assets/<relPath>` | atlas bytes for a manifest-declared asset path |
| `GET /health` | `{ ok, agentId }` |

```kotlin
// Android / Wear OS
val source = AgentAvatarSource(
  fetchManifest = { http.get("$base/manifest").parseEnvelope() },
  fetchAsset    = { rel -> http.getBytes("$base/assets/$rel") },
)
```

```swift
// iOS / watchOS
let envelope = try await fetch("\(base)/manifest")
let bytes    = try await fetchBytes("\(base)/assets/\(relPath)")
```

CORS is open, so browser and on-device clients can fetch directly. One
`AssetStore` feeds every surface — iframe, phone, watch — so they never drift.

## Status

The server, the `express` tool, the resources, and the HTTP handoff are tested
end-to-end. The widget bundles the real render engine; verify its in-chat
rendering in your MCP host of choice. Text-marker hosts (OpenClaw, your own
clients) keep the `<<<state>>>` path — this package adds the tool-call path MCP
hosts need.
```
