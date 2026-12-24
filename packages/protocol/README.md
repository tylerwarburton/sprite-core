# @opencoms/protocol

Protocol v0 (SPEC.md §3): envelope + message types, JSON Schema, helpers.

- `src/types.ts`: TypeScript types (source of truth)
- `schema/envelope.schema.json`: JSON Schema 2020-12, validates cleartext and `$enc` bodies
- `fixtures/valid|invalid`: shared fixtures. The Kotlin mirror (`apps/android/protocol`) and the Swift one (`apps/apple/OpenComsKit`) decode the same files in their tests.
- Helpers: `makeEnvelope`, `encodeEnvelope` (256 KB limit), `ulid`, `parseEmotionMarkers`, `stripEmotionMarkers`, `summarize`, `agentReply`.

`setup.get`, `setup.do` and `setup.state` let the phone link AIs on the computer, from fixed lists only (SPEC.md §3). `pair.accept` proves the phone read the QR (§6).

`voice.get` and `voice.state` are no longer used and stay for older versions. They handed the phone short-lived passes for a speech service whose key stayed on a computer or server.

Encrypted bodies: `{"$enc":"x1",n,c}` between device and bridge, `{"$enc":"x1s",e,n,c}` sealed by the relay's remote MCP endpoint to the device key (crypto in packages/relay/README.md). `mood {emotion}` makes a character react without a message (MCP `set_mood`).

Wear Data Layer path between phone and watch: `/opencoms/v0/env` (message bytes = UTF-8 envelope JSON).

```ts
import { makeEnvelope, agentReply } from "@opencoms/protocol";
const env = makeEnvelope("msg.agent", agentReply("<<<happy>>> Done!"), { pair, from: "bridge", agent: "claude" });
```

Run tests: `pnpm --filter @opencoms/protocol test`
