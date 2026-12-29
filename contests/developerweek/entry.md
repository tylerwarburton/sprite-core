# DeveloperWeek 2027 Hackathon

[Devpost](https://developerweek-2027-hackathon.devpost.com/) · [Organizer's page](https://www.developerweek.com/hackathon/) · [Submission instructions](https://docs.google.com/document/d/e/2PACX-1vTczA7eXTZP2fhHCfBAoOO-YGiq5zDNg9XO7OtEp-zm29tjG4beMWKoE9MBq6MkmJkydl3vSehtwofL/pub) · read December 27, 2026, some pages as copies up to three months old

Online January 25 to February 11, 2027, due 10:00 AM Pacific (1:00 PM Eastern). Register on Devpost before it starts. Teams of 1 to 5, age 18 or older.

## May OpenComs enter?

**Not settled. Ask the organizer before registering this entry.**

- The submission instructions list as a rule: "Teams should build apps from scratch".
- The organizer's page says "Teams can build apps from scratch". Its section on rights also covers "a work based on an existing application".
- Nothing says how much must be new.

Ask: "May we enter an open source app started in December 2026, if we say what existed before January 25 and what we built during the hackathon?" If the answer is no, don't enter it.

## Entry text

> **Draft.** It describes the code of December 27, 2026. Fill the two gaps marked **[ ]**.

### Tagline

Your AI agents, on your watch and phone.

### Inspiration

**[Owner, in your own words: one time an agent sat waiting while you were away from your desk. What was it doing, and what did the wait cost you? Two to four sentences.]**

### What it does

An AI agent can work alone for a long time. Then it needs a yes, and it waits until you are back at your desk.

OpenComs puts the agents on your computer on your Android phone and Wear OS watch.

- **Talk.** Hold, speak, let go. The answer comes back as voice and text.
- **Be asked.** An agent can leave you a message or a question, now or later.
- **Decide.** When Claude Code, Codex or Copilot needs permission, your phone shows what it wants to do, with Allow and Deny. No answer means no. OpenClaw can ask this way too, once you switch it on. The same page is built for the watch, but not yet confirmed on a real one.

It works with Claude, ChatGPT, Grok and GitHub Copilot plans, with OpenClaw, Hermes, Ollama and LM Studio, and with API keys.

### How we built it

`npx opencoms` starts a TypeScript program on your computer, the bridge. It finds your agents and talks to each through its own command line tool or API. The phone and watch apps are Kotlin with Compose. The phone passes messages between the watch and the bridge.

Phone and bridge meet at a small relay on Cloudflare Workers, so you open no ports. They encrypt messages with X25519 and XChaCha20-Poly1305. The QR code carries a secret that the relay never gets, so the relay can't pair a phone of its own.

The phone can't send the bridge a command to run. For setup it picks from a fixed list.

### Challenges

- **People pause.** The watch's speech recognizer stops at each pause. We join the pieces and send when you let go.
- **A yes must match what you read.** Each request has a fingerprint of the text shown. The bridge refuses an answer with a different one. If a request is too long to show in full, you can only deny it.
- **Agents ask in different ways.** Claude Code, Codex, Copilot and OpenClaw each needed their own connection. The Grok version we tested never asked, so commands and file changes are off for Grok on a new setup until you allow them.

### What we built during the hackathon

**[List only what was added from January 25 to February 11, with links to the pull requests. Say that the rest existed before.]**

### What's next

- Test on more watches.
- An install that needs no developer settings on the watch.
- A paid hosted relay for teams is one way this could become a business. The code stays open, and anyone can run their own relay.

### Built with

Kotlin, Jetpack Compose, Wear OS, Android, TypeScript, Node.js, Cloudflare Workers, Durable Objects, WebSocket, Model Context Protocol

## Try it

**Without a phone or watch, about 2 minutes.** You need Node 22 or newer. On Windows, type `npx.cmd` instead of `npx`.

1. Run `npx opencoms --local --agent echo --no-browser`. It prints a link that starts with `opencoms://pair?`.
2. In a second terminal, run `npx opencoms simulate --agent echo "<that link>"`.
3. Type a message. A test agent repeats it.

This shows pairing and messages. It doesn't show voice or Allow and Deny.

**With an Android phone (Android 8 or newer).**

1. On the phone, open the [test build](https://github.com/tylerwarburton/OpenComs/releases/tag/opencoms-dev) and install `opencoms-phone-v0.1.N.apk`. Android asks you to allow unknown apps.
2. On the computer, run `npx opencoms setup` and scan the code with the app.
3. Link an agent in the app. At the watch step, tap **Later**.
4. Open the agent and type, or tap the microphone to talk.
5. For Allow and Deny, link Claude, keep it on **Ask**, and say: "Make a file called hello.txt."

**With a watch (Wear OS 3 or newer).** Follow [step 2 of the install guide](../../docs/INSTALL.md#2-watch-from-a-windows-pc-5-minutes).

### Where a judge gets stuck

| Step | Problem |
|---|---|
| Watch app | Needs developer options, wireless debugging and `adb`. The guide covers Windows only. Few judges will do it. |
| Phone app | Android only, installed from outside the store. |
| First real answer | Needs the judge's own AI plan or key. Claude and ChatGPT sign in on the computer. |
| Allow and Deny | The terminal test doesn't show it. |

So the video has to show the watch. It should also show Allow and Deny on whichever device it is confirmed on.

## How it is judged

Overall judges ask three things: "How much progress did you make?", "Does it solve a real problem?" and "Could this become a startup or company?" Sponsors then judge their own challenges. A video is required; no length is given. The top 5 videos are shown at the event.

The overall prize is up to five Amazon Echos, conference passes and a mention in the organizer's email. No cash is listed for it.

Past overall winners: [PolicyInsight AI](https://devpost.com/software/policyinsight-ai) (2026, explains insurance policies), [PhishShield AI](https://devpost.com/software/phishshield-ai) (2025, spots phishing emails), [Alzi](https://devpost.com/software/alzi-1s6uej) (2024, helps people with Alzheimer's and their caregivers). Each takes one problem that needs no explaining. The 2026 winner also said openly what didn't work in its demo. So open with the waiting agent, not the list of agents.

**Weakest point: progress.** Most of OpenComs exists already. One idea for the event: a watch in the browser that pairs with `npx opencoms`. It would be new work, and judges could try Allow and Deny without a device.

## Sponsor challenges

Devpost lists eleven, all "Coming in January 2027": Crusoe, Databricks, Spotify, Red Hat, MESCIUS, Mirador, Playerzero, Descope, Nimble, SerpApi, GitKraken. The organizer's page also shows Kilo prizes, but its link goes to the 2026 hackathon.

None can be judged yet. Look at Crusoe first: if it wants its hosted models used, it could be one more model provider. Descope is a poor fit, because OpenComs has no accounts.

## Before submitting

- [ ] The organizer's yes to existing software
- [ ] Owner's words under Inspiration
- [ ] Work done during the event, listed and linked
- [ ] Tried on real devices: hold to talk, a message from an agent, Allow and Deny on the phone, then on the watch. Change the text to match
- [ ] Phone asleep: `apps/android/firebase.properties` is missing from the repository, so test builds may not wake it. Test before the video shows an agent reaching you
- [ ] Owner's OK for the business idea under What's next
- [ ] "Try it" steps done by someone new. Only the terminal test was run, on Linux with version 0.1.13
- [ ] Video of the real apps, public
- [ ] January's sponsor challenges read
