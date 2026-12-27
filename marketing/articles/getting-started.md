---
title: "Put Claude, ChatGPT or Grok on your Wear OS watch: a step-by-step guide"
published: false
description: "From nothing to your first spoken answer: install OpenComs, run one command, scan one code."
tags: tutorial, ai, wearos, android
cover_image: images/cover-start.jpg
---

This guide puts the AI agents you already use on your phone and watch with [OpenComs](https://github.com/tylerwarburton/sprite-core/tree/claude/project-thread-wgjjcl), a free, open source app. The phone part is quick. The watch takes longer, because the app isn't on Google Play yet.

You can stop after step 4 and use it on the phone alone.

## What you need

- An Android phone with Android 8 or newer.
- A computer with [Node.js](https://nodejs.org) 22 or newer. It has to be on while you use its agents.
- A plan for at least one of these: Claude (Pro, Max or Team), ChatGPT (Plus or Pro), Grok or GitHub Copilot. An API key also works for some agents, and so does OpenClaw on your computer.
- For the watch: Wear OS 3 or newer, for example a Galaxy Watch 4 or later. It has been used on Galaxy watches so far.

OpenComs is an early test build, so expect rough edges.

## 1. Install the phone app

On your phone, open the [download page](https://github.com/tylerwarburton/sprite-core/releases/tag/opencoms-dev) and tap the file that starts with **opencoms-phone-v**. Android asks whether your browser may install apps. Allow it, then tap **Install**.

That question appears for every app from outside Google Play. You can take the permission back afterwards.

## 2. Pick your agents

Open OpenComs and tap **Get started**. Tick the agents you use and tap **Continue**, then choose the one to set up first.

<img src="images/step-pick.png" width="300" alt="The phone app asks: Which agents do you use? Claude and ChatGPT are ticked.">

Tap **Use my plan**. The app shows the agent's name there, for example "Use my Claude plan". That uses the subscription you already have. An API key is billed separately.

## 3. Run one command on your computer

Open a terminal. On Windows that's PowerShell. Type:

```bash
npx opencoms        # Mac or Linux
npx.cmd opencoms    # Windows
```

<img src="images/step-command.png" width="300" alt="The phone app shows the command to run on your computer, for Windows and for Mac or Linux.">

The first time, `npx` asks whether it may download the package. Press Enter.

A QR code appears in the terminal, and the same code opens in your browser. It works once, for 10 minutes. If it runs out, type `qr` and press Enter for a new one.

Keep this window open. It's the connection between your phone and your agents.

## 4. Scan the code

On the phone, tap **Done**, then **Scan QR code**, and point it at the screen.

<img src="images/step-scan.png" width="300" alt="The phone app is ready to scan the code.">

The phone and computer don't have to be on the same Wi-Fi, and you don't have to change your router or firewall.

The app now links your agent:

- If the agent's own command line tool isn't on the computer yet, the phone shows the exact install command and asks first.
- Then you sign in with the company itself. For Claude and ChatGPT, that page opens **on the computer**. For Grok and GitHub Copilot, you finish it on the phone.
- OpenComs sends one test message to see that it answers.

<img src="images/step-connected.png" width="300" alt="The phone app says: Claude connected, your Claude plan.">

For Claude, Codex and Copilot, one choice is left: how much the agent may do on your computer by itself. **Ask** is the safe one to start with. You can change it later on the agent's page.

Now open the agent in the app and ask it something. When it answers, the hard part is done.

## 5. Put it on your watch

The watch app has to be sent from a computer. It takes about five minutes the first time.

**On Windows,** the easy way is a script:

1. Open [install-opencoms.ps1](https://github.com/tylerwarburton/sprite-core/blob/claude/project-thread-wgjjcl/scripts/install-opencoms.ps1).
2. Click the download button above the code. Then right-click the file and choose **Run with PowerShell**.
3. Follow its questions. It downloads what it needs and tells you what to tap on the watch.

**On Mac or Linux,** or if you prefer to do it by hand, follow the watch steps in the [install guide](https://github.com/tylerwarburton/sprite-core/blob/claude/project-thread-wgjjcl/docs/INSTALL.md). In short: turn on the watch's developer options, connect to it over Wi-Fi with Google's `adb` tool, and install the file that starts with **opencoms-watch-v**.

Turn **Wireless debugging** off on the watch when you're done, to save battery.

After that the watch updates itself: open OpenComs on it, go to the last page and tap **Update**. The first time, allow it to install apps.

## 6. Talk

![Four watch screens: pick an agent, talk, it works on it, the answer.](images/talk.jpg)

1. Open OpenComs on the watch and turn the dial, or swipe, to pick an agent.
2. **Hold** anywhere on the screen and talk.
3. **Let go** to send.

You hear a short answer. If there is more, tap **More**, or read it on your phone.

Good first things to try:

- "What can you do for me from here?"
- "Give me a two-sentence summary of the newest file in my Downloads folder." This one may ask for your OK first.
- "Ask me in my inbox in five minutes whether I've had enough water."

## When something doesn't work

| What you see | What to do |
|---|---|
| "Running scripts is disabled on this system" | On Windows, type `npx.cmd` instead of `npx`. |
| The QR code is cut off | Use the one that opened in your browser, or paste the link that's printed under it. |
| "Computer offline" | The command has to keep running, and the computer has to be awake. |
| The code ran out | Type `qr` in the terminal and press Enter. |
| The phone doesn't find the watch | Pair the watch with the phone first, in Galaxy Wearable or the app for your watch. |
| A message arrives late | The test builds can't wake a sleeping phone yet. Open the app and it comes in. |

Tired of starting the command? In the app, open **Settings**, tap your computer and turn on **Start with the computer**.

## What happens to your messages

Your agents run on your own computer, signed in as you. Messages between your phone and computer pass through a relay server, encrypted so that the relay can't read them. The company behind each agent still sees what you ask it, as usual.

There's one exception to know about. If you give your personal OpenComs address to an agent that runs somewhere else, the relay handles that agent's messages in readable form. Nothing in this guide uses that. [The relay's README](https://github.com/tylerwarburton/sprite-core/tree/claude/project-thread-wgjjcl/packages/relay#readme) has the details.

To stop, press Ctrl+C on the computer and tap **Unlink my computer** in the app.

Stuck? [Open an issue](https://github.com/tylerwarburton/sprite-core/issues/new/choose) and say which phone, watch and agent you use.

---

*Drafted with AI and checked against OpenComs 0.1.14 on December 26, 2026. The screens are from the app, with letters in place of company logos. OpenComs is MIT licensed and isn't affiliated with the companies whose agents it connects to.*
