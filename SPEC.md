# OpenComs build spec (v0.1)

Working name: **OpenComs** (may change). Open source, MIT.
Tagline: *All your AI agents on your wrist. One tap, no setup.*

This file is the contract every contributor (human or agent) builds against.
If you need to change it, change it here first in its own PR.

## 1. What we're building

A pager / walkie-talkie for your AI agents, on your watch.

- Each agent you use (Claude, ChatGPT/Codex, Gemini, Grok, OpenRouter models, OpenClaw, Hermes, any MCP agent) appears under **its own real name** as an animated badge with its own colours, voice and states. You turn the dial to switch between them on the watch. (Decided Dec 20: no invented characters; agent-chosen custom names are a later, detected feature.)
- **You → agent:** hold to talk, release. The message goes out. The character shows it's working.
- **Agent → you:** a notification arrives with the character's face. Tap play: you hear its voice reply while it animates, plus any visuals it sent. Reply the same way.
- **Not** a live call. Asynchronous, like a pager. Live voice may come later.
- Agents can also reach you on their own (task done, question for you) through MCP tools.

### Priorities (in order)
1. UX: zero friction, first reply in under 2 minutes from install, no login forms on the watch.
2. Useful: short conclusion-first replies, text as well as voice, continue on phone.
3. Fast: character reacts instantly (<100 ms) to every action; agent acknowledgement visible in <1 s.
4. Showy: it must look great in a side-by-side demo video.

### MVP scope (decided)
- Platforms: **Android phone + Wear OS only.** Apple later.
- Watch needs the phone nearby (LTE direct is a nice-to-have).
- First users: power users, then friends and family. Ship a pre-built APK plus `docs/AGENT_INTEGRATION.md` that an AI can follow to set everything up.
- One character per agent.
- Day-one agents: Claude, ChatGPT (via Codex), Grok, OpenRouter, OpenClaw.
- No "sign in with your Claude account". We integrate through the paths each platform already allows (see §4).
- Test devices: Galaxy Z Flip + Galaxy Watch7 (Samsung pair, available now); Pixel Watch + Pixel phone (reference pair, planned).

## 2. Components

```
 Watch (Wear OS) ──Data Layer── Phone (Android) ──HTTPS/WS + FCM── Relay (cloud) ──WS── Bridge (your computer / always-on box)
                                                                     │                    ├── OpenRouter (HTTP)
                                                                     │                    ├── OpenClaw gateway
                                                                     │                    ├── Claude Code (Channels / headless)
                                                                     │                    ├── Codex CLI (ChatGPT login)
                                                                     │                    └── Grok (xAI)
                                                                     └── Remote MCP endpoint ← Claude app / ChatGPT / Cursor / any MCP client
```

| Component | Path | Tech | Job |
|---|---|---|---|
| protocol | `packages/protocol` | TypeScript + JSON Schema (`apps/android/protocol` is the Kotlin copy, kept in step by hand and tested with the same fixtures; `apps/apple/OpenComsKit` is the Swift one) | The envelope and message types below. Single source of truth. |
| relay | `packages/relay` | TypeScript (Node, deployable to Fly/Cloudflare; self-hostable via Docker) | Mailbox per paired user, end-to-end encrypted envelopes, FCM push, remote MCP endpoint. Never sees plaintext or provider credentials. |
| bridge | `packages/bridge` | TypeScript, published as `npx opencoms` | Runs next to your agents. Connects out to the relay (no open ports). Adapters per agent. Local MCP server. Pairing QR. |
| android | `apps/android` | Kotlin, Gradle, one project with `phone` and `wear` modules sharing the package name `dev.opencoms` | Phone: pairing, inbox, history, TTS, settings, FCM. Watch: character carousel, hold-to-talk, inbox, playback, notifications, tile/complication. |
| characters | `characters/` | JSON + vendor logo files | Reply style and official logo per supported agent (§5). |

### Why this shape
- The phone can't hold a background connection reliably, and a sleeping watch can only be woken by push, so a small always-on **relay** is required. It is dumb on purpose: encrypted mailbox + push.
- Agents that use the person's own logins (Claude Code, Codex, OpenClaw) run on their computer, so the **bridge** runs there too. Watch-initiated chats to those agents need that machine on; OpenRouter and remote-MCP paths do not.

## 3. Protocol v0 (`packages/protocol`)

All traffic is JSON **envelopes**. Between devices and bridge, `body` is end-to-end encrypted (X25519 key agreement at pairing, XChaCha20-Poly1305); the relay routes on the cleartext header only.

```jsonc
{
  "v": 0,
  "id": "01J...",            // ULID, unique per envelope
  "ts": 1734650000000,       // ms epoch
  "pair": "p_...",           // pairing id (one per phone<->bridge pair)
  "from": "phone|watch|bridge|mcp",
  "type": "msg.user",        // see below
  "agent": "claude",         // character/agent id, when relevant
  "thread": "t_...",         // conversation id, optional
  "wake": true,              // optional: the person should be told now, see Rules
  "body": { }                // encrypted in transit
}
```

