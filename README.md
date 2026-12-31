# OpenComs

Talk to your AI agents from your watch and phone, and let them reach you.

Hold to talk, let go, and the answer comes back as voice and text. Your agents can also message you first, when a job is done or they need an OK. It works with the plans you already pay for (Claude, ChatGPT, Grok, GitHub Copilot), with OpenClaw, and with API keys for other services.

**Status:** early test builds for Android phones and Wear OS watches. Things change and break.

## Try it

1. Install the apps on your phone and watch: [docs/INSTALL.md](docs/INSTALL.md).
2. On your computer, get [Node.js](https://nodejs.org/en/download) 22 or newer, then run `npx opencoms`. On Windows: `npx.cmd opencoms`.
3. Scan the QR code with the phone app and pick your agents.

Something broken? [Open an issue](https://github.com/tylerwarburton/sprite-core/issues/new/choose). Anything that shouldn't be public: [contact@opencoms.app](mailto:contact@opencoms.app).

## How it works

```
watch ── phone ── relay (cloud) ── bridge (your computer) ── Claude, ChatGPT, Grok, OpenClaw...
```

The relay only passes messages on, encrypted between your phone and your computer. Your agents run on your computer, signed in as you.

| Folder | What it is |
|---|---|
| `apps/android` | Phone app, watch app and the code they share (Kotlin) |
| `apps/apple` | The first iPhone and iPad app (Swift), to [build yourself](docs/APPLE_TESTING.md) |
| `packages/bridge` | `npx opencoms`, connects your agents (TypeScript) |
| `packages/relay` | The mailbox between phone and computer |
| `packages/protocol` | The messages they all send each other |
| `characters` | How each agent looks and sounds |
| `marketing` | Pitch, post drafts, store pictures |

## AIs you could add

Nobody is building these yet. Pick one, [open an issue](https://github.com/tylerwarburton/sprite-core/issues/new/choose) to say so, and follow [Add an agent](CONTRIBUTING.md#add-an-agent). Checked December 27, 2026.

| AI | State | What to know |
|---|---|---|
| Mistral Vibe | Idea, a good first one | Mistral [supports it in other apps](https://docs.mistral.ai/vibe/code/use-vibe-in-other-ides), with a plan or a key (`vibe-acp`). |
| goose | Idea | Open source. Uses the person's own [plans, keys or local models](https://goose-docs.ai/docs/getting-started/providers). |
| Muse Code (Meta) | Ask Meta first | Its plan ["only works through the Muse Code CLI"](https://dev.meta.ai/help/subscriptions/what-is-a-muse-code-subscription), and Meta doesn't say if another app may run that. |
| Any other in the [ACP list](https://agentclientprotocol.com/get-started/registry) | Idea | They connect the same way. Read the company's rules first. |

**Already there or being added, please don't start:** OpenCode, Kimi Code, the Gemini plan and Microsoft 365 Copilot (built, waits for a test with a real account).

**Please don't add:**

- **A personal Microsoft Copilot.** [Its terms](https://www.microsoft.com/en-us/microsoft-copilot/for-individuals/termsofuse) forbid access by other programs.
- **The Qwen and GLM coding plans, directly.** [Alibaba](https://www.alibabacloud.com/help/en/model-studio/coding-plan) and [Z.ai](https://docs.z.ai/devpack/tool/others) allow them only inside coding tools they support.
- **A Perplexity plan.** We found no way in for other apps.

An OpenRouter key already reaches models from Mistral, Meta, Qwen, GLM, DeepSeek and Perplexity, paid per use.

## Contribute

People: [CONTRIBUTING.md](CONTRIBUTING.md). You can run and test most of it without a watch or phone.
AI agents: [AGENTS.md](AGENTS.md), with a code map you can build in seconds.

[MIT license](LICENSE). The code is open; the AI companies' names and logos belong to them, and OpenComs isn't affiliated with them.
