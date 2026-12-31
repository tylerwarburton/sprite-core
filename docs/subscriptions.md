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
| **ChatGPT** (OpenAI) | Plus, Pro | **Yes, directly** | "Sign in with ChatGPT" with plan usage. OpenAI opened it to open-source and locally run apps without an application; OpenComs is both. Loopback PKCE sign-in, then the Responses API with the person's token. For every other plan (Free, Go, Business, Edu, Enterprise): the Codex CLI (`codex login`), which [OpenAI includes in all ChatGPT plans](https://help.openai.com/en/articles/11369540). The phone offers it as **No Plus or Pro? Use Codex**. | Yes today (see "Phone-only ChatGPT" below) |
| **Grok** (xAI) | X Subscription, SuperGrok, X Premium+, Cursor (now "legacy Grok Build" plans) | **Yes, through Grok Build** | The bridge runs xAI's `grok` CLI (`grok login`, headless `grok -p`), which takes a Grok or a Cursor account. See "Grok and Cursor" below. xAI ships headless mode and ACP for building your own bots and orchestration on it. Direct OAuth for third-party apps exists only for OpenCode so far. | Yes |
| **GitHub Copilot** | Free, Pro, Pro+ | **Yes, through Copilot CLI** | The bridge runs GitHub's `copilot` CLI (`copilot login`, `copilot -p`). GitHub's Copilot SDK documents apps using the signed-in user's subscription. | Yes |
| **OpenCode** | OpenCode Go, free models, or any AI the person set up in it | **Yes, through OpenCode** | The bridge runs `opencode acp`, the interface OpenCode documents for other apps. Its Go plan is meant for coding agents, and here it's OpenCode itself that uses it. The free models may use what is sent to them for training. | Yes |
| **Kimi Code** (Moonshot) | Kimi membership | **Yes, for personal use** | The bridge runs Moonshot's `kimi` CLI (`kimi login`, `kimi acp`). Its [guidelines](https://www.kimi.com/code/docs/en/kimi-code/community-guidelines.html) allow interactive, personal use from other tools. They rule out scripted batch runs, reselling, sharing an account and hiding which tool is asking. | Yes |
| **Gemini** (Google) | AI Pro, Ultra, or free | **Yes, through Antigravity CLI** | The bridge runs Google's unmodified `agy` CLI (`agy login`, `agy acp`). Since about November 30, 2026 its terms allow that. For personal Google accounts, not Workspace. See "Gemini" below. A free Google AI Studio API key works too. | Yes (with a key, no) |
| **Microsoft 365 Copilot** | Work or school, with the license | **Built, not tested** | The bridge asks Microsoft's Copilot Chat API with the person's own sign-in. See "Microsoft 365 Copilot" below. | Yes |
| **Personal Copilot** | personal Microsoft account | **No** | No API, and [its terms](https://www.microsoft.com/en-us/microsoft-copilot/for-individuals/termsofuse) forbid tools and programs. GitHub Copilot works, and has a free plan. | |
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
- **Gemini:** never take the sign-in (OAuth token) out of `agy`, change the tool,
  use it as a bare model for another agent, or share one account between people.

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
| Kimi Code | On the phone: Kimi's page plus a one-time code |
| OpenCode | In a terminal on the computer: `opencode auth login` asks which AI to use. The phone says so |
| ChatGPT through Codex | On the phone: OpenAI's page plus a one-time code (`codex login --device-auth`), if the person turned device codes on in ChatGPT's security settings |
| Claude, ChatGPT, Microsoft 365, Gemini | In the computer's browser; the vendor's sign-in has to finish there. The phone can open a page with the computer's screen (`npx opencoms screen`), so it can be done from the phone |

Claude and Google also have sign-ins that end with a code to paste. OpenComs doesn't take
that code: Anthropic forbids others to "collect, store, or intermediate" sign-ins.

## How long a sign-in lasts

Checked December 29, 2026.

- **Claude:** until a fixed day, set at sign-in. Use doesn't extend it
  ([Claude Code, authentication](https://code.claude.com/docs/en/authentication)).
  `claude auth status --json` gives it as `loginExpiresAt` (from 2.1.318). It can end up
  to three days earlier, so OpenComs warns with those three days taken off. The one-year
  token of `claude setup-token` works without the person's connectors, so it isn't offered.
- **Codex:** renews itself while it is used ([OpenAI](https://learn.chatgpt.com/docs/auth)).
  OpenComs asks it once a day whether the sign-in holds, and never forces a renewal: the
  old one stops working then, which can sign out another Codex that shares it
  ([OpenAI](https://learn.chatgpt.com/docs/auth/ci-cd-auth.md)). No end date is published.
- **Grok, GitHub Copilot, Gemini:** no lifetime found in their makers' documentation.

OpenComs warns before an end it knows and says when one has ended: "Staying signed in" in
[the bridge's README](../packages/bridge/README.md#staying-signed-in).

Unlinking makes OpenComs stop using the account. It deletes the ChatGPT and
Microsoft 365 sign-ins, which OpenComs made, and leaves the person's own CLI sign-ins alone.

The phone onboarding is: Welcome → pick your AIs → pair the computer → all of them
link one after another → say hello from the watch. Each AI also has its own page,
which offers:

1. **Use my plan** for Claude, ChatGPT, Gemini, Grok, Copilot: pairs the computer if
   needed, then links as above. The first run starts with this by itself, except where
   there is something to know first (Gemini, OpenCode): that agent's row says it and
   waits for "Link".
2. **Use an API key instead**: the existing paste-and-verify screen, with the
   note that keys bill separately from the plan (Gemini: free, with limits).
3. For a personal Copilot, a plain sentence saying why it can't be linked.

Copilot is one entry that asks which one is meant, because its products have
separate accounts.

## Gemini

Checked December 27, 2026. Tried with the real `agy` 1.6.2 on Linux against a
stand-in model; nobody has used it with a real Google account yet.

**What is run:** Google's own Antigravity CLI, `agy`, as Google ships it, through
its Agent Client Protocol interface (`agy acp`). The person signs in with
`agy login`. OpenComs is the screen: it never reads, stores or passes on that sign-in.

**Google's words**, read December 27, 2026:

- [Antigravity terms](https://antigravity.google/terms), section 6: "running the
  unmodified Antigravity harness through its supported interfaces", "such as
  wrapping it with a third-party user interface (e.g., via agent client
  protocol)", "is permitted".
- [Antigravity FAQ](https://antigravity.google/docs/faq): "Running the unmodified
  Antigravity harness through its supported interfaces is permitted."
- Still not allowed: "using entitlements or credentials (such as OAuth tokens)" in
  other software, "modifying or bypassing the Antigravity runtime", using it as "a
  raw model proxy", and "sharing, pooling, or reselling individual entitlements".
- Breaking the terms can suspend Antigravity access, with "no impact on your
  broader Google account".

**Since when:** Google's page has no date. The change was
[reported on November 30, 2026](https://9to5google.com/2026/11/30/google-antigravity-terms-account-bans/).
Before it, consumer plans didn't cover this, and Google had suspended accounts. This
page said so until then. Read the terms again before each release.

- Unless the person turns it off, Google may use what they send to improve the
  tool. The phone says so before it links.
- `agy` asks before it changes a file or runs a command. Rules the person saved in
  its settings still apply, and files in the system's temp folder need no OK. With
  `toolPermission: always-proceed` in those settings it would never ask, so then
  the bridge doesn't use it and says how to change that.
- Connected tools ask too, each time, also the ones that only read. To let one run
  without asking, the person adds it to the rules in
  `~/.gemini/antigravity-cli/settings.json`:
  `"permissions": {"allow": ["mcp(server/tool)"]}`. Tried with 1.6.2.
- Auto is Google's own. It needs `agy`'s sandbox, and without it OpenComs asks
  and writes `agy`'s reason in its log. Linux can block that sandbox, as Ubuntu does
  for programs without rights of their own. Auto itself hasn't been seen working yet.
  Full auto isn't offered: `agy` takes it only when it starts.

## Microsoft 365 Copilot

Checked December 27, 2026. Written from Microsoft's documentation; nobody has
used it with a real account yet, and the phone says so.

- **Who:** work and school accounts with a Microsoft 365 Copilot license.
  Microsoft lists personal accounts as not supported. Whether the small-business
  "Copilot Business" plans count isn't stated; one user
  [reports](https://learn.microsoft.com/en-us/answers/questions/5706038/microsoft-365-copilot-retrieval-api-errors-with-au)
  that they do for the related Retrieval API, some hours after buying.
- **How:** `POST /beta/copilot/conversations` and `.../chat` on Microsoft Graph,
  at no extra cost with the license. It answers with text and takes no actions.
- **Admin:** it needs seven read permissions (`GRAPH_SCOPES` in
  `accounts/microsoft-auth.ts`), and an admin of the organization has to
  approve them. They cover mail, chats and files, which is what Copilot answers
  from. OpenComs itself calls only the Copilot addresses.
- **Preview:** Microsoft may change or stop it, says it isn't for production, and
  allows only apps where a person asks, no bots. Read its terms again before a
  public release.

It stays off until there is an app registration, because an app needs one to
sign people in. In the [Microsoft Entra admin center](https://entra.microsoft.com),
under App registrations:

1. New registration, for accounts in any organizational directory.
2. Redirect URI: "Mobile and desktop applications", `http://localhost`.
3. API permissions, Microsoft Graph, Delegated: the seven from `GRAPH_SCOPES`.
4. Copy the Application (client) ID. It isn't a secret. To use it on one
   computer: `npx opencoms link microsoft365 --client <client ID>`. For everyone:
   `CLIENT_ID` in the code. No client secret.

Not used: **Work IQ**, which bills each question in Copilot Credits on top of the
license.

## Copilot Studio

Checked December 29, 2026. Written from Microsoft's documentation and its own
open source client; nobody has used it with a real account yet, and the phone
says so.

- **Who:** anyone a [Copilot Studio](https://copilotstudio.microsoft.com) agent
  is shared with, signed in with a work or school account. One agent per
  computer for now.
- **How:** the way Microsoft documents for
  [apps of your own](https://learn.microsoft.com/en-us/microsoft-copilot-studio/publication-integrate-web-or-native-app-m365-agents-sdk),
  with the person signed in. It may act, but only as its maker set it up, and
  not on this computer. Answers that are only a card can't be shown.
- **Cost:** Microsoft bills the organization in Copilot Credits: $0.01 each
  through Azure, or packs of 25,000 a month. An answer takes 1 to 10 or more. A
  Microsoft 365 Copilot license doesn't cover agents used from other apps, and a
  Copilot Studio trial can't publish an agent.

It needs three things from the organization that owns the agent:

1. The agent, published. On its page under Channels > App, copy the "Connection
   string".
2. In the [Microsoft Entra admin center](https://entra.microsoft.com), App
   registrations > New registration, for accounts in this organization only, with
   the redirect URI "Mobile and desktop applications", `http://localhost`. Copy
   the Application (client) ID and the Directory (tenant) ID. No client secret.
3. There, API permissions > Add > APIs my organization uses > Power Platform API >
   Delegated > `CopilotStudio.Copilots.Invoke`, and grant it.

Then, on the computer:

```
npx opencoms link copilot-studio --url "<connection string>" --client <client ID> --tenant <tenant ID>
```

None of the three is a secret. After that the phone can sign in and link it too.
OpenComs sends the sign-in only to Microsoft's `*.environment.api.powerplatform.com`.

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

Phone app, Settings, Developer, Connection details. Checked December 22, 2026.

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
- OpenCode, ACP: https://opencode.ai/docs/cli/acp/ ; Go plan: https://opencode.ai/docs/go/ (Dec 27, 2026)
- Kimi Code, community guidelines: https://www.kimi.com/code/docs/en/kimi-code/community-guidelines.html (Dec 27, 2026)
- xAI, Cursor is now Grok Build: https://forum.cursor.com/t/cursor-is-now-grok-build/179623
- xAI, Grok Build plans: https://docs.grok.com/build/agents-window/help/account-and-billing/pricing ; combining accounts: https://docs.grok.com/x-subscription/unify-accounts
- The new sign-in link, seen by others: https://github.com/manaflow-ai/cmux/pull/84002 , https://github.com/paperclipai/paperclip/issues/23638
- xAI, Grok Build CLI: https://x.ai/news/grok-build-cli ; Grok in OpenCode: https://x.ai/news/grok-opencode
- GitHub, Copilot SDK authentication: https://docs.github.com/en/copilot/how-tos/copilot-sdk/auth/authenticate
- Microsoft, Copilot Chat API: https://learn.microsoft.com/en-us/microsoft-365/copilot/extensibility/api/ai-services/chat/overview ; terms: https://learn.microsoft.com/en-us/legal/m365-copilot-apis/terms-of-use
- Google, Antigravity terms: https://antigravity.google/terms ; ACP: https://antigravity.google/docs/ide/extensions/acp