| type | direction | body |
|---|---|---|
| `agents.list` / `agents.list.result` | device → bridge → device | `[{id, name, kind, characterId, online, vendor?, auth?, primary?, takes?, usesDevice?}]`. `takes` lists the attachment kinds an agent understands; without it the phone offers none. `primary` marks the main one of several agents behind one vendor (OpenClaw); the watch leaves out that vendor's others. |
| `msg.user` | device → bridge | `{text?, audio?: {mime, b64 | ref}, attachments?, shows?, replyTo?, device?: "watch"|"phone", wishes?, can?}`. Watch transcribes on device by default; audio optional. |
| `status` | bridge → device | `{state: "received"|"thinking"|"working"|"done"|"error", note?, progress?: {done, total}, canStop?}` |
| `stop` | device → bridge | `{ref}`. Stop working on that `msg.user`. |
| `msg.agent` | bridge/mcp → device | `{text, segments: [{text, emotion?, audio?: {mime, ref}}], attachments?: [{kind: "image"|"video"|"audio"|"file"|"link"|"card", id?, name?, mime?, size?, width?, height?, durationMs?, thumb?, url?, title?, text?}], summary, urgent?, via?, problem?: {steps, url?, label?, fix?: "agent"|"retry"}}`. `summary` is plain text, never empty, ≤ 120 chars, for the notification and watch. |
| `urgent.stop` | phone ↔ watch | `{}`. The call was answered or put off on the other device. |
| `msg.read` | phone ↔ watch | `{ids}`. The person read these `msg.agent`s on the other device. |
| `msg.agent.part` | bridge → device | `{replyTo, seq, text, emotion?}`. A piece of a reply, sent while the agent is still writing. |
| `ask` | bridge/mcp → device | `{questionId, text, options?: string[], allowFreeText: bool, expiresAt, default, via?}` |
| `answer` | device → bridge/mcp | `{questionId, choice? , text?}` |
| `thread.new` | device → bridge | `{agent}` → returns `thread.new.result` |
| `thread.new.result` | bridge → device | `{thread, agent?}`. The agent has a new chat, whether a device or the person's own words asked for it. |
| `pair.accept` | phone → bridge | `{devicePub, proof}`, see §6 |
| `setup.get` | phone → bridge | `{}` → returns `setup.state` |
| `setup.do` | phone → bridge | `{session, action: "link"|"unlink"|"cancel"|"update"|"startup"|"awake"|"look"|"reach"|"page", vendor?, install?, switch?, again?, anyPlan?, on?}` |
| `setup.state` | bridge → phone | `{session, control, computer?, vendors: [{id, state, detail?, account?, plan?, canSwitch?, anyPlan?, usage?, runs?: {on, name?}, signIn?: {state, endsAt?}}], job?, jobs?, update?: {state, version?, note?}, startup?: {on, note?}, awake?: {on, note?}, reach?: {on, agents?, tools?: [{vendor, on}], note?}, looking?, screen?}`. Sent as an answer and whenever something changes. |
| `voice.get` | phone → bridge | No longer used. `{listen?, speak?, voices?}`: how many speech passes, and whether to send the voice list |
| `voice.state` | bridge → phone | No longer used. `{ref, available, listen?: string[], speak?: string[], expiresIn?, voices?: [{id, name}], note?}` |
| `approvals.get` | phone → bridge | `{}` → returns `approvals.state` |
| `approvals.do` | phone → bridge, watch → phone | `{session, action: "on"|"off"|"allow"|"deny"|"mode"|"tools"|"tool"|"acts"|"add"|"switch"|"remove", id?, seen?, agent?, mode?, tool?, to?: "on"|"off", server?: {name, url?, key?, header?}}` |
| `approvals.state` | bridge → phone → watch | `{session, access: "unavailable"|"off"|"connecting"|"waiting"|"on", request?, items: [{id, seen, agent?, agentName, title, summary, to?, toCount?, text?, expiresAt, canAllow, state}], modes?: [{agent, mode, offers, cantAsk?}], tools?: [{agent, state: "idle"|"looking"|"ready"|"failed", tools: [{name, on}], blocked?: "version"|"many", acts?, servers?: [{name, on}]}], connections?: [{agent, state: "idle"|"looking"|"ready"|"failed"|"unknown", servers: [{name, status: "ok"|"failed"|"signin"|"off"|"set"|"name", tools?, unasked?: "some"|"all", can?: ("switch"|"remove")[]}], add?: true, change?: {action, name, state: "working"|"done"|"failed", why?: "exists"|"address"|"agent"}}]}`. Sent as an answer and whenever something changes. |
| `models.get` | phone → bridge | `{}` → returns `models.state` |
| `models.set` | phone → bridge | `{session, agent, model?, effort?}` |
| `models.state` | bridge → phone | `{session, agents: [{agent, model?, effort?, models: [{id, name, about?, efforts?, thinks?, isDefault?, recommended?}]}]}`. Sent as an answer and whenever something changes. |
| `note.get` | phone → bridge | `{agent}` → returns `note.state` |
| `note.state` | bridge → phone | `{agent, note?}` |
| `file.get` | receiver → whoever offered the file | `{id, part}` |
| `file.part` | back | `{id, part, parts, b64}` or `{id, part, error}` |
| `device.do` | bridge → phone → watch | `{ref, action, ...}`. The agent does something on the device, see "Doing things on the device". |
| `device.did` | back | `{ref, state: "done"|"waiting"|"off"|"cant"|"late", look?: {device, screen?, battery?, charging?, volume?, alarm?, zone?}}`. What became of it. |
| `about` | phone ↔ watch | `{version, build?}`. The phone sends its own, the watch answers with its own. |
| `unsupported` | whoever got the message → sender | `{type, ref?}`: "I'm too old for that message." |
| other `pair.*` | setup | see §6 |

