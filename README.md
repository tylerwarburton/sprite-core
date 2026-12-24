# OpenComs

Talk to your AI agents from your watch and phone, and let them reach you.

Hold to talk, let go, and the answer comes back as voice and text. Your agents can also message you first, when a job is done or they need an OK. It works with the plans you already pay for (Claude, ChatGPT, Grok, GitHub Copilot), with OpenClaw, and with API keys for other services.

**Status:** early test builds for Android phones and Wear OS watches. Things change and break.

## Try it

1. Install the apps on your phone and watch: [docs/INSTALL.md](docs/INSTALL.md).
2. On your computer (Node 22 or newer), run `npx opencoms`. On Windows: `npx.cmd opencoms`.
3. Scan the QR code with the phone app and pick your agents.

Something broken? [Open an issue](https://github.com/tylerwarburton/sprite-core/issues/new/choose).

## How it works

```
watch ── phone ── relay (cloud) ── bridge (your computer) ── Claude, ChatGPT, Grok, OpenClaw...
```

The relay only passes messages on, encrypted between your phone and your computer. Your agents run on your computer, signed in as you.

| Folder | What it is |
|---|---|
| `apps/android` | Phone app, watch app and the code they share (Kotlin) |
| `apps/apple` | The start of the iPhone and Apple Watch apps (Swift); nothing to install yet |
| `packages/bridge` | `npx opencoms`, connects your agents (TypeScript) |
| `packages/relay` | The mailbox between phone and computer |
| `packages/protocol` | The messages they all send each other |
| `characters` | How each agent looks and sounds |

## Contribute

People: [CONTRIBUTING.md](CONTRIBUTING.md). You can run and test most of it without a watch or phone.
AI agents: [AGENTS.md](AGENTS.md), with a code map you can build in seconds.

[MIT license](LICENSE). The code is open; the AI companies' names and logos belong to them, and OpenComs isn't affiliated with them.
