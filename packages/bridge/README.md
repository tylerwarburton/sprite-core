# opencoms (bridge)

`npx opencoms` runs next to your AI agents, connects out to the relay (no open
ports), and puts each agent on your watch as a character (SPEC.md §2).

## Quick start (today, no cloud)

```bash
export OPENROUTER_API_KEY=sk-or-...     # optional; any of the agents below works
npx opencoms                            # from this repo: pnpm --filter opencoms dev
```

With no relay configured it starts a relay inside the bridge on your LAN
(port 8787), prints a QR, and waits. Scan it with the phone app on the same
Wi-Fi. No phone app yet? Pair a terminal stand-in instead:

```bash
npx opencoms simulate 'opencoms://pair?...'    # the link printed under the QR
```

Away from home Wi-Fi: `npx opencoms --tunnel` publishes the built-in relay over
free HTTPS with a Cloudflare quick tunnel (install `cloudflared` first).

Hosted relay: `npx opencoms --relay https://relay.example.com` (end-to-end
encrypted by default). LAN pairings are plaintext until the phone app ships
encryption; add `--e2e` to force it.

## Agents (found automatically, in this order)

| agent | id | needs |
|---|---|---|
| OpenRouter | `openrouter` | `OPENROUTER_API_KEY` (`OPENROUTER_MODEL`, default `openrouter/auto`) |
| OpenClaw | `openclaw` | gateway at `OPENCLAW_GATEWAY_URL` (default `http://127.0.0.1:18789`) with `gateway.http.endpoints.chatCompletions.enabled: true`; `OPENCLAW_GATEWAY_TOKEN`, `OPENCLAW_AGENT` |
| Claude Code | `claude-code` | `claude` on PATH and signed in. Headless `claude -p`, one session per thread. Channels later (spike V2). |
| Codex | `codex` | `codex` on PATH and signed in with ChatGPT. `codex exec --json`, read-only sandbox, one Codex thread per thread. |
| Grok | `grok` | `XAI_API_KEY` (`XAI_MODEL`, default `grok-4.7`) |
| Echo | `echo` | nothing; replies with what you said. For testing pairing. |

CLI agents run in `~/.opencoms/workspace`. Every agent gets the watch style
prompt (short, conclusion first, `<<<emotion>>>` markers), plus the character's
`behavior` when a `characters/<id>/character.json` "fronts" that agent.

## Commands

```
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