Rules
- Every `msg.user` gets a `status: received` within 1 s or the device shows "agent offline" and keeps it queued.
- The header is readable to the relay but not changeable. `v`, `id`, `pair`, `from` and `type` are associated data of the encrypted body, and `h` in the body proves `agent`, `thread` and `ts` (packages/relay/README.md). A receiver drops a message whose proof is wrong. A sender of `h` also ends the encrypted text with a line break, so a receiver that finds the line break but no `h` knows that the proof was taken off, and drops the message. Versions before `h` send neither, so a body without it counts until that side has sent its first one with `h`; from then on, and until the next pairing, it is dropped too. Only `setup.*` still counts without, because it names no agent and is how the phone updates a computer that went back to an older version. Messages to and from a connector agent have no such proof: the relay reads or writes those itself.
- One AI can write from several places: the paired computer, and its maker's servers through the relay's MCP address. The phone shows them as one agent. `via` (at most 24 characters, for example `Duet`) says where a message came from when that isn't the computer; it is a label to show, not proof of who sent it. `replyTo` on a `msg.user` names the `msg.agent` or `ask` it answers, and the phone sends it to whoever wrote that one. Without `replyTo` it goes to the agent on the computer.
- An agent is in one conversation at a time. `thread.new`, or a `msg.user` that says only "start a new chat" (the sentences are in `packages/protocol/fixtures/new-chat.json`), starts a new one: from then on the bridge puts every `msg.user` for that agent into it, whatever `thread` it carries, and remembers that over a restart. `thread.new.result` follows the last message of the old chat, and the phone draws its line there; it may come twice with the same `thread`, which counts once. What the agent was still doing, and questions it asked, stay with the old conversation and still arrive. Old messages stay on the phone. A phone does the same by itself for agents whose key it holds, and it never takes that sentence for the answer to an open question.
- `wake: true` asks the relay to wake a phone that isn't listening. The bridge sets it only on something the person should see now (a finished answer, a question, a new request for their OK), because Google slows down an app whose urgent pushes show nothing. The push itself says only that there is mail. `wake` isn't encrypted or authenticated, so it must never decide anything but whether to push. The relay also wakes for `msg.agent` and `ask` without it, for older bridges.
- `progress` counts the steps of the plan the agent made itself, and is left out when it has none; nobody estimates it. `canStop: true` says that `stop` works for this message, so an older bridge gets no Stop button. `stop` ends only the message it names. One that is already finished stays as it is. The bridge ends a stopped message with a `msg.agent` that says so and `status: done`, never with a `problem` or an error. What the agent did before stays done.
- `urgent` on a `msg.agent` says in at most 80 characters why it can't wait. The phone then rings like a call, with Answer and Later, but only for agents the person has allowed to, at most 5 times in 10 minutes and 30 times in 24 hours, whoever sends. The phone enforces that. Otherwise, and on a phone that doesn't know `urgent`, it is a normal message. The sender may count too, so that it can tell the agent. The phone passes `urgent` to the watch only when it rings itself. Answer or Later on either of them stops the other with `urgent.stop`.
- `msg.read` names messages by the envelope `id` they had between phone and watch, 200 at most, so the phone passes a message on to the watch under the id it keeps it by. The receiver stops showing them as new and takes down their notifications. It may come twice, before the message itself, or for messages the receiver never had, which it ignores. The phone repeats the latest ones when a watch asks for the agents, because the watch may have been out of reach. It never goes to the relay.
- `problem` on a `msg.agent` means that the agent has no answer: something went wrong. Only the phone sets it, on what it sends to the watch, and it drops the field from any message it receives. `summary` says what happened, `steps` (1 to 5) what to do about it, `url` with `label` the web page where that is done. `fix` names what one tap can do instead: `agent` opens this agent's page in the phone app, `retry` sends the question again. `segments` is empty, because an error is never read aloud. The device shows it as a card of its own, not as something the agent said. `text` says the same for a device that doesn't know `problem`.
- `msg.agent.part` is optional and only makes a reply feel faster. `seq` counts 0, 1, 2... per `replyTo`, and `text` is whole sentences without markers. The complete `msg.agent` always follows and replaces the parts, so a device may ignore parts, must drop any that arrive after the final, and does not speak again what it already spoke. No push notification is sent for parts.
- The watch never sends `file.get`. After a `msg.agent` with pictures the phone sends it a small JPEG of each (450 px, 60 KB at most, one message holds about 100 KB) as `file.part` with `part: 0, parts: 1`, and the watch opens every other kind of file on the phone. Videos of at most 30 seconds also get such a picture, their first one. When the person taps it, the watch fetches a small copy from the phone over their own link, never through the relay. A watch that never gets the picture opens the video on the phone.
- `setup.*` lets the phone run setup on the paired computer. The request names an action and a vendor from fixed lists and nothing else: the bridge maps them to commands it ships with, and must never run text that arrived in a message.
- The bridge honours `setup.do` only when all of these hold: the pairing is encrypted and its `pair.accept` proof checked out, the body is `x1`, `from` is `phone`, and `session` is the bridge's current one (random per start, so a stored or replayed request does nothing). A pairing without a checked proof gets `control: "rescan"` and nothing runs.
- `link` never installs software on its own. If the vendor's CLI is missing, the job stops at `confirm_install` with the exact command, and continues only on a second `link` with `install: true`. Links of different vendors run side by side, so one that waits for a sign-in or an answer doesn't hold up the next; installs run one after another. `jobs` has one entry for each vendor, and `job` is the one that changed last, for a phone that knows only one. `cancel` with a `vendor` stops that one, and without it the one in `job`. A bridge that leaves `jobs` out does one at a time and ignores a second `link`.
- `account` and `plan` say who the vendor's own tool is signed in as, linked or not, so a wrong account shows. They go only to a phone with a proven pairing and never into a log. `link` with `switch: true` signs that tool out on the computer and in again, with whichever account the person picks. The bridge offers it with `canSwitch`; the phone says first that it signs out the tool on the computer too.
- `signIn` says whether the sign-in of an agent that was in use still holds: `ok`, `ending` or `ended`. `endsAt` is the earliest moment it may end, only where the vendor's own tool says so (Claude Code). The bridge checks every 6 hours, tells the person once before a sign-in ends and once when it did, as a message from that agent, and never sends sign-in details. `link` with `again: true` signs in again; what works now stays in use until the new sign-in is done. The phone offers it only where `signIn` is there.
- `screen` is a page that shows the computer's own screen, for a computer nobody sits at: a sign-in that has to finish in its browser can then be finished from the phone. The person sets it on the computer, it is `https` only, and the phone opens it in its browser. A sign-in code is never typed into OpenComs.
- `unlink` makes OpenComs stop using that account. It deletes sign-ins OpenComs made itself (ChatGPT) and leaves the person's own CLI sign-ins alone.
- `vendor` is one of the person's AI accounts (`claude`, `chatgpt`, `grok`, `copilot`, `opencode`, `kimi`, `microsoft365`, `copilot-studio`, `gemini`) or an agent that runs on the computer by itself (`openclaw`, `hermes`, `ollama`, `lmstudio`). For the second kind `link` installs and signs in nothing: the bridge looks where that agent normally listens, or where the person's own config on the computer says, and sends it a test message. The phone never sends an address or key for it. One that was found but not linked is `off` and isn't offered to talk to, except an OpenClaw that the person's OpenComs settings already point at (or that needs no token), which counts as linked until the person unlinks it. A bridge that leaves a vendor out of `vendors` is too old for it, and the phone asks for an update. The exceptions are `microsoft365`, which a bridge also leaves out while it has no app registration at Microsoft to sign in with, and `copilot-studio`, which it leaves out until the person has added an agent's address and app registration on the computer; the phone then says what is missing.
- `runs` says where an agent that runs by itself really is: `here` on the paired computer, or `elsewhere` when that computer only passes messages on, over the network or a tunnel, with the machine's `name` or address if known. The bridge leaves it out when it can't tell, and the phone then says so instead of guessing.
- `update` asks the bridge to update itself now. It carries no version, address or command: the bridge finds the newest release and verifies it itself. The same checks as for `link` apply, and it waits for a running job. The bridge sends `setup.state` with `update.state: "updating"` before it restarts. A bridge that can't update itself leaves `update` out, and the phone then offers none.
- `startup` with `on` says whether OpenComs starts when the person signs in to the computer. It's off until they turn it on, needs no administrator, and carries no path or command. The same checks as for `link` apply. Turning it off removes everything it added. A copy started this way never replaces one that is already running, never pairs anew, and stops by itself when no phone is paired. The phone turns it off before it unlinks the computer. `startup` in `setup.state` is what is really set on the computer, also when the person changed it there. A bridge that can't do it leaves `startup` out, and the phone then shows no switch.
- `awake` with `on` keeps the computer from going to sleep by itself while OpenComs runs there and it is plugged in. On battery it sleeps as always, and closing the lid still puts most laptops to sleep. It's off until the person turns it on, changes none of the computer's own power settings, and ends with OpenComs. The same checks as for `link` apply. A bridge that can't do it leaves `awake` out of `setup.state`, and the phone then shows no switch.
- `anyPlan` on a vendor says that it can also be linked through the vendor's own tool, which takes plans the usual way doesn't: ChatGPT's usual sign-in for other apps takes Plus and Pro, Codex takes every plan. `link` with `anyPlan: true` does that, asks before it installs the tool, and stands alone, without `switch` or `again`. A bridge that can't leaves `anyPlan` out, and the phone doesn't offer it.
- `look` asks the bridge to look for agents again, so one that was installed, signed in, signed out or removed after pairing shows up without a new code. It names no vendor, and the same checks as for `link` apply. The bridge answers at once with `looking: true` and sends `setup.state` again without it when it's done; only then is something missing really gone. It links nothing by itself that needs a test message: such an agent is `unknown` until the person adds it. One that was linked works again as soon as its own tool is signed in again. A bridge too old for `look` answers with `setup.state` as for `setup.get`.
- `reach` with `on` connects the person's other chats with agents on that computer (another Claude Code or Codex window, say) to the pairing's address for agents (`notify_me` and `ask_me`), through each tool's own command, or takes that back. `page` with a `vendor` is for one that takes the address only on its own page: the bridge puts the address on the computer's clipboard and opens that page. Both name nothing else: the bridge has the list of tools and pages and asks the relay for the address itself, and the address never travels in `setup.*`. The same checks as for `link` apply. `reach` in `setup.state` says which tools are connected, by name. With a `vendor`, `reach` is for that agent alone: `tools` lists the ones the computer found and whether each is connected, and a bridge that leaves `tools` out refuses a `vendor`. The phone sends `reach` again after it replaced the address, and turns it off before it unlinks the computer. A bridge that can't do either leaves `reach` out.
- `approvals.*` lets the person allow or deny what an agent wants to do. For OpenClaw it's off until they turn it on, and OpenClaw must accept the computer as well. Claude on the computer asks this way too, as its `mode` says; `access` is only about OpenClaw, so requests can be there while it's `off` or `unavailable`. The same checks as for `setup.do` apply; the watch answers through the phone.
- `mode` is how much an agent may do on the computer by itself: `ask` (the default) asks the person each time, `auto` leaves it to the agent's own safety check, and `full` checks nothing. In every mode, a connector from the person's Claude or ChatGPT account (mail, calendar, files) may read without asking and asks before anything else. The computer keeps it and applies it to everything asked from phone or watch. An agent that the person's own settings on this computer already let do everything without asking starts at `full` instead, until they choose. Only the phone can change it, with the same checks as for `setup.do`, and the phone says what `full` means before it sends it. `offers` lists what this agent and computer can do; without a proven pairing `modes` is left out. A bridge that can't apply the chosen mode falls back to `ask`, never to a freer one. `cantAsk: true` means a rule on this computer (such as a company's) forbids this agent to ask: in `ask` and `auto` it keeps the mode's limits and refuses by itself what would have needed a yes. The phone says so.
- `tools` is for an agent that can't stop to ask and uses connected (MCP) tools by itself. Such an agent gets no `mode`: it may use only the tools the person switched on, by exact name or as a whole server, and every other one is refused, also ones the list doesn't show. None is on until the person chooses, and pairing another phone switches all of them off. `tools` in `approvals.do` asks the bridge to look the names up with the agent's own app, which can take a while; `tool` switches one. Only the phone can do either, with the same checks as for `setup.do`, and the bridge accepts only a tool or server it listed. Without a proven pairing `tools` is left out of `approvals.state`, and it never goes to the watch. When the bridge isn't sure that refusing works, nothing is usable and `blocked` says why. The phone shows the switches only when `tools` is there: an older bridge drops these actions.
- `servers` in an entry of `tools` lists the servers behind those tools, each with a switch of its own. `tool` in `approvals.do` then also takes `<server>__*`: on opens all of that server, also tools it adds later, and off closes it, single tools included. A single tool switched off inside a server that is on stays refused. The phone says that new tools are included, and that a server which passes calls on to others opens those too. Servers nobody listed stay refused, and nothing opens every server at once by a rule of its own: a switch for all sends one `tool` for each. A bridge that switches single tools only leaves `servers` out, and the phone then shows no switch for a server.
- `connections` shows what each agent on the computer is connected to: the servers in that agent's own settings, and whether each one answers. What the phone may change is in `add` and in each server's `can`; without them the list is only shown. The bridge asks that program, or reads its settings where it has no command for it, and knows no server by name. An agent that can't say whether a server answers gets `set`, never a guess, and one that can't be asked at all gets `unknown`. `tools` in `approvals.do` looks them up, also for an agent without `tools` in `approvals.state`. That can start the agent's servers, so it happens only when the person opens the page. Addresses, commands, keys and error texts never travel. `unasked` says that the person's own settings let tools of that server run without asking. The same checks as for `tools` apply, and it never goes to the watch. The phone says that an agent which may run commands can reach more than its servers. An older bridge leaves `connections` out.
- `add`, `switch` and `remove` in `approvals.do` change an agent's own settings on the computer, through its own command or settings file, so the agent has the same connections outside OpenComs. The bridge does what `add` and `can` offer and nothing else, with the same checks as for `tools`. `add` takes a name of letters and digits, a web address, and a key if the server wants one. It never takes a command to start: a message can't make the computer run a program. It never replaces a connection: a name that is taken gets `exists`. `switch` and `remove` take only a name the bridge listed, with that action in its `can`. The phone asks once more before `remove`, because the key goes with it. The key is sealed end to end like every body and goes one way: never back to the phone or the watch, never into a log or an error, and not as an argument of a command, where other programs on the computer could read it. `change` says how the last one went. There is no built-in list of services. An older bridge leaves both out, and the phone then offers nothing.
- `acts` in an entry of `tools` says whether that agent may run commands and change files on the computer, which it then does without asking. `acts` in `approvals.do` (with `agent` and `to`) switches it, with the same checks as for `tool`. It is off on a computer that is new to OpenComs and after pairing another phone. On a computer where the agent was already in use when this arrived, it is on until the person changes it. While it's off the bridge has the agent's own app refuse them. An older bridge leaves `acts` out, and the phone then shows no switch.
- `models.*` lets the person choose which model an agent uses and how long it thinks (`effort`), for what is asked through OpenComs only: the bridge never changes the person's own settings for that agent. The lists come from the vendor's own tool on that computer, never from a list in OpenComs, and an agent that doesn't say is left out. An agent whose model is set in its own app (OpenClaw's) sends that one model without `efforts`: there is nothing to choose, only to show. `thinks` is how long a model thinks while nothing is chosen, when the agent's tool says so. A field left out of `models.set` goes back to the computer's own settings. The same checks as for `setup.do` apply, and the bridge accepts only a model and effort it offered. When a chosen model or effort is no longer there, the bridge uses the closest one it has instead of failing. A computer set up for the first time starts with the `recommended` model and `low`; one that was already in use keeps what it had until the person chooses.
- An answer names the request and repeats its `seen`, which stands for exactly what was shown. The bridge refuses it if the request changed, was answered, or ran out. A request whose text or recipients can't all be shown has `canAllow: false`. No answer means no. The device shows who it goes to and the full `text` before Allow can be pressed, and when `canAllow` is false offers only Deny.
- Versions that don't match must be visible, never silent. A message type a device or bridge doesn't know gets one `unsupported` back (none for `unsupported` itself). A watch that doesn't answer `about` is too old, and so is a bridge that answers other messages but not `setup.get`.
- A newer version may add message types and optional fields, and must keep understanding everything older ones send.
- `usage` carries only what the vendor's own tool reports (`{at, limits: [{name, state?, usedPercent?, used?, total?, resetsAt?}]}`). When a vendor reports nothing it is left out, and the phone says so instead of estimating.
- The phone opens a `job.url` only if its host belongs to that vendor.
- `voice.*` is no longer used: speech keys live in the phone app, and a bridge answers `voice.get` with `unsupported`. It stays defined for older versions. It let the phone use a speech service whose key stays on a computer or server. The bridge answers with single-use passes that expire within minutes, never with the key, and the phone then talks to the service itself. It answers only the phone, only when the pairing is encrypted, and only a limited number of times a minute, because passes spend the owner's credit. The request can't name a service, address or model.
- Emotion markers `<<<state>>>` / `<<<state-N>>>` in agent text are parsed by the bridge into `segments`; devices never see raw markers.
- An agent puts something in the person's inbox with a block in its reply: `<<<message>>>...<<<end>>>` or `<<<question choices="A | B">>>...<<<end>>>`, with `in="5m"` for later and `urgent="why"` on a message. The bridge takes the blocks out, keeps the time, and sends `msg.agent` (without `replyTo`) or `ask`. An `answer` goes to that agent as its next message. This needs no tools, so every agent has it.
- Audio for agent replies is generated by the phone (on-device TTS, free) unless the character specifies a cloud voice and the user has enabled one; then the bridge attaches it.
- Size limit per envelope 256 KB. Files never travel inside a message: it names them in `attachments`, and the receiver fetches each by `id` with `file.get`, 128 KB at a time and only a few pieces at once. The pieces are ordinary encrypted envelopes, so the relay needs no file storage and can't read them. At most 10 files a message, 25 MB each.
- `file.get` works only for an `id` the other side offered. It can't name a path, and a received `name` is a label, never a path.
- The watch shows and reads aloud only the first sentences of `segments` (3 at most, about 20 seconds); all of `text` is one tap away there and always in the phone's chat.
- OpenComs tells every agent the same short note once, through the agent's own option for instructions where it has one: what OpenComs is, how to answer someone on the watch and someone on the phone, what can be shown, and that nothing less is done than at a desk. `device` says where a message comes from. The bridge ends a message from the watch with the line `[watch]`, so the note itself never has to change; the chat keeps the bare words.
- `wishes` is the person's own words on how an agent should answer. The phone keeps them and sends them with every message, so there is nothing to keep in step; the bridge adds them after the note, where they count more. A change counts from the next message, also in a running conversation.
- `note.get` asks for the note as this agent gets it, so the person can read it. It holds no key and not the person's `wishes`. The bridge answers only the phone, over an encrypted pairing. Without `note` this agent takes no instructions.
- `shows` says what the device can show in the reply: `markdown` and attachment kinds. Only then is `msg.agent.text` markdown, with its line breaks. `segments` is what's read aloud: the plain opening, up to the first heading, list, table, code block or picture.
- **Buttons:** a line of markdown that holds only links to these addresses is a row of buttons. `shows` names the ones the device has: `reply`, `timer`, `tel`, `geo`. A bridge asks for no others, and leaves such a line out of `segments`, because nobody wants to hear it.

  | Button | A tap |
  |---|---|
  | `[4:30](reply:)` | sends its own label as the person's next message |
  | `[Later](reply:later)` | only from the phone to the watch, under the options of an `ask`: sends its label like the others, and the phone then keeps the question open and shows it on the watch again before it expires |
  | `[Pasta](timer:600)` | starts a timer of that many seconds, 1 to 86400 |
  | `[Dr. Lee](tel:+15550100)` | opens the dialer with the number filled in |
  | `[Corner Bakery](geo:0,0?q=Corner%20Bakery%2C%20Main%20St)` | opens the map there |

  Nothing happens without a tap. The device shows the time, number or place it will use next to the label, because an answer can carry text the agent read somewhere else. A device that doesn't know an address shows the label as plain text, and never opens any other kind of address.
