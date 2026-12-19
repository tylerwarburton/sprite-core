# Workstreams

Each workstream is one owner (thread/agent), one branch prefix, and works against SPEC.md with mocks so all can run in parallel once W0 lands.

| ID | Workstream | Path | Depends on | First milestone |
|---|---|---|---|---|
| W0 | Foundation: repo, protocol package, JSON Schemas, Kotlin codegen, CI | `packages/protocol`, `.github/` | none | Protocol v0 types + schema tests green in CI |
| W1 | Relay + remote MCP endpoint | `packages/relay` | W0 | Encrypted mailbox + FCM push + `notify_me`/`ask_me` over remote MCP |
| W2 | Bridge CLI + agent adapters | `packages/bridge` | W0 | `npx opencoms` pairs by QR, OpenRouter adapter end to end with a fake device |
| W3 | Android phone app | `apps/android/phone` | W0 | QR pairing, inbox, on-device TTS, Data Layer relay to watch |
| W4 | Wear OS app | `apps/android/wear` | W0 | Character carousel, hold-to-talk with on-watch transcription, reply playback with animation, notification |
| W5 | Characters + voice | `characters/` | W0 | Default character + 5 original starter characters with all core emotions; voice presets |
| W6 | QA + validation spikes | `tests/e2e`, CI | W0 | Fake agent/device e2e suite; V1 spike on Galaxy Watch7 |
| W7 | Docs: AI-followable integration guide, demo script | `docs/` | W1, W2 | `docs/AGENT_INTEGRATION.md` an AI can follow from zero |

Adapter order inside W2: OpenRouter, OpenClaw, Claude Code, Codex, Grok.
