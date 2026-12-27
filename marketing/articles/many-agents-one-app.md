---
title: "One app, many AI agents: what it takes to connect tools that never agreed on anything"
published: false
description: "Every company's AI agent starts, streams and asks permission in its own way. Here is how OpenComs puts them behind one small interface."
tags: ai, typescript, opensource, agents
cover_image: images/cover-agents.jpg
---

Claude Code, Codex, Grok Build, GitHub Copilot and OpenClaw can all do roughly the same thing: take a task in plain words, use tools and report back. From the outside they look interchangeable.

Then you try to write one program that talks to all of them.

[OpenComs](https://github.com/tylerwarburton/sprite-core/tree/claude/project-thread-wgjjcl) puts AI agents on an Android phone and a Wear OS watch. On the watch you turn the dial to another agent and hold to talk, and it shouldn't matter who made it. Below is what sits behind that, and where the agents refused to be the same.

## Use the vendor's own tool

People already pay for a Claude or ChatGPT plan. Asking them for an API key as well means a second bill for the same assistant. So the first choice was to use the plan, in the way each vendor allows.

For most of them, that means running the vendor's own command line tool, unmodified, signed in by you. OpenComs starts it on your computer and never asks for your password.

| Agent | How OpenComs talks to it | Paid by |
|---|---|---|
| Claude | Claude Code, kept running between messages | Your Claude plan |
| ChatGPT | "Sign in with ChatGPT", then OpenAI's API | Your ChatGPT plan |
| Codex | `codex app-server`, kept running | Your ChatGPT plan |
| Grok | Grok Build, `grok -p` | Your Grok plan |
| GitHub Copilot | `copilot --acp` | Your Copilot plan |
| OpenClaw, Hermes, Ollama, LM Studio | The local server each one offers | Whatever you set up there |
| OpenRouter | Its API | An API key |

![Four ways in: command line tools, local servers and web APIs through the bridge, and agents that run elsewhere through the relay.](images/adapters.jpg)

Two big names are missing from the plan rows. Google's terms don't let other apps use a Gemini plan's sign-in, so Gemini works with an API key instead. Microsoft offers no public way for apps to use Microsoft Copilot.

Claude, ChatGPT, Grok and OpenClaw have answered on real devices. Copilot's sign-in works, but it hasn't given a real answer yet, because the test account has no Copilot plan. Hermes, Ollama and LM Studio are built but haven't been tried with the real programs.

## The interface

Each agent is one adapter. The required part is small: some names, "can this be used here?" and "answer this message".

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

Everything else is optional: streaming, listing models, taking pictures, asking for permission. An adapter that leaves something out doesn't break anything. The phone just doesn't offer it.

That keeps the phone and watch simple. They don't know what a Codex sandbox is. They know that this agent can take pictures and that one can't.

## Permission is where they differ most

Here is the question that matters when an agent works on your computer while you're out: what may it do without asking?

Every tool has its own answer, under its own names. OpenComs shows three choices:

| | Claude Code | Codex | Copilot |
|---|---|---|---|
| **Ask** | Its default mode, and questions go to the phone | Read-only sandbox, and the rest goes to the phone | Manual |
| **Auto** | Its auto mode, with Anthropic's safety check | Works in its folder, and OpenAI's automatic review decides the rest | Assisted |
| **Full auto** | Nothing is checked | No sandbox, no questions | Allow All |

The names match, but the behavior underneath doesn't quite. When Claude's safety check stops a step in Auto, you get to decide on your phone. When OpenAI's review refuses one, it stays refused. It's better to say so than to pretend that the word "Auto" makes them equal.

One rule holds for all of them: **if anything goes wrong, fall back to asking, never to something freer.** No answer counts as no.

### The one that couldn't ask

Grok Build was the hard case. In our tests with version 2.0.25, it never stopped to ask through the interface that programs use, whatever mode it was started in. It ran commands and used connected tools straight away.

There was no "Ask" to offer. So Grok gets a switch instead. Until you turn on "Change things on my computer" on a new setup, OpenComs starts it with rules that refuse every command and file change, and offers it only tools that look things up.

Connected tools were trickier. Grok's rules can refuse tools by pattern, and a refusal beats any permission. So "allow only these two" can't be written directly. It has to be turned around into patterns that, together, match every name *except* those two. The code builds them letter by letter from the names you allowed.

If Grok updates to a version whose patterns haven't been checked, connected tools stay off until they have been.

## A protocol for agents that have no tools

Agents should also be able to write first: "the build is done", "which of these two?". The tidy way is to give each one a tool to call. But not every agent accepts tools from outside, and a local model may have none.

They can all write text, though. So every agent is told that it can put this in a reply:

```
<<<question in="5m" choices="Tea | Coffee">>>
Tea or coffee?
<<<end>>>
```

The bridge takes the block out of the reply, waits five minutes and puts the question in your inbox. Your answer goes back to that agent as its next message. The agent needs no timer and no tools, and the time survives a restart of the bridge, because it's kept in a file.

It isn't elegant, but it works with anything that can follow an instruction.

Agents that run elsewhere have another way in. The relay speaks the Model Context Protocol, with tools such as `notify_me`, `ask_me` and `check_inbox`. You give such an agent your personal address. That path has a privacy cost: the relay handles those messages in readable form, unlike the ones between your phone and computer. [The relay's README](https://github.com/tylerwarburton/sprite-core/tree/claude/project-thread-wgjjcl/packages/relay#readme) has the details.

## Speed was a design problem, not a network problem

Early on, asking Codex "Who are you?" took 34 seconds. The network had almost nothing to do with it:

- A new Codex process was started for each message.
- It used the thinking level from the computer's own settings, which was set very high for real work.
- It searched the web and read documentation to find out who it was.

Now the process stays open, quick questions get little thinking, and Codex says itself when something is real work and deserves the full setting. The same question took 4.4 seconds in one run on the same computer. That's one measurement, not a benchmark, but the lesson holds: **starting the agent and letting it overthink cost far more than sending the message.**

Replies are also streamed where the agent allows it, sentence by sentence, so the voice can start before the answer is finished.

## Telling an agent that it's on a wrist

The last thing they have in common is that none of them expects a screen the size of a coin. Without help you get four paragraphs and a table.

So each agent is told that you're on a watch, that the first sentences are read aloud and that the rest is on the phone. The instruction includes a line we'd recommend to anyone building something similar:

> This changes how you report, not what you can do.

Without that thought, "be brief" easily becomes "do less". The work should be as thorough as at a desk. Only the report gets shorter.

## Add yours

If your agent has a command line or an HTTP address, it can be an adapter. An OpenAI-style chat endpoint is mostly configuration, because the adapter for those already exists.

Start in [`packages/bridge/src/adapters`](https://github.com/tylerwarburton/sprite-core/tree/claude/project-thread-wgjjcl/packages/bridge/src/adapters). [AGENTS.md](https://github.com/tylerwarburton/sprite-core/blob/claude/project-thread-wgjjcl/AGENTS.md) lists every place a new agent touches. It's written for AI agents, so you can also point yours at it and let it add itself.

---

*Drafted with AI and checked against the code of OpenComs 0.1.14 on December 26, 2026. Product names belong to their owners. OpenComs is MIT licensed and isn't affiliated with any of them.*