- **Screens:** an agent can put one page to look at and fill in at the end of its reply: a fenced block with the word `screen`, for example

  ````
  ```screen
  # Dinner
  [Guests](number:4?min=1&max=12)
  [At](time:19:00)
  [Table](pick:Inside | Outside)
  - [ ] High chair
  [Book it](reply:) [Not now](reply:)
  ```
  ````

  Inside is ordinary markdown, plus these lines. Each stands alone on its line:

  | Line | What it is |
  |---|---|
  | `[Guests](number:4?min=1&max=12&step=1&unit=people)` | a number to turn, starting at 4. Without the rest: 0 to 100 in steps of 1. At most 1000 steps |
  | `[At](time:19:00)` | a time to turn, in 24 hours |
  | `[Table](pick:Inside \| Outside)` | 2 to 12 answers, one of them chosen (a plain `|`, without the backslash this table needs) |
  | `- [ ] High chair` | something to tick, `[x]` when it starts ticked |
  | `[Backup](progress:60)` | a bar that is 60 % full. Only to look at |
  | `![Front](file:<id>)` | one of the message's `attachments`. The bridge writes this for a picture the agent named by its path |
  | `[Book it](reply:)` | sends everything on the screen, with this label at the end. Without one, a screen with something to fill in gets a button "Send" |

  The device draws all of it itself, in its own look: a screen holds no code, colors, sizes or addresses to load. Nothing leaves before the person presses a button. What was filled in then goes back as the `text` of a `msg.user` with `replyTo`, in the words the person saw, one line each: `Guests: 4 people`, `At: 7:00 PM`, `Table: Inside`, `☐ High chair` or `☑ High chair`, `Book it`. So every agent understands it, and the chat shows exactly what was sent.

  `screen` in `shows` means that the person switched this on for that agent, and the bridge tells an agent about screens only then. A block that arrives anyway, a second one in the same reply, and one with a mistake in it are shown as ordinary text. The block is never read aloud.
