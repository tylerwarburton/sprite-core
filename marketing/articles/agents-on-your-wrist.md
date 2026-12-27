---
title: "Your AI agents belong on your wrist"
published: false
description: "Agents now work for an hour and then wait for one word from you. A watch is a good place to give it."
tags: ai, wearos, productivity, opensource
cover_image: images/cover-wrist.jpg
---

<!-- TYLER, FILL THIS IN before publishing: two or three sentences on the moment you wanted this. Where were you, what was the agent waiting for? If you'd rather not, delete this comment. The article works without it. -->

An AI agent can work alone for an hour. It reads the files, writes the code, runs the tests. Then it stops, because it needs to know whether it may send the email.

It's a one-word answer. You're in the kitchen, so it waits until you're back at your desk.

That is a strange way to work with something so fast. The agent isn't the slow part any more. The slow part is the distance between its question and your answer.

## The conversation got shorter

Talking to a chatbot was a desk activity. You typed, read a long answer and typed again. It needed a screen and your full attention.

Giving work to an agent is different. Most of the time there is nothing for you to do. What's left is a handful of short moments:

- **You think of something.** "Check why last night's backup failed."
- **It needs a decision.** "The hotel wants an answer today. Should I book it?"
- **It needs your OK.** "Send this email to Sam?"
- **It's done.** "The report is ready. Two charts were wrong, and I fixed them."

None of these needs a keyboard. They need you to notice, understand and say something brief. That's what a watch is good at.

![Three watch screens: talking to an agent, hearing its answer, and a request to send an email.](images/hero.jpg)

## Why not just the phone?

The phone works, and it's the right place for anything long. But a phone is a room full of other things. You take it out to answer one question, and four minutes later you're reading something else.

A watch has less to offer, and here that helps. You raise your wrist, handle one thing and lower it. It's also already there when you're carrying groceries, walking the dog or holding a child.

## One place for all of them

The big AI companies see this too. In November and December 2026, [Claude, ChatGPT's Dots, Grok Bot and Meta's Muse](https://9to5mac.com/2026/12/18/apple-watch-ai-apps-chatgpt-claude-grok-bot-muse-siri/) all arrived on the Apple Watch.

Each of those apps connects you to one company's assistant. Many people don't use just one. They might have Claude for code, ChatGPT for questions and something of their own on a machine at home. That makes three apps, three inboxes and three ways to say yes.

[OpenComs](https://github.com/tylerwarburton/sprite-core/tree/claude/project-thread-wgjjcl) takes the other route. It's an open source app for Android phones and Wear OS watches that gives every agent a page on the same watch. Turn the dial to pick one, hold the screen to talk, let go to send. Their messages and questions land in one inbox.

The agents run on your own computer, signed in as you, on the plans you already pay for.

![Four watch screens: pick an agent, talk, it works on it, the answer.](images/talk.jpg)

## A small screen makes hard rules

You can't shrink a chat window onto a watch. It only works if some decisions are made for you.

**The answer comes first.** Agents love an introduction, and on a watch there's no room for one. Every agent is told that you're on your wrist and should start with the result. The watch reads out three sentences at most, about 20 seconds. The rest waits behind "More", and on your phone.

**"Allow" comes last.** When an agent wants to send an email, you see who it goes to and the whole text. The buttons are below that, so you scroll past what you're allowing before you can allow it. If the full text can't be shown, there is no Allow button.

![Two watch screens: an email with its recipient and text, then the buttons Deny and Allow.](images/allow-or-deny.jpg)

**Silence means no.** If you don't answer in time, the agent doesn't go ahead.

**You choose how often you're asked.** Approving every small step on a watch gets old within an hour. For the agents that support it, you can choose Ask, Auto, where the agent's own safety check decides, or Full auto, where nothing is checked. The last one is quick and risky, and the app says so.

**Interruptions are limited.** An agent on your wrist can also be a pest on your wrist. Agents that connect over the internet get ten messages a day between them by default. Ringing your phone like a call is off for every agent until you allow it, and limited to three times a day.

## What a watch is bad at

It would be easy to oversell this, so here is the other side.

You won't review code on a watch. You shouldn't approve something you don't understand because the button is convenient. Tapping the phone icon opens the request on your phone, and for anything complicated that's the right move.

Speech recognition gets names wrong. Talking to your wrist on a train is still a bit odd.

There's also a real risk in making "yes" this easy. A request you allow without reading is worse than one that waits an hour. The watch can put the text in front of you, but it can't make you read it.

## Where it stands

OpenComs is an early test build. Things change and break. Today it needs an Android phone, a Wear OS watch and a computer that stays on. It has been used on Galaxy watches. Installing the watch app still takes a computer and a few steps, and there is no iPhone or Apple Watch version.

If that doesn't put you off, the [getting-started guide](getting-started.md) takes you from nothing to a first answer. The code is on [GitHub](https://github.com/tylerwarburton/sprite-core/tree/claude/project-thread-wgjjcl), under the MIT license.

And if you build agents, whichever app you use, try this once: assume that your user has one glance and one word. Then look at what your agent says when it needs them.

---

*Drafted with AI and checked against OpenComs 0.1.14 on December 26, 2026. The screens are from the app, with made-up messages and letters in place of company logos. OpenComs isn't affiliated with the companies whose agents it connects to.*
