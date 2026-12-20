# @opencoms/protocol

Protocol v0 (SPEC.md §3): envelope + message types, JSON Schema, helpers.

- `src/types.ts`: TypeScript types (source of truth)
- `schema/envelope.schema.json`: JSON Schema 2020-12, validates cleartext and `$enc` bodies
- `fixtures/valid|invalid`: shared fixtures. The Kotlin mirror (`apps/android/protocol`) decodes the same files in its tests.
- Helpers: `makeEnvelope`, `encodeEnvelope` (256 KB limit), `ulid`, `parseEmotionMarkers`, `stripEmotionMarkers`, `summarize`, `agentReply`.

Wear Data Layer path between phone and watch: `/opencoms/v0/env` (message bytes = UTF-8 envelope JSON).

```ts
import { makeEnvelope, agentReply } from "@opencoms/protocol";
const env = makeEnvelope("msg.agent", agentReply("<<<happy>>> Done!"), { pair, from: "bridge", agent: "claude" });
```

Run tests: `pnpm --filter @opencoms/protocol test`