- **Doing things on the device:** while an agent answers a `msg.user`, it can use the phone or watch. `can` in that `msg.user` names what it may do there; the person switches this on for each agent that has `usesDevice` in `agents.list.result`, and without `can` the bridge offers the agent nothing and sends no `device.do`. An action is one of these, and nothing else:

  | `action` | Fields | What happens |
  |---|---|---|
  | `timer` | `seconds` (1 to 86400), `label?` | starts it |
  | `alarm` | `time` (`07:30`, 24 hours), `label?` | sets it for the next time it is that late |
  | `navigate` | `to` | opens the way there in the map |
  | `open` | `page` | opens a settings page, by a name from the list in `types.ts` |
  | `open` | `page: "connect"`, `url?`, `name?`, `header?` | opens the page in OpenComs to add a connection for this agent, with these filled in. The person checks them, types the key and presses Add |
  | `event` | `title`, `start`, `end?`, `place?`, `notes?` | opens a filled-in calendar entry. The person saves it |
  | `text` | `text`, `to?` | opens a filled-in text message. The person sends it |
  | `music` | `press`: `play`, `pause`, `next` or `previous`; with `play` also `find?` | presses that key for the app that plays, whichever it is. With `find` it asks the phone's music app to play that: a song, an artist or a kind of music |
  | `volume` | `percent` (0 to 100) | how loud music and spoken answers are, never the ringer, alarms or calls |
  | `quiet` | `on` | switches Do Not Disturb on or off |
  | `look` | | changes nothing. `look` in the answer says what the device knows about itself |

  Times are the device's own. `ref` names the `msg.user` being answered. The device does something only when the message came sealed from the bridge over a pairing with a checked proof, `ref` is a message the person sent from here that has no final answer yet, and that agent is still allowed to. It does each envelope `id` once, and answers `late` to one older than a minute, so a timer never starts long after it was asked for. The relay and connector agents can't send it.

  Every `device.do` gets a `device.did` with its `id` as `ref`. `waiting` means that it is ready and the person presses the last button: always for `event` and `text`, for `connect` with something filled in, and for anything the device may not open by itself just then, which it offers as a notification. The agent hears the difference, so that it never says something is done when it isn't. A bridge that hears nothing for 20 seconds tells the agent that the device didn't answer.

  `music`, `volume` and `quiet` are about the phone, also when the person asked on the watch. `done` after `music` or `volume` means that the phone heard it play, stop or change; a device that saw no change answers `cant`. For `quiet`, a phone where the person hasn't let OpenComs switch it opens its own page for that and answers `waiting`.

  `url`, `name` and `header` follow the rules of `add` in `approvals.do`, and a device answers `cant` if one of them breaks these. There is no field for a key: the agent never asks for one and never gets to see it. The page says which agent filled it in and shows the whole address, because an agent can be wrong or be misled by something it read. Nothing is looked up or connected before the person presses Add. A phone that doesn't know these fields opens the empty page and answers `done`, so `done` after a `url` tells the bridge that nothing was filled in.

  No action calls or sends anything to anyone, reads another app, takes a key, unpairs, deletes a chat or changes what an agent may do. Those stay with the person. A device that doesn't know an action or page answers `cant`.
