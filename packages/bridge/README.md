# opencoms (bridge)

`npx opencoms` runs next to your AI agents, connects out to the relay (no open
ports), and puts each agent on your watch as a character (SPEC.md §2).

## Quick start

You need [Node.js](https://nodejs.org/en/download) 22 or newer (`node --version` says which one you have).

```bash
npx opencoms        # Mac or Linux
npx.cmd opencoms    # Windows
```

(On Windows, PowerShell blocks plain `npx` by default: "running scripts is
disabled on this system". `npx.cmd` works there without changing any setting,
so use it for every command below too.)

Run it on the computer, scan the QR with the phone app, and do the rest on the
phone: pick an agent, link the plan you already pay for, unlink it again. No API
keys. Leave the command running while you use the agents on this computer.

(From a clone: `pnpm install`, then `pnpm --filter opencoms dev`. Releasing:
docs/RELEASING.md.)

When the phone links an AI, the bridge installs the vendor's own CLI if needed
(the phone asks first and shows the exact command), starts the vendor's own
sign-in, and sends one test message. Copilot and Grok sign-ins finish on the
phone with a code; Claude and ChatGPT open in this computer's browser, because
those sign-ins have to finish there. ChatGPT through Codex can finish on the phone
too, see [Staying signed in](#staying-signed-in).

The phone can only ask for a fixed set of actions: link, unlink or cancel, for
one of the accounts or local agents below. It can't send a command to run. The bridge takes
these only over an encrypted pairing whose phone has proved it read the QR.

| Account | Plan it uses | How OpenComs connects | Command |
|---|---|---|---|
| Claude | Pro, Max, Team | Anthropic's unmodified Claude Code, signed in by you (`claude auth login`). Anthropic's terms allow this; OpenComs never sees Claude credentials. | `npx opencoms link claude` |
| ChatGPT | Plus, Pro | **Sign in with ChatGPT** with plan usage, which OpenAI offers to open-source, locally run apps. Browser sign-in, tokens stay in `~/.opencoms/chatgpt.json` (0600). Cap or disconnect it in ChatGPT Settings. | `npx opencoms link chatgpt` |
| ChatGPT (Codex) | Every plan, also Free, Go, Business and Edu | OpenAI's Codex CLI, signed in by you (`codex login`). In the phone app: **No Plus or Pro? Use Codex**. | `npx opencoms link chatgpt --codex` |
| Grok | X Subscription, SuperGrok, Cursor | xAI's Grok Build CLI (`grok login`, headless `grok -p`). | `npx opencoms link grok` |
| GitHub Copilot | Free, Pro, Pro+ | GitHub's Copilot CLI (`copilot login`, `copilot -p`). | `npx opencoms link copilot` |
| OpenCode | OpenCode Go, its free models, or any AI set up in it | OpenCode (`opencode acp`), with what you set up in it (`opencode auth login`, in a terminal). | `npx opencoms link opencode` |
| Kimi Code | Kimi membership | Moonshot's Kimi Code CLI (`kimi login`, `kimi acp`). On Windows it needs Git for Windows. | `npx opencoms link kimi` |
| Gemini | Google AI Pro, Ultra, or free | Google's own Antigravity CLI (`agy login`, `agy acp`), for personal Google accounts. Google may use what you send unless you turn that off in its settings. | `npx opencoms link gemini` |
| Microsoft 365 Copilot | Work or school, with a Microsoft 365 Copilot license | Microsoft's Copilot Chat API (preview). Browser sign-in, tokens stay in `~/.opencoms/microsoft365.json` (0600). **Not tested with a real account, and off until there is an app registration**: [how to add one](../../docs/subscriptions.md#microsoft-365-copilot). | `npx opencoms link microsoft365` |
| Copilot Studio | Work or school, for one agent built there | The way Microsoft documents for apps of your own. Browser sign-in, tokens stay in `~/.opencoms/copilot-studio.json` (0600). Billed by Microsoft to the agent's owner. **Not tested with a real account.** [What it needs](../../docs/subscriptions.md#copilot-studio). | `npx opencoms link copilot-studio` |
| Personal Copilot | personal Microsoft account | **Not possible.** Microsoft gives other apps no way to use it. | |

Agents that already run on this computer can be linked too, in the phone app or
with `npx opencoms link <name>`. Nothing gets installed or signed in: OpenComs
finds the agent here and sends it a test message. Its key stays on this computer.

| Agent | Where OpenComs looks | What it needs |
|---|---|---|
| OpenClaw (`openclaw`) | `OPENCLAW_GATEWAY_URL` and `OPENCLAW_GATEWAY_TOKEN`, else port and token in `~/.openclaw/openclaw.json` | `openclaw config set gateway.http.endpoints.chatCompletions.enabled true` |
| Hermes (`hermes`) | `127.0.0.1:8642`, key and port from Hermes' own `.env` | `API_SERVER_ENABLED=true` and an `API_SERVER_KEY` in that file, then `hermes gateway` |
| Ollama (`ollama`) | `127.0.0.1:11434`, or `OLLAMA_HOST` | a downloaded model |
| LM Studio (`lmstudio`) | `127.0.0.1:1234` | `lms server start` and a downloaded model |

One on another computer: `npx opencoms link openclaw --url http://192.168.1.20:18789`.
It asks for the token or key and keeps both in `~/.opencoms/config.json` on this
computer.

Hermes and OpenClaw can use the tools you gave them there. Hermes asks on your
phone and watch before it runs a command or script it finds risky; what that is,
its own settings say (`approvals` in its `config.yaml`; tried with Hermes 0.16,
0.19 and 1.1). On **Full auto** OpenComs
says yes to each of these requests, and Hermes still refuses a few by itself, such
as wiping a disk. There is no Auto to choose: Hermes' own check (`mode: smart`)
counts for everything Hermes does, so set it there. In Hermes 1.1 it's on unless
you set `mode: manual`. Hermes gives up on a request after five minutes (1.1:
`approvals.timeout`, 0.16: `approvals.gateway_timeout`) or one (0.19:
`approvals.timeout`). To get more time, raise that number, in seconds. In 0.16
nothing can be allowed once an answer has taken more than five minutes. A Hermes
without its runs API can't ask and refuses.

The computer has to be on for all of these (they run there). Details and sources:
[docs/subscriptions.md](../../docs/subscriptions.md).

## Pairing (no cloud)

```bash
npx opencoms                            # from this repo: pnpm --filter opencoms dev
```

It connects out to the OpenComs relay (hosted by the project on Cloudflare,
end-to-end encrypted), prints a QR, and waits. Scan it with the phone app. The
phone and computer don't need the same Wi-Fi, and nothing needs opening in a
firewall or router. The same QR also opens as a page in your browser
(`~/.opencoms/pair.html`, skip with `--no-browser`) in case your terminal cuts
it off, and the link is printed for pasting. No phone app yet? Pair a terminal
stand-in instead:

```bash
npx opencoms simulate 'opencoms://pair?...'    # the link printed under the QR
```

It also shows what an agent asks before it acts. Answer with `/allow` or `/deny`.

Other ways to connect:

- `npx opencoms --local`: same-Wi-Fi mode. The relay runs inside the bridge on
  port 8787 and the phone connects to your computer directly, still end-to-end
  encrypted. This is also the automatic fallback if the hosted relay can't be
  reached.
- `npx opencoms --relay https://relay.example.com`: your own relay
  (packages/relay). `OPENCOMS_RELAY=<url>` changes the default.
- `npx opencoms --tunnel`: the built-in relay over a Cloudflare quick tunnel
  (install `cloudflared`; the URL changes every run).

## Updates

While it runs, OpenComs looks on npm for a newer version about every 6 hours and
switches to it in a pause of 10 minutes, or when you tap **Update computer now**
in the phone app. It installs only packages that npm's signed provenance shows
were built by this repository's release workflow, keeps them in
`~/.opencoms/versions`, and goes back to the last working version if a new one
can't connect. Your pairing and links stay.

Turn it off with `npx opencoms --no-update` or `OPENCOMS_NO_UPDATE=1`. Versions
before 0.1.2 can't do this: run `npx opencoms@latest` once.

## When something goes wrong

`npx opencoms logs` prints what OpenComs noted on this computer: connections, errors
and how long answers took, but not your messages. It is kept in
`~/.opencoms/logs/computer.log` (at most 2 MB) and never sent anywhere. The phone and
the watch keep their own once you turn on **Settings > Developer > Debug log** in the phone app;
**Send the log** there makes one file of both. All three use the same way of writing
the time, so they can be read side by side.

## Staying signed in

OpenComs looks at every sign-in it uses two minutes after it starts and then every
6 hours. If a message fails because of the sign-in, you see that at once. Once a day it also asks ChatGPT and Codex
whether theirs still holds; they renew it when it has run out. The agent it is about sends
a message to your phone and watch:

- a week before a sign-in ends, and again on the last day, if its maker says when it ends
- when it has ended, after a second look at least five minutes later

Each is said once. **Sign in** in the phone app then starts the vendor's own sign-in
here. A sign-in that still works is kept until the new one is done.

| | When it ends |
|---|---|
| Claude | On a fixed day that is set when you sign in. Using it doesn't move that day. `claude auth status` shows it |
| ChatGPT, Codex, Grok, Copilot, Gemini | Their makers don't say. You hear about it when it has ended |

**Nobody sits at this computer?** Claude's and Gemini's sign-ins have to finish in a
browser here, and OpenComs never takes or passes on a sign-in code for them. If you
have a page that shows this computer's screen (noVNC, for example), tell OpenComs once:

```
npx opencoms screen https://my-server.example/screen
```

The phone then has a button that opens it. Protect that page well: whoever opens it
controls this computer. OpenComs needs `DISPLAY` set to that screen to open a browser on it.
Codex shows a link and a code on the phone instead, once device codes are
turned on in ChatGPT's security settings.

If the computer itself is off, it can't tell you. The phone can: **Settings > Devices >
your computer > Tell me if it stops**.

## Keep a laptop awake

Your agents answer only while the computer is awake. **Settings > Devices > your computer > Keep it awake**
in the phone app keeps it from going to sleep by itself while OpenComs runs and it is plugged in. It's off
until you turn it on, and changes none of your power settings. On battery the computer sleeps as always, and
closing the lid still puts most laptops to sleep. It uses `SetThreadExecutionState` on Windows (through
PowerShell) and `caffeinate` on a Mac. Linux has no switch for it: there, use your desktop's power settings.

## Start with the computer

Off until you turn it on: **Settings > your computer > Start with the computer** in
the phone app, or `npx opencoms startup on` (`off`, or neither to see how it is).
OpenComs then runs from the next time you sign in, without a window, and needs no
administrator. It never starts next to a copy that is already running, and running
`npx opencoms` yourself still takes over and shows you what it says.

| | what is added | turned off there |
|---|---|---|
| Windows | `OpenComs` in your own `Run` registry key | Task Manager > Startup apps |
| Mac | `~/Library/LaunchAgents/opencoms.plist` | System Settings > General > Login Items |
| Linux (systemd) | `~/.config/systemd/user/opencoms.service` | `systemctl --user disable opencoms` |

On Linux systemd also starts it again after a crash. If you turned this on before version 0.1.31, turn it
off and on once to get that. To have it run while nobody is signed in: `loginctl enable-linger`.

Each starts a small copy of the launcher in `~/.opencoms/start`, which runs the
newest version. Turning it off removes all of this. On Mac and Linux it remembers
the `PATH` you had when you turned it on, so turn it off and on again if an agent
you install later isn't found. API keys in environment variables aren't saved, so
agents that need one (`OPENROUTER_API_KEY`, `XAI_API_KEY`) are only there if your
system sets it for every program. Not available with `--local` or `--tunnel`.
On a Mac, a second settings folder (`OPENCOMS_HOME`) gets its own entry,
`opencoms-<8 characters>.plist`; on Windows and Linux it can't start by itself.

## Agents (found automatically, in this order)

| agent | id | auth | needs |
|---|---|---|---|
| Claude Code | `claude-code` | your plan | `claude` on PATH and signed in. Headless `claude -p`, one session per thread, kept running between messages (up to 3; all but the latest close after 30 quiet minutes) and started before the first message. Replies are sent sentence by sentence. |
| ChatGPT | `chatgpt` | your plan | `npx opencoms link chatgpt`. Responses API, `store:false`, history sent each turn. `CHATGPT_MODEL` to pin a model. |
| Codex | `codex` | your plan | `codex` on PATH and signed in with ChatGPT. What it may do on this computer is chosen on the phone, see [Allow or deny from the phone](#modes). `codex app-server` stays open between messages, so replies are quick and streamed (`codex exec --json` if that can't start). Quick questions get brief thinking (`low`); when Codex says a message is real work, it does the job with your own Codex setting. `"codex": { "effort": "config" }` in the config always uses your setting, `"high"` and so on always that. |
| Grok | `grok-build` | your plan | `grok` (Grok Build) on PATH and signed in. `GROK_BUILD_MODEL` to pin a model. |
| Copilot | `copilot` | your plan | `copilot` on PATH and signed in. One Copilot session per thread (`--session-id`). |
| Microsoft 365 Copilot | `microsoft365` | your work or school plan | an app registration and `npx opencoms link microsoft365`. One Microsoft conversation per thread. Words only: it does nothing on this computer. |
| Copilot Studio | `copilot-studio` | your work or school account | its connection string and an app registration, see above. One Microsoft conversation per thread; after a restart it starts a new one. It gets your words only, not the watch style instructions. |
| OpenClaw | `openclaw` | local | gateway at `OPENCLAW_GATEWAY_URL` (default `http://127.0.0.1:18789`) with `gateway.http.endpoints.chatCompletions.enabled: true`; `OPENCLAW_GATEWAY_TOKEN`, `OPENCLAW_AGENT`. Its other agents show up too. The names, the main agent and each one's model and thinking come from OpenClaw itself; `OPENCLAW_AGENT` picks another main one. |
| OpenRouter | `openrouter` | API key | `OPENROUTER_API_KEY` (`OPENROUTER_MODEL`, default `openrouter/auto`) |
| Grok (API key) | `grok` | API key | `XAI_API_KEY` (`XAI_MODEL`, default `grok-4.7`) |
| Echo | `echo` | | nothing; replies with what you said. For testing pairing. |

### Allow or deny OpenClaw requests from the phone

Off by default. Turning on "Ask me on this phone" (Settings > OpenClaw in the phone app) makes the bridge join the gateway as its own device with one permission, `operator.approvals`. That covers every plugin approval on that OpenClaw. OpenClaw must accept the device once: `openclaw devices approve <request id>`, with the id the phone shows. Its key is `openclawKey` in `~/.opencoms/config.json`, and turning the switch off deletes it. To remove the device from OpenClaw too, use `openclaw devices`.

Other places that show approvals, such as Telegram, keep working. The first answer counts, and no answer in time means no.

Claude Code asks on the phone each time before it does something it needs permission for, and waits up to an hour; no answer means no. Reading files in its workspace and harmless commands such as `ls` need no permission. Rules saved in Claude Code's own settings on this computer (`permissions.allow`) still apply.

<a id="modes"></a>On Claude's page the phone can choose another mode, for everything asked from phone and watch. The choice is `modes` in `~/.opencoms/config.json`, and pairing another phone goes back to Ask.

- **Ask**: as above.
- **Auto**: Claude Code's own [auto mode](https://code.claude.com/docs/en/permission-modes). Anthropic's safety check looks at each risky step. A step it stops goes to the phone as Allow or Deny, while Claude goes on with the rest. Allow tells Claude that you allow exactly that step, once; the check looks again and can still refuse a few things. After three stops in a row Claude waits for your answer. If the check isn't available, the bridge goes back to Ask.
- **Full auto**: Claude Code's `bypassPermissions`. Nothing is checked except connectors (below), so text in an email or on a web page can make Claude do things. Claude Code still asks before it deletes a home folder or a whole disk, and it doesn't offer this mode to root.

Codex has the same three. They replace its own sandbox and approval settings for what is asked from phone and watch, and a new choice counts from the next message.

- **Ask**: Codex looks around in its read-only sandbox. Changing a file, going online or using a tool that acts goes to the phone.
- **Auto**: Codex works in its folder by itself, with the extra folders and network access your config gives it. Anything beyond that goes to OpenAI's [automatic review](https://developers.openai.com/codex/agent-approvals-security), which allows or refuses it.
- **Full auto**: no sandbox and no questions. This is where Codex starts if your own config already says `sandbox_mode = "danger-full-access"` and `approval_policy = "never"`; otherwise it starts at Ask.

<a id="connectors"></a>**Mail, calendar and other connectors.** What a person connected to their Claude account (claude.ai connectors) or ChatGPT account (Codex apps) works here too. In every mode, also Full auto: what only reads goes ahead without a question, and everything else asks on the phone and watch. The connector itself says which of its tools only read; a tool that doesn't say counts as one that changes something.

- Claude: an `ask` rule for `mcp__claude_ai_*` that OpenComs gives to its own `claude`. Rules that allow such a tool in Claude Code's settings don't skip the question. MCP servers added on the computer itself follow the mode, as before.
- Codex: `apps._default` settings for its own `codex app-server`. An app or tool that the person set differently in Codex's config, for example with "don't ask again", keeps that. A Codex that is too old for this, or that has to run as `codex exec`, works without apps.
- Tried December 27, 2026 with claude 2.1.358 and codex 0.180.0 and a pretend mailbox, not with a real account.

A company or an app can forbid Codex to ask, with `allowed_approval_policies = ["never"]` in `/etc/codex/requirements.toml` or `C:\ProgramData\OpenAI\Codex\requirements.toml`. OpenComs keeps to that: each mode keeps its sandbox, what would need an OK is refused, and apps from the ChatGPT account are off. The phone says so on ChatGPT's page.

If `codex app-server` can't start, Codex can't ask: it keeps the sandbox of the chosen mode, and what would need an OK doesn't happen.

Copilot has them too, under its own names Manual, Assisted and Allow All. OpenComs sets them for its own conversations, and a new choice counts from the next message. For that the bridge talks to `copilot --acp`, the [interface editors use](https://docs.github.com/en/copilot/reference/copilot-cli-reference/acp-server), because `copilot -p` can't stop to ask. If that doesn't start, `copilot -p` runs in the chosen mode, and what would need an OK doesn't happen.

- **Ask**: looking around in its folder is free. Commands that change something, file changes and anything outside the folder go to the phone.
- **Auto**: GitHub's [assisted permissions](https://docs.github.com/en/copilot/concepts/agents/allowing-safe-commands). A model checks each step, and what it doesn't allow goes to the phone.
- **Full auto**: nothing is checked. This is where Copilot starts if `COPILOT_ALLOW_ALL` is set on the computer.

OpenCode, Kimi Code and Gemini run through the same interface (`opencode acp`, `kimi acp`, `agy acp`). If that can't start or can't be set to ask, they don't answer.

- **OpenCode** does everything without asking unless its settings say otherwise. So OpenComs brings two agents of its own for its own process (`OPENCODE_CONFIG_CONTENT`): one that asks, whatever the person's settings allow, and one for **Full auto**. There is no Auto, because OpenCode has no safety check of its own. While it asks, it can't start helper agents, since those follow their own rules.
- **Kimi Code** has all three, as its own Default, YOLO and Auto. In **Auto** it does routine work by itself and asks about risky steps. "Always allow" rules in Kimi's own config still count.
- **Gemini** has Ask and Google's own Auto, which needs the sandbox of Google's tool; without it the bridge asks and logs why. "Allow" rules in its own settings still count, and files in the system's temp folder need no OK. If those settings say `"toolPermission": "always-proceed"`, the bridge doesn't use it.

Grok has no choice: grok 2.0.25 never asked through that interface, whatever mode it was started in (tried December 25, 2026). It also follows the `defaultMode` in Claude Code's settings. So OpenComs has Grok refuse every command and file change until the person turns on "Change things on my computer" on Grok's page (or runs `npx opencoms tools allow commands`). After that it acts without asking. While it is off, OpenComs also looks once at what a Grok version it doesn't know would offer its model, and doesn't start one that could still change something. Connected tools have their own switches and are off as well. A computer where Grok was already in use when this arrived keeps it on until the person changes it; pairing another phone turns it off.

OpenClaw keeps 512 characters and five recipients of a plugin's request. A plugin that asks through `before_tool_call` can give OpenComs the rest from a route behind the gateway's sign-in (`auth: "gateway"`): `GET /opencoms/approval?call=<toolCallId>` answers `{title, summary, text, to?}` while the request is open, with the same title and description it gave OpenClaw. Without it, a request that looks cut off can only be denied from OpenComs.

`agents.list.result` tells the phone each agent's `vendor` and `auth`
(`subscription`, `api-key` or `local`).

**Pictures and files.** Claude, ChatGPT, Codex, OpenClaw, OpenRouter and Grok (API
key) take pictures, PDFs and text files from the phone where their service does
(OpenClaw and Grok: pictures and text; OpenRouter: videos too, if the model can).
Claude can also send any file from this computer, by writing `![name](path)`.
Files go through the relay encrypted, in pieces, up to 25 MB each. They are kept
in `~/.opencoms/files` and deleted after a week. When the phone shows markdown,
agents are told so; only the opening of a reply is read aloud.

**The inbox.** Every agent is told how to leave the person a message or a question,
now or later ("ask me in 5 minutes"): it writes a block in its reply, and the bridge
sends it at that time (`src/mail.ts`). The person's answer goes to that agent as its
next message. What still has to go out, and questions without an answer, are kept in
`~/.opencoms/outbox.json`, so a restart doesn't lose them.

CLI agents run in `~/.opencoms/workspace`.

## What the agents are told

Every agent gets the same note with its instructions: what OpenComs is, what can be
shown there, how to leave a message in the inbox (`src/note.ts`). It stays the same from
message to message, because a tool like Claude Code starts anew when its instructions
change. An agent that can't know its model (ChatGPT, OpenRouter, Ollama...) also hears that.

- A message from the watch ends with the line `[watch]`, and the note asks for a short
  answer to those. One from the phone has no such line and gets a normal answer.
- The person can add words of their own in the phone app (Settings, Agents, "How they answer"),
  for all agents and for one. They stand after the note, count more than it, and work from
  the next message on, also in a running conversation. The last ones are kept in `wishes` in
  `~/.opencoms/config.json`.
- Agents the person switched **Interactive screens** on for also hear how to build a screen
  (SPEC.md, "Screens"). The phone says so with `screen` in `shows`.
- An agent built in Copilot Studio gets none of this: its maker wrote its instructions.

## Using the phone and watch

Claude Code and Codex can start a timer, set an alarm, open directions or a settings page, fill in a calendar entry or a
text, fill in the page that adds an MCP server (never the key), play, pause and skip music, set the volume, switch Do Not Disturb, see the battery, volume and next alarm, and start a new chat when asked in any words (`src/hands.ts`). The person switches this on for each agent in the phone
app; until then the agent isn't told and gets no tools. The tools are an MCP server on 127.0.0.1 that starts with the
bridge. Each agent's program gets its own key for it, in an environment variable. An agent can use the device only while it
answers a message from there, only over an encrypted pairing, and hears whether it was really done. SPEC.md §3, "Doing
things on the device", has the rules.

## Model and thinking

The phone can choose each agent's model and how long it thinks (Settings, then the agent). The lists come from the vendor's own tool or account on this computer: Claude Code, Codex, ChatGPT, Grok and Copilot. The choice is kept in `models` in `~/.opencoms/config.json` and goes along with each message, so your own settings for these tools stay as they are.

A computer set up for the first time starts with a mid-level model and low thinking, because that is faster (`quick` in the config). One that was already in use keeps what it had until you choose. For Codex without a choice, quick questions get low thinking and real work gets your own setting. With a level above low chosen, real work gets that level. With low, everything does.

The commands that list and set these: `src/adapters/`. Which model counts as mid-level: `recommend` in `src/models.ts`.

## Commands

```
npx opencoms                        run it; pair with the phone the first time
npx opencoms [--relay URL | --local] [--agent id] [--new]

Without the phone:
npx opencoms link <account>         claude | chatgpt [--codex] | grok | copilot | microsoft365 | copilot-studio
npx opencoms accounts               which subscriptions are linked
npx opencoms unlink <account>       stop using that subscription
npx opencoms setup                  show a new pairing code, then run
npx opencoms info [--test]          phone, relay, every agent and what it can do, and what needs a look (no keys in it)
npx opencoms say "Build done"       message your wrist (scripts, cron, CI)
npx opencoms say "Disk is full" --agent claude-code --urgent "The server is down"   can ring the phone
npx opencoms ask "Deploy?" --options "Yes,No"
npx opencoms simulate <link>        terminal phone
npx opencoms mcp-url                personal MCP connector URL (keep it private; --new replaces it)
npx opencoms reach on|off            lets your other chats with agents on this computer message you (also a switch in the phone app)
npx opencoms screen <address>|off   a page that shows this computer's screen, to finish sign-ins from the phone
npx opencoms relay                  standalone relay
npx opencoms reset                  forget the pairing and its key, here and at the relay
```

State lives in `~/.opencoms/config.json` (keys, pairing; mode 600). Set
`OPENCOMS_HOME` to use another folder.

A message that was still being worked on when OpenComs stopped isn't run again
after the restart. You're told, and can send it again. `begun.json` in the same
folder holds the ids of messages an agent was given (no text) for 8 days. One
sent while the computer was off runs once, as soon as it's back.

Each agent has one conversation that goes on until the person says "start a new
chat", on the watch or the phone, or taps **New chat** in the agent's menu. The
bridge answers that itself (`src/chats.ts`), for every agent the same way, and the
agent gets a new conversation with the next message. What it was still doing goes
on. `chats.json` in the same folder holds the ids of the new conversations.
Memory an agent keeps by itself, outside the chat, isn't touched. A sentence that
only mentions a new chat goes to the agent as always.

One bridge runs per folder. Start it again in another window and the first one
stops and the new one takes over. Versions before 0.1.2 don't know this: close
their window yourself.

## Library

`Bridge`, `DeviceClient` (the fake device used by tests and `simulate`, and a
reference for the Android client), `RelayLink`, `BodyCrypto`, and the adapters
are exported from the package. Tests: `pnpm --filter opencoms test`.
