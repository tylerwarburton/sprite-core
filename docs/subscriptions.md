# Linking your AI subscriptions (not API keys)

OpenComs should talk to the AI accounts people already pay for. API keys stay
as a fallback, but they bill separately from a ChatGPT or Claude plan, so the
default path for every vendor is "link my subscription". This page says how,
per vendor, and where a vendor doesn't allow it. Checked December 20, 2026;
vendor rules change often, so re-check the sources before a release.

## The rule we follow

We only use a subscription the way its vendor allows:

- the vendor's **own sign-in page** (we never ask for, see or store a password),
- the vendor's **own, unmodified tool** where the vendor only allows its own
  client to use plan credentials, and
- each person's usage stays **on their own account**: OpenComs never pays for,
  pools or resells anyone's AI usage.

## Per vendor

| Vendor | Plans | Can OpenComs use the plan? | How | Computer needed? |
|---|---|---|---|---|
| **Claude** (Anthropic) | Pro, Max, Team | **Yes, through Claude Code** | The bridge runs Anthropic's unmodified `claude` CLI, which the person signs in to with `claude auth login`. `claude -p` usage draws from the plan's limits. | Yes |
| **ChatGPT** (OpenAI) | Plus, Pro | **Yes, directly** | "Sign in with ChatGPT" with plan usage. OpenAI opened it to open-source and locally run apps without an application; OpenComs is both. Loopback PKCE sign-in, then the Responses API with the person's token. Alternative: Codex CLI (`codex login`). | Yes today (see "Phone-only ChatGPT" below) |
| **Grok** (xAI) | X Subscription, SuperGrok, X Premium+, Cursor (now "legacy Grok Build" plans) | **Yes, through Grok Build** | The bridge runs xAI's `grok` CLI (`grok login`, headless `grok -p`), which takes a Grok or a Cursor account. See "Grok and Cursor" below. xAI ships headless mode and ACP for building your own bots and orchestration on it. Direct OAuth for third-party apps exists only for OpenCode so far. | Yes |
| **GitHub Copilot** | Free, Pro, Pro+ | **Yes, through Copilot CLI** | The bridge runs GitHub's `copilot` CLI (`copilot login`, `copilot -p`). GitHub's Copilot SDK documents apps using the signed-in user's subscription. | Yes |
| **Gemini** (Google) | AI Pro, Ultra | **No** | Google's Gemini CLI terms name third-party use of its sign-in as a violation that can get the account suspended, and Google has banned accounts for it. Use a free Google AI Studio API key instead. | No (phone calls the API) |
| **Microsoft Copilot** | M365, Copilot Pro | **No** | No public API or sign-in for other apps. GitHub Copilot is the supported Copilot. | |
| **OpenClaw / Hermes** | n/a | Uses whatever accounts the person configured in OpenClaw/Hermes | Local gateway on the computer. | Yes |
| **Ollama / LM Studio** | free | n/a (models on the person's own computer) | Their local servers. | Yes |
| **OpenRouter** | credits | n/a (not a subscription) | API key, or OpenRouter's own OAuth PKCE sign-in from the phone. | No |

What each vendor rules out:

- **Claude:** no "Sign in with Claude" in our own app and no handling of
  Claude.ai tokens. Anthropic's legal page: third-party developers may not offer
  Claude.ai login or route requests through Free/Pro/Max credentials, and
  "may not collect, store, or intermediate Claude.ai credentials or session
  tokens", but this "does not prevent an end user from signing in to the
  unmodified Claude Code binary with their own Claude subscription". So the
  phone can never use a Claude plan directly; the bridge drives Claude Code.
- **ChatGPT:** if OpenComs ever becomes a paid or remotely hosted service, it
  has to go through OpenAI's interest form first. The token only works on the
  Responses API with `store:false` and `stream:true`; no `previous_response_id`,
  no hosted tools.
- **Gemini:** don't drive `gemini` or `agy` from OpenComs with a consumer
  login, even though it's technically possible.

## How the person links an account

In the phone app. The computer needs one command, once: `npx opencoms`
(`npx.cmd opencoms` on Windows), then a
scan of its QR. From then on the phone asks the bridge to link or unlink an AI
(SPEC.md §3, `setup.do`).

The bridge checks whether the vendor's CLI is there (if not, the phone shows the
install command and asks), starts the vendor's sign-in, and sends one test
message. Where the sign-in finishes:

| | |
|---|---|
| GitHub Copilot | On the phone: GitHub's page plus a one-time code |
| Grok | On the phone: a link to its sign-in page on cursor.com, with no code (grok 1 showed a code on x.ai) |
| Claude, ChatGPT | In the computer's browser; the vendor's sign-in has to finish there |

Unlinking makes OpenComs stop using the account. It deletes the ChatGPT sign-in,
which OpenComs made, and leaves the person's own CLI sign-ins alone.

The phone onboarding (Welcome → pick your AIs → pick one to set up first → set
it up → connect your watch) offers, per vendor:

1. **Use my plan** for Claude, ChatGPT, Grok, Copilot: pairs the computer if
   needed, then links as above.
2. **Use an API key instead**: the existing paste-and-verify screen, with the
   note that keys bill separately from the plan.
3. For Gemini and Microsoft Copilot, a plain sentence saying why a plan can't
   be linked, then the key option (Gemini) or "not available" (Microsoft).