- Pictures on the web arrive as links the person can tap. A device never loads one by itself, because an address can carry private text away.

## 4. Integrations (many paths, side by side)

Subscriptions first: wherever a vendor allows it, OpenComs uses the plan the
person already pays for, and API keys are the fallback. Per-vendor rules and
sources: `docs/subscriptions.md`.

| Path | Direction | Needs computer on? | Notes |
|---|---|---|---|
| **Remote MCP connector** (`https://<relay>/mcp/<pair>`) added in Claude app, ChatGPT dev mode, Cursor, VS Code, Gemini CLI | agent → you; you → agent when the agent next checks in | No | Tools below. OAuth 2.1 (the person allows each agent on the phone) or bearer token. MCP 2026-07-28 + Tasks extension, back-compat with 2025-11-25. |
| **Bridge: OpenRouter** | both | No if bridge on an always-on box; otherwise yes | One-tap OAuth PKCE in the phone app; key stored on the bridge. |
| **Bridge: OpenClaw** | both | Wherever OpenClaw runs | Pair with `openclaw qr --voice-node` scope or gateway token. |
| **Bridge: Claude Code** | both | Yes | **Claude plan.** Unmodified `claude` CLI signed in by the person (linked from the phone). Headless `claude -p`; Channels later (custom channels need a dev flag during the preview). |
| **Bridge: ChatGPT** | both | Yes (phone-only is a spike) | **ChatGPT Plus/Pro plan** via Sign in with ChatGPT plan usage, open to open-source local apps (linked from the phone). Or Codex CLI (`codex exec`). |
| **Bridge: Grok Build** | both | Yes | **X Subscription, SuperGrok or Cursor plan** via xAI's `grok` CLI (`grok -p`). xAI API key remains a fallback. |
| **Bridge: Copilot** | both | Yes | **GitHub Copilot plan** via GitHub's `copilot` CLI (`copilot -p`). |
| **Bridge: Gemini** | both | Yes | **Google AI plan** (or its free use) via Google's own Antigravity CLI (`agy acp`), signed in by the person. An AI Studio key on the phone remains a fallback. |
| Personal Microsoft Copilot | | | Can't be linked (no API). See docs/subscriptions.md. |
| **Webhook / CLI** `npx opencoms say|ask` | agent/script → you | No | For cron jobs, CI, scripts. |

