---
title: "Your AI agents belong on your wrist"
published: false
description: "Agents now work for an hour and then wait for one word from you. A watch is a good place to say it."
tags: ai, wearos, productivity, opensource
cover_image: images/cover-wrist.jpg
---

<!-- TYLER, FILL THIS IN before publishing: two or three sentences on the moment you wanted this. Where were you, what was the agent waiting for? If you'd rather not, delete this comment. The article works without it. -->

Give an AI agent a job and it can read the files, write the code and run the tests without you. An hour later it wants to send the email that tells everyone it's done, and it stops to ask if that's OK.

You're in the kitchen. The agent waits until you're back at your desk, for a one-word answer.

[OpenComs](https://github.com/tylerwarburton/OpenComs/tree/main) is an open source app that sends that question to your watch instead. This is why we think a watch suits it, and where it doesn't.

![A request on the watch: an email with its recipient and text, and the buttons Deny and Allow below it. Allow is tapped.](images/allow.gif)

## What's left for you to do

Chatting with an AI took a keyboard, a screen and your attention. Once an agent does the work, your part shrinks to a few short moments. You think of something ("check why last night's backup failed"). It needs a decision ("the hotel wants an answer today, should I book it?"). It needs permission to send something. Or it's finished, and two of the charts were wrong but it fixed them.

You can handle any of those in a sentence. Your phone can do it too, and it's the better place for anything long. But you take the phone out to answer one question, and four minutes later you're reading something else. A watch gives you much less to wander into, and it's already on your arm when you're carrying groceries or walking the dog.

## One watch, several companies

The AI companies have noticed. In November and December 2026, [Claude, ChatGPT's Dots, Grok Bot and Meta's Muse](https://9to5mac.com/2026/12/18/apple-watch-ai-apps-chatgpt-claude-grok-bot-muse-siri/) all arrived on the Apple Watch, each with its own app for its own assistant.

If you use Claude for code, ChatGPT for questions and something of your own on a machine at home, that's a lot of places to look. OpenComs runs on Android phones and Wear OS watches and gives each agent a page in the same app. You turn the dial to pick one, hold the screen to talk and let go to send. Whatever they send you lands in one inbox. The agents themselves run on your own computer, on the plans you already pay for.

![You hold the watch and ask what's left on your calendar, let go, and the answer appears.](images/talk.gif)

## What a small screen forced us to decide

Agents love an introduction, and a watch has no room for one. So each agent is told that you're on your wrist and should start with the result. The watch reads out three sentences at most, about 20 seconds. The rest is behind "More" and on your phone.

Requests were harder. When an agent wants to send an email, you see who it goes to, the start of the text and two buttons, Deny and Allow. An earlier version put the buttons below the full text, so you had to scroll past everything before you could allow it. That was safer on paper and annoying in practice, so now they're always in view. If the text is cut off, the screen says "Read all" and a tap shows the rest. If the watch can't show all of it, there is no Allow button. And if you don't answer in time, the agent doesn't go ahead.

Approving every small step gets old within an hour. For agents that support it, you can pick Ask, Auto, where the agent's own safety check decides, or Full auto, where nothing is checked. Full auto is quick and risky, and the app tells you so before you turn it on.

Then there's the agent that won't leave you alone. Agents that connect over the internet share ten messages a day by default. None of them can ring your phone like a call until you allow it, and then three times a day at most.

## Where a watch is the wrong tool

You won't review code on a watch. If a request is complicated, tap the phone icon and read it there. Speech recognition gets names wrong. Talking to your wrist on a train still feels a bit odd.

The bigger worry is how easy "yes" becomes. A request you allow without reading is worse than one that waits an hour. The watch can put the text in front of you, but you still have to read it.

## If you want to try it

OpenComs is an early test build, so things change and break. You need an Android phone, a Wear OS watch and a computer that stays on. It has been used on Galaxy watches so far. Getting the app onto the watch still takes a computer and a few steps, and there's no iPhone or Apple Watch version.

The [getting-started guide](getting-started.md) goes from nothing to a first answer. The code is on [GitHub](https://github.com/tylerwarburton/OpenComs/tree/main) under the MIT license.

---

*Drafted with AI and checked against the code of OpenComs 0.1.18 on December 27, 2026. The screens are from the app, with made-up messages. OpenComs isn't affiliated with the companies whose agents it connects to.*
