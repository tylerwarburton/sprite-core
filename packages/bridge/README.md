# opencoms (bridge)

`npx opencoms` runs next to your AI agents, connects out to the relay (no open
ports), and puts each agent on your watch as a character (SPEC.md §2).

## Quick start: use the AI plans you already pay for

```bash
npx opencoms setup claude chatgpt      # link your subscriptions, then show the pairing QR
```

(Until the first npm release, run it from a clone: `pnpm install`, then
`pnpm --filter opencoms dev setup claude chatgpt`. Releasing: docs/RELEASING.md.)

`setup` walks you through each account: it installs the vendor's own CLI if
needed (asks first), opens the vendor's own sign-in page in your browser, sends
one test message, then prints the QR for the phone app. No API keys. Check what's
linked any time with `npx opencoms accounts`.

| Account | Plan it uses | How OpenComs connects | Command |
|---|---|---|---|
| Claude | Pro, Max, Team | Anthropic's unmodified Claude Code, signed in by you (`claude auth login`). Anthropic's terms allow this; OpenComs never sees Claude credentials. | `npx opencoms link claude` |
| ChatGPT | Plus, Pro | **Sign in with ChatGPT** with plan usage, which OpenAI offers to open-source, locally run apps. Browser sign-in, tokens stay in `~/.opencoms/chatgpt.json` (0600). Cap or disconnect it in ChatGPT Settings. | `npx opencoms link chatgpt` |
| ChatGPT (Codex) | Plus, Pro | OpenAI's Codex CLI, signed in by you (`codex login`). | `npx opencoms link chatgpt --codex` |
| Grok | SuperGrok, X Premium+ | xAI's Grok Build CLI (`grok login`, headless `grok -p`). macOS/Linux installer; Windows via WSL. | `npx opencoms link grok` |
| GitHub Copilot | Free, Pro, Pro+ | GitHub's Copilot CLI (`copilot login`, `copilot -p`). | `npx opencoms link copilot` |
| Gemini | AI Pro, Ultra | **Not possible.** Google's terms forbid other apps from using Gemini/Antigravity CLI sign-in. Use a free AI Studio key in the phone app. | |
| Microsoft Copilot | M365, Copilot Pro | **Not possible.** No public way for apps to use it. | |

The computer has to be on for these (the CLIs run there). Details and sources:
[docs/subscriptions.md](../../docs/subscriptions.md).

## Pairing (no cloud)

```bash
npx opencoms                            # from this repo: pnpm --filter opencoms dev
```

With no relay configured it starts a relay inside the bridge on your LAN
(port 8787), prints a QR, and waits. Scan it with the phone app on the same
Wi-Fi. The same QR also opens as a page in your browser (`~/.opencoms/pair.html`,
skip with `--no-browser`) in case your terminal cuts it off, and the link is
printed for pasting. No phone app yet? Pair a terminal stand-in instead:

```bash
npx opencoms simulate 'opencoms://pair?...'    # the link printed under the QR
```

Away from home Wi-Fi: `npx opencoms --tunnel` publishes the built-in relay over
free HTTPS with a Cloudflare quick tunnel (install `cloudflared` first).

Hosted relay: `npx opencoms --relay https://relay.example.com` (end-to-end
encrypted by default). LAN pairings are plaintext until the phone app ships
encryption; add `--e2e` to force it.

## Agents (found automatically, in this order)

| agent | id | auth | needs |
|---|---|---|---|
| Claude Code | `claude-code` | your plan | `claude` on PATH and signed in. Headless `claude -p`, one session per thread. |
| ChatGPT | `chatgpt` | your plan | `npx opencoms link chatgpt`. Responses API, `store:false`, history sent each turn. `CHATGPT_MODEL` to pin a model. |
| Codex | `codex` | your plan | `codex` on PATH and signed in with ChatGPT. `codex exec --json`, read-only sandbox. |
| Grok | `grok-build` | your plan | `grok` (Grok Build) on PATH and signed in. `GROK_BUILD_MODEL` to pin a model. |
| Copilot | `copilot` | your plan | `copilot` on PATH and signed in. One Copilot session per thread (`--session-id`). |
| OpenClaw | `openclaw` | local | gateway at `OPENCLAW_GATEWAY_URL` (default `http://127.0.0.1:18789`) with `gateway.http.endpoints.chatCompletions.enabled: true`; `OPENCLAW_GATEWAY_TOKEN`, `OPENCLAW_AGENT` |
| OpenRouter | `openrouter` | API key | `OPENROUTER_API_KEY` (`OPENROUTER_MODEL`, default `openrouter/auto`) |
| Grok (API key) | `grok` | API key | `XAI_API_KEY` (`XAI_MODEL`, default `grok-4.7`) |
| Echo | `echo` | | nothing; replies with what you said. For testing pairing. |

`agents.list.result` tells the phone each agent's `vendor` and `auth`
(`subscription`, `api-key` or `local`).

CLI agents run in `~/.opencoms/workspace`. Every agent gets the watch style
prompt (short, conclusion first, `<<<emotion>>>` markers), plus the character's
`behavior` when a `characters/<id>/character.json` "fronts" that agent.

## Commands

```
npx opencoms setup claude chatgpt   link subscriptions, then pair
npx opencoms link <account>         claude | chatgpt [--codex] | grok | copilot
npx opencoms accounts               which subscriptions are linked
npx opencoms unlink chatgpt         forget the ChatGPT sign-in
npx opencoms [start] [--relay URL | --local] [--agent id] [--new]
npx opencoms agents                 which agents were found
npx opencoms say "Build done"       message your wrist (scripts, cron, CI)
npx opencoms ask "Deploy?" --options "Yes,No"
npx opencoms simulate <link>        terminal phone
npx opencoms mcp-url                personal MCP connector URL
npx opencoms relay                  standalone relay
npx opencoms reset                  forget the pairing
```

State lives in `~/.opencoms/config.json` (keys, pairing; mode 600). Set
`OPENCOMS_HOME` to use another folder.

## Library

`Bridge`, `DeviceClient` (the fake device used by tests and `simulate`, and a
reference for the Android client), `RelayLink`, `BodyCrypto`, and the adapters
are exported from the package. Tests: `pnpm --filter opencoms test`.
