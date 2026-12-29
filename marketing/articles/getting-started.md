---
title: "Put Claude, ChatGPT or Grok on your Wear OS watch: a step-by-step guide"
published: false
description: "From nothing to your first spoken answer: install OpenComs, run one command, scan one code."
tags: tutorial, ai, wearos, android
cover_image: images/cover-start.jpg
---

At the end of this guide you hold your watch, ask Claude, ChatGPT or Grok something, and hear the answer. It uses [OpenComs](https://github.com/tylerwarburton/OpenComs/tree/main), a free, open source app, and the plans you already have.

![You hold the watch and ask what's left on your calendar, let go, and the answer appears.](images/talk.gif)

The watch is the slow part, because the app isn't on Google Play yet. If you don't have one, stop after step 4 and use the phone alone.

## What you need

- An Android phone with Android 8 or newer.
- A computer with [Node.js](https://nodejs.org) 22 or newer. It has to be on while you use its agents.
- A plan for at least one of these: Claude (Pro, Max or Team), ChatGPT (Plus or Pro), Grok, Gemini or GitHub Copilot (both have a free one too). An API key also works for some agents, and so does OpenClaw on your computer.
- For the watch: Wear OS 3 or newer, for example a Galaxy Watch 4 or later. It has been used on Galaxy watches so far.

OpenComs is an early test build, so expect rough edges. Claude, ChatGPT, Grok and OpenClaw have answered on real devices. Gemini, GitHub Copilot and the other agents in the app are newer, and we haven't confirmed a real answer from them yet.

## 1. Install the phone app

On your phone, open the [download page](https://github.com/tylerwarburton/OpenComs/releases/tag/opencoms-dev) and tap the file that starts with **opencoms-phone-v**. Android asks whether your browser may install apps. Allow it, then tap **Install**.

That question appears for every app from outside Google Play. You can take the permission back afterwards.

## 2. Pick your agents

Open OpenComs and tap **Get started**. Tap every agent you use: Claude, ChatGPT, Gemini, Grok and so on. Then tap **Continue**.

You can add more later, so one is enough to start.

## 3. Run one command on your computer

You only do this once. The phone shows the command for Windows, Mac or Linux.

<img src="images/step-computer.png" width="300" alt="The phone app says: Now your computer, once. Open PowerShell, type npx.cmd opencoms, and scan the code that appears.">

Open a terminal. On Windows that's PowerShell. Type:

```bash
npx opencoms        # Mac or Linux
npx.cmd opencoms    # Windows
```

The first time, `npx` asks whether it may download the package. Press Enter.

A QR code appears in the terminal, and the same code opens in your browser. On the phone, tap **Scan the code** and point it at the screen. The code works once, for 10 minutes. If it runs out, type `qr` and press Enter for a new one.

The phone and computer don't have to be on the same Wi-Fi, and you don't have to change your router or firewall.

Keep the terminal window open: closing it disconnects your phone from your agents. (Once everything works, **Settings** > **Devices** > your computer > **Start with the computer** saves you from starting it by hand.)

## 4. Let it link your agents

The agents you picked now link one after another. OpenComs sends each one a test message, and a green check means it answered. If a row stops, it needs something from you:

- **Sign in.** You sign in with the company itself. For Claude, ChatGPT and Gemini, that page opens **on the computer**. For Grok and GitHub Copilot, you finish it on the phone.
- **Install.** The agent's own command line tool isn't on the computer yet. The phone shows the exact command and asks first.
- **Link.** There is something to read first. With a Gemini plan, for example, Google may use what you send, unless you turn that off in its settings.
- **Choose.** Copilot is several products. Only GitHub Copilot can be linked today.

Then you choose how much they may do on your computer by themselves. Start with **Ask me**. **Auto** leaves the decision to the agent's own safety check, and you can switch any agent to it later.

All of this runs on your existing plans. If you use an API key instead, you enter it on the agent's own page, and the company bills it separately.

If you don't have a watch, tap **Next: your watch**, then **Later**. Open an agent in the app and ask it something.

## 5. Put it on your watch

The watch app has to be sent from a computer. It takes about five minutes the first time.

**On Windows,** the easy way is a script:

1. Open [install-opencoms.ps1](https://github.com/tylerwarburton/OpenComs/blob/main/scripts/install-opencoms.ps1).
2. Click the download button above the code. Then right-click the file and choose **Run with PowerShell**.
3. Follow its questions. It downloads what it needs and tells you what to tap on the watch.

**On Mac or Linux,** or if you prefer to do it by hand, follow the watch steps in the [install guide](https://github.com/tylerwarburton/OpenComs/blob/main/docs/INSTALL.md). In short: turn on the watch's developer options, connect to it over Wi-Fi with Google's `adb` tool, and install the file that starts with **opencoms-watch-v**.

Turn **Wireless debugging** off on the watch when you're done, to save battery.

When the app is on the watch, the phone notices and asks you to say hello. Hold the watch screen, talk and let go. Your words and the answer show up on the phone.

<img src="images/step-hello.png" width="300" alt="The phone app says: It works. That was your first message.">

After that the watch updates itself: open OpenComs on it, go to the last page and tap **Update**. The first time, allow it to install apps.

## 6. Talk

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
| The computer can't find npx | Install Node.js 22 or newer, then open a new terminal window. |
| An agent says "Not linked yet" | Tap **Try again** in its row. If you changed something on the computer, tap **Check again**. |
| "Computer offline" | The command has to keep running, and the computer has to be awake. |
| The code ran out | Type `qr` in the terminal and press Enter. |
| The phone doesn't find the watch | Pair the watch with the phone first, in Galaxy Wearable or the app for your watch. |
| A message arrives late | The test builds can't wake a sleeping phone yet. Open the app and it comes in. |

## What happens to your messages

Your agents run on your own computer, signed in as you. Messages between your phone and computer pass through a relay server, encrypted so that the relay can't read them. The company behind each agent still sees what you ask it, as usual.

There is one exception. If you give your personal OpenComs address to an agent that runs somewhere else, the relay handles that agent's messages in readable form. Nothing in this guide uses that. [The relay's README](https://github.com/tylerwarburton/OpenComs/tree/main/packages/relay#readme) has the details.

To stop, press Ctrl+C on the computer and tap **Unlink my computer** in the app.

Stuck? [Open an issue](https://github.com/tylerwarburton/OpenComs/issues/new/choose) and say which phone, watch and agent you use.

---

*Drafted with AI and checked against OpenComs 0.1.17 and app 0.1.837 on December 27, 2026. The screens are from the app, with made-up messages. OpenComs is MIT licensed and isn't affiliated with the companies whose agents it connects to.*