MCP tools (same on local bridge MCP and remote relay MCP)
- `notify_me(text, character?, emotion?, image?)`
- `ask_me(question, options?, expires_in_s=900, default?)` → waits up to 30 s, then returns `{questionId, status}`; Tasks-capable clients get a task handle.
- `get_answer(questionId)`
- `check_inbox(character?)` → messages you sent this agent from the watch while it wasn't running (this is how connector-only agents pick up watch-initiated messages).
- `reply(messageId, text)`
- `set_mood(emotion)` → makes the character react without a message.

Reach-out policy (enforced in relay): per-agent permission (notify / ask / none), daily budget (default 10), quiet hours, every push shows a visible notification.

## 5. Character format (`characters/<id>/character.json`)

```jsonc
{
  "id": "claude", "name": "Claude", "version": 2,
  "fronts": "claude",                      // default agent kind
  "bio": "Anthropic's Claude.",
  "emotions": ["idle","listening","thinking","talking","happy","sad","surprised","focused"],
  "accent": "#D97757"
}
```

Core emotion set every character must have: `idle, listening, thinking, talking, happy, sad, surprised, focused`. Characters may add more.

Agent badges: one per supported agent, shown under the product's real name (Claude, ChatGPT, Codex, Gemini, Grok, OpenRouter, OpenClaw, Hermes, Copilot) plus a generic `agent` default. Names are used only to identify the service the user connected. Badges show each vendor's official logo on its own disc (`characters/logos/`: the vendor's file unchanged, its source URL and brand rules recorded; the project owner approved all of them, and those not cleared by the vendor's published rules need its OK before a store listing), with our animated state effects around it; anything without a logo gets our monogram badge; no imitations of official voices, and docs say OpenComs is not affiliated with the vendors.