## Grok and Cursor

Checked December 23, 2026.

- Cursor was renamed Grok Build on November 30, 2026, and the two terminal tools
  became one: `grok` 2. xAI's installer for it is the one the bridge runs.
- `grok login --device-auth` now prints a link on cursor.com and waits. There is
  no code. We have this from users of other projects (sources below), not from a
  run of our own.
- xAI's docs say Grok Build is part of The X Subscription, with limited use on
  Free, and that old Cursor and SuperGrok plans go on unless changed. They don't
  spell out what a SuperGrok or X Premium+ plan gives in the terminal without
  combining accounts. Combining is permanent, so never tell anyone to do it just
  to use OpenComs.
- Grok Bot is a separate app. OpenComs doesn't use it.
- Commands and file changes: `grok -p` runs them without asking, so OpenComs
  refuses them (`--deny`) and offers it only tools that look things up
  (`--tools`) until the person allows more on Grok's page in the phone app. Why
  both: `NO_ACTING` in `packages/bridge/src/adapters/grok-tools.ts`.
- Connected (MCP) tools: `grok -p` uses them without asking (seen with one that
  reads, so assume it of all). It loads servers from the Claude and Cursor
  settings and from the account. So OpenComs refuses all of them except the ones
  the person allowed by exact name: on Grok's page in the phone app, or with
  `npx opencoms tools allow server__tool`. The phone lists what `grok inspect` and
  `grok mcp list-tools` name; servers from the account are in neither.
  `--permission-mode dontAsk` doesn't hold them back, and a refusal beats every
  `--allow` (tried with grok 2.0.25, December 24, 2026). From grok 2.1 on, nothing
  is opened until its patterns were checked. The refusals cover tools, not
  reading a server's resources: once one tool is allowed the servers run, and
  Grok can read what they offer that way. The person's own Grok sessions are
  untouched. Code: `packages/bridge/src/adapters/grok-tools.ts`.

## Usage, only where the vendor reports it

Phone app, Settings, Connection details. Checked December 22, 2026.

| | Where the numbers come from |
|---|---|
| Claude plan | Claude Code reports a limit while it answers (`rate_limit_event`): its state, reset time and, mostly when usage is high, a percentage |
| GitHub Copilot | The Copilot CLI (`account.getQuota`, the call GitHub's SDK documents) |
| OpenRouter key | OpenRouter's `GET /api/v1/key`, asked by the phone |
| ChatGPT plan | Not shared with other apps. The person sees it in ChatGPT, Settings, Usage |
| Grok plan | Grok Build prints it (`grok usage`, `grok about`). A Free account can be refused with usage left, so linking always sends a test message |
| Claude, OpenAI, Gemini, xAI keys | Not available to a normal API key |

OpenComs never estimates: the app says so where a vendor reports nothing.

## Phone-only ChatGPT (next step)

Sign in with ChatGPT needs a loopback redirect (`http://127.0.0.1:<port>/auth/callback`)
on the device that runs the browser. An Android app can do that itself (local
listener + Custom Tab), which would give ChatGPT on the watch with no computer.
OpenAI's docs only describe desktop loopback, so this needs a spike on a real
phone before we promise it.

## The other direction: your agent reaching your watch

Separate from the above: the Claude and ChatGPT apps can add the OpenComs
remote MCP URL (`npx opencoms mcp-url`, needs a hosted https relay or
`--tunnel`) as a custom connector, so the agent in those apps can
`notify_me`/`ask_me` on the watch, on the person's plan. Claude Code
**Channels** (an MCP server pushing messages into a live Claude Code session)
would let the watch talk into an open Claude Code session, but custom channels
still need `--dangerously-load-development-channels` in an interactive session
during the research preview, so it stays a later option.

## Sources

- Anthropic, Claude Code legal and compliance (authentication and credential use): https://code.claude.com/docs/en/legal-and-compliance
- Anthropic, Use the Claude Agent SDK with your plan: https://support.claude.com/en/articles/15036540-use-the-claude-agent-sdk-with-your-plan
- Anthropic, Channels reference: https://code.claude.com/docs/en/channels-reference
- OpenAI, Sign in with ChatGPT for open-source apps: https://developers.openai.com/siwc/token-sharing-open-source (sign-in, models-and-inference, profiles-and-sessions, preview-limitations subpages)
- OpenAI Help, Using your ChatGPT plan in other apps and sites: https://help.openai.com/en/articles/20001542-using-your-chatgpt-plan-in-other-apps-and-sites
- xAI, Cursor is now Grok Build: https://forum.cursor.com/t/cursor-is-now-grok-build/179623
- xAI, Grok Build plans: https://docs.grok.com/build/agents-window/help/account-and-billing/pricing ; combining accounts: https://docs.grok.com/x-subscription/unify-accounts
- The new sign-in link, seen by others: https://github.com/manaflow-ai/cmux/pull/84002 , https://github.com/paperclipai/paperclip/issues/23638
- xAI, Grok Build CLI: https://x.ai/news/grok-build-cli ; Grok in OpenCode: https://x.ai/news/grok-opencode
- GitHub, Copilot SDK authentication: https://docs.github.com/en/copilot/how-tos/copilot-sdk/auth/authenticate
- Gemini CLI terms: https://www.geminicli.com/docs/resources/tos-privacy
