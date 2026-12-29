# LinkedIn and Facebook

LinkedIn allows 3,000 characters and shows the first two or three lines before "see more", so those have to stand alone. Attach the picture or video to the post and put the link in the first comment. The long versions in [build-in-public.md](build-in-public.md) are written for LinkedIn too.

## Start of the year

clip: `todo`, effects only (square, 9 seconds, no company logos). For early January, before the launch post. The paragraph in brackets is for Tyler: a real moment, or delete it.

```linkedin
I wanted AI closer than my phone. So I put it on my watch.

I hold the screen, ask my question and let go. A moment later, one of my AI agents answers out loud. It feels like a walkie-talkie with an AI on the other end.

[TYLER: one real moment, two sentences. Where were you, what did you ask, what came back?]

It's called OpenComs. My first version only worked through one agent system. Over the holidays I started again from scratch, with AI agents doing much of the coding, and now I can talk to Claude, ChatGPT, Grok and OpenClaw from the same watch. I turn the dial to pick who I'm talking to.

The agents run on my own machines, through the plans I already pay for. Messages between them and my phone are encrypted. And it's open source, so you can read how it works or change it.

It's early. You need an Android phone, a Wear OS watch and a computer that stays on, and some things will break. If that sounds like fun, I'm looking for people to try it and tell me what annoys them.

What's the first thing you'd ask, if an AI was always on your wrist?

OpenComs is my own project, not affiliated with or endorsed by the companies named here.

#AIAgents #WearOS #OpenSource
```

First comment:

```linkedin
Code and install steps: https://github.com/tylerwarburton/OpenComs
```

If the Medium article is out by then, add a second line to that comment: "The longer story: " and its link.

## 1. Launch

video: `launch`. Hold until you've pressed Allow on your wrist once, and a finished job has landed in your inbox.

```linkedin
AI agents can work on their own for an hour. Then they stop to ask one question, and wait until you're back at your desk.

I'm building OpenComs to fix that.

It puts the agents you already use on your watch and phone. You hold the watch, ask, let go, and hear the answer. When an agent finishes a job, it leaves you a message. When it wants to send an email or run a command, you can read exactly what it's about to do and press Allow or Deny.

It works with Claude, ChatGPT, Grok and OpenClaw, through the plans you already have. The agents run on your own computer, and messages between it and your phone are encrypted.

It's open source, and it's early: an Android phone and a Wear OS watch, some assembly required.

If you have both and like trying unfinished things, I'd be glad to hear what breaks for you. The link is in the first comment.

Music: Favorite by Alexander Nakarada (shortened, volume changed)
https://creatorchords.com
Licensed under Creative Commons Attribution 4.0 International (CC BY 4.0)
https://creativecommons.org/licenses/by/4.0

#AIAgents #WearOS #OpenSource
```

First comment:

```linkedin
Code and install steps: {link}
```

## 2. The approval problem

picture: `3-approve`. Hold until you've pressed Allow on your wrist once.

```linkedin
Everyone who uses AI agents at work ends up choosing between two bad settings.

Ask me about everything, and I become the agent's assistant. Ask me about nothing, and I find out later what it did.

What I wanted was a colleague who checks in at the right moment. "I'm about to send this to Sam, OK?" I look, I say yes, we both carry on.

So that's how OpenComs does it. The request comes to your watch with who it goes to and the full text. Allow, Deny or Later. And each agent that's able to ask has its own setting: ask every time, ask when it matters, or go ahead.

Some agents can't ask at all. Grok's tool is one, so in a new setup it can't change anything on your computer until you switch that on.

How do you handle this today? I'm curious what other people have settled on.

#AIAgents #HumanInTheLoop
```

## 3. One place for all of them

picture: `works-with-wide`

```linkedin
I use several AI agents, and each has its own app, its own window and its own way of getting my attention.

They're good at different things, so I don't want to pick one. I want one place to talk to all of them.

OpenComs is my attempt at that, on a watch and a phone. Turn the dial, and you're talking to the next agent. It belongs to none of the AI companies, and the message format is open, so anyone can add an agent.

Claude, ChatGPT, Codex, Grok and OpenClaw answer today. GitHub Copilot, Gemini, OpenRouter, Hermes Agent, Ollama and LM Studio are built and still in testing.

Early test version, Android and Wear OS, open source.

Product names and logos belong to their owners. OpenComs is not affiliated with or endorsed by them.

#AIAgents #OpenSource
```

## 4. For developers

picture: `6-how-it-works`

```linkedin
How do you let a watch talk to an AI agent on your computer without opening a port or handing out your password?

This is how OpenComs does it:

1. A small Node program on your computer starts each vendor's own tool, signed in as you. OpenComs never sees your password.
2. The program and your phone both connect outwards to a relay, so there's no firewall to configure.
3. When you scan the pairing code, phone and computer exchange keys. After that the relay only carries sealed messages.
4. The watch talks to the phone. It stays simple on purpose.

The relay can't read your messages. It does see that there are messages, when, and how big they are, and the code for it is in the repository, so you can run your own.

Kotlin for the apps, TypeScript for the rest, MIT license. Most of it can be built and tested without a watch.

#OpenSource #WearOS #TypeScript #Kotlin
```

## 5. Looking for testers

picture: `post-wide`. Hold until the Google Play test is open.

```linkedin
I'm looking for people to test OpenComs.

You're a fit if you have an Android phone, a Wear OS watch, and an AI agent you already use most days.

What I need from you: install it, keep it for two weeks, and tell me what annoyed you. Setup takes a computer that can stay on.

What you get: your agents on your wrist, and an unreasonable amount of influence on what gets fixed next.

Comment or message me and I'll send you the details.

#WearOS #AIAgents #BetaTesting
```

## Facebook

For your own profile, where people know you and may not know what an agent is.

video: `launch`

```facebook
Some of you have asked what I've been building.

It's an app called OpenComs. I press on my watch, ask a question, and an AI on my computer at home answers me out loud. It works a bit like a walkie-talkie. I can pick which AI I'm talking to by turning the dial.

The code is open, and it's still an early test version for Android phones and watches. If you have both and like to tinker, tell me and I'll help you set it up.

Music: Favorite by Alexander Nakarada (shortened, volume changed)
https://creatorchords.com
Licensed under Creative Commons Attribution 4.0 International (CC BY 4.0)
https://creativecommons.org/licenses/by/4.0
```
