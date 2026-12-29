# ContextCon

[Event](https://www.hackerearth.com/challenges/hackathon/contextcon-remember-everything/) · [Details](https://www.hackerearth.com/lp/challenges/contextcon) · due January 18, 2027, 2:59 AM Eastern (January 17, 11:59 PM Pacific) · theme 7, "Show Your Work"

> **Draft of an idea.** None of the memory feature is built. The text below describes it as planned in [plan.md](plan.md). Check every sentence against the finished feature before submitting.

**Go only if the organizer answers yes by January 6.** Every project must use Meko, Yugabyte's context engine for agents. Neither event page says whether existing software may enter.

## Question for the organizer

The owner sends this to the contact on the event page:

> OpenComs is an open source app (MIT) for talking to AI agents from a phone and watch. This version was written from December 19, 2026, after an earlier watch prototype. We would add shared memory with Meko during the contest and say clearly what is new. May it enter? And may a project use the open source Meko on the person's own computer, or must it use Meko Cloud?

## Name and tagline

**OpenComs**: tell one agent, and see what the others do with it.

## Description

**The problem.** People use more than one AI agent. What you tell one, the others don't know. When they do share a memory, it's hard to see where an answer came from, or to take a wrong fact back.

**What it does.** Hold the button on your watch and tell Claude: "Remember, the Marsh meeting moved to Tuesday." Later, ask ChatGPT to plan your week. It gets that note. Below the answer, your phone lists the notes ChatGPT was given: what they say, which agent you told, and when. Say "forget the Marsh meeting" and confirm. The note is deleted, along with the saved turns that used it.

**How we use Meko.** The OpenComs program on your computer talks to Meko over MCP, so agents need no Meko setup of their own.

| Part of Meko | Use |
|---|---|
| Memory | Each note, saved word for word under the agent you told |
| Knowledge | Files you add in Meko are searched together with the notes |
| Conversations | Only the turns that saved or were given a note |
| Decision traces | For each of those turns: what was looked up, found and saved |

**Who decides.** Only your own words save a note. A web page or file that an agent reads can't add one. Memory is off until you turn it on.

**How it's built.** One module in the bridge, the TypeScript program that runs next to your agents. It adds the notes to your message before any agent gets it, so it doesn't depend on the agent or its model.

## What is new

Before the contest feature, OpenComs already carried messages between watch, phone and agents, with a separate history for each conversation. New: saving, finding, listing and forgetting shared notes with Meko.

## Video, under 5 minutes

Made-up data, one take where possible.

1. The problem, in two sentences.
2. Tell Claude the note on the watch.
3. Ask ChatGPT in a new conversation. Show the answer and the list below it.
4. Open the same turn in Meko: the lookup, and the note it returned.
5. Correct the fact: forget the note, save the new one, ask a third agent.
6. Forget it for good. Ask in a new conversation, and show it's gone from Meko.
7. Say what forgetting doesn't reach (see the plan).

## How a strict judge would score it

Our own estimate, for the finished smallest version.

| Criterion | Weight | Estimate | Why |
|---|---|---|---|
| Use of Meko | 30 | 17 | They ask for conversations, memory, learning, knowledge, artifacts and decision tracing, plus Postgres and sharing. We use four of the six, and share between agents, not people. |
| Impact and usefulness | 25 | 15 | A common problem, but no outside users to show |
| Technical execution | 20 | 14 | A real app with tests; the new part is small |
| Innovation | 15 | 8 | Shared memory is Meko's own pitch. Ours is the list under each answer, and forgetting. |
| Presentation | 10 | 8 | A watch and two agents are easy to follow |

About 62 of 100. The hard question is "why not connect Claude and ChatGPT to Meko directly?" Our answer: it works by voice, also for agents that can't use tools, and the person sees and removes notes in the same chat.

The $1,000 prize for shared memory fits best. It asks for agents that build on each other's learning, with a clear decision trace.

## What to submit

- [ ] Public repository with setup steps.
- [ ] Video under 5 minutes
- [ ] Optional: a page on how it's built and how Meko is used
- [ ] Registration by the owner: name, email, company, LinkedIn and GitHub profiles
- [ ] Finalists show their project live online. The date isn't set.
