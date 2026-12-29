---
title: "One app, many AI agents: the hard part was asking permission"
published: false
description: "Claude waits for your OK. Grok doesn't know how to ask. Notes from putting a dozen AI agents behind one interface, on a watch."
tags: ai, typescript, opensource, agents
cover_image: images/cover-agents.jpg
---

Ask Claude Code to delete a file and it can stop and wait for your OK. Give Grok Build the same job from another program and it goes ahead. In our tests it never asked, whichever mode we started it in.

We ran into this while building [OpenComs](https://github.com/tylerwarburton/OpenComs/tree/main), an open source app that puts AI agents on an Android phone and a Wear OS watch. You turn the dial to pick an agent, hold the screen and talk. For that to work, a dozen tools from different companies have to look the same from your wrist. Sending them a question was easy. Most of the work went into what they do next.

![The watch turns from Claude to ChatGPT to Grok, and each shows its answer.](images/dial.gif)

## Borrowing the plan you already have

If you pay for Claude or ChatGPT, you don't want a second bill for an API key. So where a company allows it, OpenComs starts that company's own command line tool on your computer, unmodified and signed in by you. It never sees your password.

| Agent | How OpenComs talks to it | Paid by |
|---|---|---|
| Claude | Claude Code, kept running between messages | Your Claude plan |
| ChatGPT | "Sign in with ChatGPT", then OpenAI's API | Your ChatGPT plan |
| Codex | `codex app-server`, kept running | Your ChatGPT plan |
| Grok | Grok Build, `grok -p` | Your Grok plan |
| GitHub Copilot | `copilot --acp` | Your Copilot plan |
| Gemini | Google's Antigravity CLI, `agy acp` | Your Google AI plan |
| OpenCode, Kimi Code | `opencode acp`, `kimi acp` | Whatever you use in them |
| OpenClaw, Hermes, Ollama, LM Studio | The local server each one offers | Whatever you set up there |
| OpenRouter | Its API | An API key |

Claude, ChatGPT, Codex, Grok and OpenClaw have answered on a real phone or watch. The rest are built and pass their tests, but nobody has confirmed an answer on a device yet.

Personal Microsoft Copilot isn't on the list because Microsoft offers no interface for it, and its terms rule out automated use.

![Four ways in: command line tools, local servers and web APIs through the bridge, and agents that run elsewhere through the relay.](images/adapters.jpg)

## What an adapter looks like

A program called the bridge runs on your computer and holds one adapter per agent. An adapter has to say whether its agent can be used here, and how to send it a message. This one is complete:

```ts
import type { Adapter, AgentTurn } from "./types.js";

export class MyAgent implements Adapter {
  id = "my-agent";
  kind = "my-agent";
  name = "My Agent";
  characterId = "agent";

  async available() {
    const res = await fetch("http://127.0.0.1:9000/health").catch(() => null);
    return !!res?.ok;
  }

  async send(turn: AgentTurn, onStatus: (s: { state: "thinking" }) => void) {
    onStatus({ state: "thinking" });
    const res = await fetch("http://127.0.0.1:9000/ask", {
      method: "POST",
      body: JSON.stringify({ instructions: turn.system, message: turn.text }),
    });
    if (!res.ok) throw new Error(`My Agent returned ${res.status}`);
    return res.text();
  }
}
```

Streaming, model lists, pictures and permission requests are optional. If an adapter leaves one out, the phone doesn't show it.

Copilot, Gemini, OpenCode and Kimi Code were less work than the others because all four speak the [Agent Client Protocol](https://agentclientprotocol.com), which was made for code editors. They share one adapter. Each adds a short block with its command, the names of its permission modes and how to sign in.

## Three words for a dozen permission systems

An agent on your computer can delete files and send mail while you're in the supermarket. Each tool has its own settings for what it may do without asking. On the phone we wanted three choices:

| | Claude Code | Codex | Copilot |
|---|---|---|---|
| **Ask** | Its default mode, and questions go to the phone | Read-only sandbox, and the rest goes to the phone | Manual |
| **Auto** | Its auto mode, with Anthropic's safety check | Works in its folder, and OpenAI's automatic review decides the rest | Assisted |
| **Full auto** | Nothing is checked, except as below | No sandbox, no questions | Allow All |

The same word still hides differences. If Claude's safety check stops a step in Auto, the question comes to your phone and you can overrule it. If OpenAI's review refuses a step in Codex, it stays refused. OpenCode has no safety check, so we don't offer Auto for it. Google's tool can only be told to stop asking when it starts, so Gemini has no Full auto.

OpenCode also runs everything without asking unless its settings say otherwise, and those settings can be spread over several files. OpenComs starts it with a profile that asks, then checks before each message that the profile is really in use. If it isn't, the message isn't sent.

When something breaks, every adapter has to fall back to asking. If you don't answer a request, the agent is told no.

Mail and calendar have a rule of their own. If you connected them to your Claude or ChatGPT account, those agents can read them here too. Sending, changing or deleting asks you first even in Full auto, unless you allowed that app in Codex's own settings. We've only tested this with a pretend mailbox so far.

## Grok can't ask, so at first it may only look

Back to the tool that never asks. We tried Grok Build 2.0.25 in each of its modes, through the interface other programs use. It ran commands and called connected tools straight away.

Calling that "Ask" would have been a lie, so Grok gets a switch instead. On a new setup, "Change things on my computer" is off. OpenComs then starts Grok with rules that refuse every command and file change, and offers it only tools that look things up.

Connected tools (MCP servers) needed a trick. Grok can refuse tools by pattern, and a refusal beats any permission. That means you can't write "refuse everything, but allow this one". You have to refuse every *other* name.

Say you want to allow only a tool called `kb__get`. These are the patterns our code produces, where `[!k]` means "any character except k":

```
[!k]*      k[!b]*     k
kb[!_]*    kb         kb_[!_]*
kb_        kb__[!g]*  kb__
kb__g[!e]* kb__g      kb__ge[!t]*
kb__ge     kb__get?*
```

Anything that starts with another letter is refused, then anything whose second letter is wrong, and so on to the end. The last pattern catches longer names, such as `kb__get_all`. One name gets through.

It depends on how Grok reads patterns, so the bridge checks the version first. If you run one we haven't tried, connected tools stay off.

## Letting an agent write first

We wanted agents to be able to come back later with "the build is done" or "which of these two?". Normally you'd give them a tool for that, but some don't accept tools from outside, and a small local model may not use tools at all.

All of them can write text. So each one is told that it can put this in a reply:

```
<<<question in="5m" choices="Tea | Coffee">>>
Tea or coffee?
<<<end>>>
```

The bridge cuts the block out, waits five minutes and puts the question in your inbox. Your answer goes back to the agent as its next message. The timer is kept in a file, so it survives a restart. It's a crude format, but all it asks of an agent is to write three lines of text.

Agents that run somewhere else can reach you through a server of ours, the relay, which has tools like `notify_me` and `ask_me`. Be aware of what that costs you: the relay handles those messages in readable form, while messages between your own phone and computer are encrypted end to end. [The relay's README](https://github.com/tylerwarburton/OpenComs/tree/main/packages/relay#readme) has the details.

## 34 seconds to say "I'm Codex"

An early version took 34 seconds to answer "Who are you?" through Codex. The network had almost nothing to do with it.

![Asking Codex who it is took 34 seconds at first, and 4.4 seconds after the changes.](images/codex-time.jpg)

We were starting a new Codex process for every message. It was using the thinking level from the computer's own settings, which was turned up very high for real work. And it had read documentation and searched the web to find out who it was.

Now the process stays open and quick questions get little thinking. When Codex sees that a request is real work, it says so and the bridge runs it at the full setting. The same question on the same computer then took 4.4 seconds. We measured each once, so don't read it as a benchmark.

## Telling an agent it's on a wrist

Left alone, an agent answers a watch the way it answers a desk, with four paragraphs and a table. We tell each one that you're on a watch, that only the start is read aloud and that the rest is on your phone.

The prompt also has this line, which is worth copying if you build something similar:

> This changes how you report, not what you can do.

It's there so that "keep it short" isn't taken as "do less of the work".

## If your agent is missing

Anything with a command line or an HTTP address can become an adapter. If it speaks the Agent Client Protocol or offers an OpenAI-style chat endpoint, most of the code is already there.

The adapters are in [`packages/bridge/src/adapters`](https://github.com/tylerwarburton/OpenComs/tree/main/packages/bridge/src/adapters), and [AGENTS.md](https://github.com/tylerwarburton/OpenComs/blob/main/AGENTS.md) lists every file a new agent touches. That file is written for AI agents, so you could ask yours to add itself. OpenComs is an early test build, and if yours turns out to have a fourth idea of what "ask" means, [we'd like to hear about it](https://github.com/tylerwarburton/OpenComs/issues/new/choose).

---

*Drafted with AI and checked against the code of OpenComs 0.1.17 on December 27, 2026. The screens are from the app, with made-up messages. Product names belong to their owners. OpenComs is MIT licensed and isn't affiliated with any of them.*