## 6. Pairing and onboarding

The phone app is where everything is set up. The computer needs one command, once.

1. Install phone app (watch app installs alongside). Pick the AIs you use.
2. On your computer: `npx opencoms` (Windows: `npx.cmd opencoms`). It prints a QR; scan it in the phone app. Bridge, phone and relay are now paired (single use, 10 min).
   - The QR is `opencoms://pair?r=&p=&c=&e=&k=&s=`. `k` is the bridge's public key and `s` is 32 random bytes (base64url). `s` is never sent to the relay.
   - After claiming, the phone sends `pair.accept` with `proof = HMAC-SHA256(s, "opencoms/pair1|<pair>|<bridgePub>|<devicePub>")`. The bridge trusts a device key only once its proof checks out, so a dishonest relay can't pair a key of its own. `s` works once and expires with the code. Codes without `s` exist only on unencrypted LAN pairings (`e=0`) and from older bridges.
3. The phone links each AI on the computer with `setup.do`. Vendor sign-ins that offer a device code, or a link that works on any device (Grok), happen on the phone; the others (Claude, ChatGPT) open on the computer, because the vendor's own sign-in has to finish there. The bridge reports each agent with `vendor` + `auth` (`subscription` / `api-key` / `local`).
4. Optional: for an agent that runs elsewhere (Claude's cloud, Grok Bot, ...), the phone shows your personal MCP URL on request, with the steps for that agent, and can replace it. Whoever has the URL can message you; a replaced one stops working at once.
5. Notification permission asked in context the first time an agent wants to reach you.

## 7. Safety and compliance
- Always clearly AI; disclosure on first run.
- Crisis-referral response path, no sexual content, minor mode with break reminders (California SB 243 and similar).
- Keys stay on the bridge host or phone keystore; relay stores ciphertext only; unlink revokes everything.

## 8. Validation spikes (must pass before features build on them)
| # | Spike | Pass if |
|---|---|---|
| V1 | Watch hold-to-talk → phone → relay → bridge (OpenRouter) → reply notification on watch | End to end on Galaxy Watch7; ack < 1 s; reply notification < 3 s after agent finishes |
| V2 | Claude Code Channels + headless fallback from bridge | Watch message reaches a live Claude Code session and reply returns |
| V3 | Remote MCP `ask_me` from Claude app and ChatGPT | Wrist buzz < 3 s; answer returns to the agent |
| V4 | Same character over 3 agents | Same face/voice regardless of agent |
| V5 | Battery | 1 h normal use < 10 % on Watch7 |
| V6 | Onboarding | Non-developer gets first reply < 2 min |

## 9. Repo conventions
- pnpm workspace for TS packages; Gradle for Android. Node 22+, Kotlin 2.x, min Wear OS API 30, target latest.
- Every package has tests; CI runs TS tests, Android unit tests and a Wear emulator smoke test.
- Small PRs, one workstream each. Protocol changes land first, alone.
