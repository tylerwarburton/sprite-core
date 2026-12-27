# Reddit

One community at a time, days apart, with different text each time. Stay for the comments; that's where people decide.

**Read the rules in the sidebar right before posting.** Reddit couldn't be opened from here, so the rules below come from sites that collect them (December 2026, linked at the end), and from the launch plan, and they change. Rewrite the posts in your own words before using them: many moderators remove text that reads as generated.

| Community | Own projects allowed? | Watch out for |
|---|---|---|
| r/WearOS | Yes | Say it's yours. Start the title with [DEV] or "I built" |
| r/SideProject | Yes, that's what it's for | Title like "OpenComs - short description" |
| r/ClaudeAI | Yes, if built with or for Claude and free to try | More than 100 karma. Explain how Claude helped. Flair |
| r/opensource | Yes, with the Promotional flair | Your own work under 10% of what you post |
| r/selfhosted | Projects younger than three months only in the weekly New Project Megathread | OpenComs is three months old on March 19, 2027 |
| r/androidapps | No | It sends people to r/droidappshowcase |
| r/LocalLLaMA | Wait | It removes posts written by AI, and nobody has tried OpenComs with a real Ollama or LM Studio yet |

## r/WearOS

film: 20 seconds on your wrist, uncut, with the wait in it

Title:

```reddit-title
[DEV] I built an open source app to talk to Claude, ChatGPT and Grok on a Wear OS watch
```

```reddit
I wanted to ask my agents things without going back to my desk, so I built this. Each agent gets a page on the watch. You hold anywhere to talk, let go to send, and the answer is spoken and shown. The dial switches between agents.

What might interest people here:

- It works with the phone in your pocket. The agents themselves run on your computer, so that has to be on.
- Answers are kept short for the watch, with the rest behind "More".
- Volume is a swipe along the left edge.
- You can choose what the side buttons do while the app is open. Samsung locks the middle button unless you run one adb command.

What's rough: it isn't in the Play Store yet, so the first install on the watch needs adb over Wi-Fi from a computer. I've only tested it on a Galaxy Watch 7 and a Watch 8 Classic. If you have a Pixel Watch or anything else, I'd really like to know what happens.

It's mine and MIT licensed. Code and install steps: {link}

Which button would you want it on?
```

## r/ClaudeAI

film: a question to Claude on the watch, uncut. Hold until you've pressed Allow on your wrist once, and you're happy to say how much Claude wrote.

Title:

```reddit-title
I built an open source watch app for talking to Claude Code, and Claude wrote most of it
```

```reddit
Claude would work for a while, stop for a permission, and wait. I'd find out an hour later. So I built OpenComs: hold your watch, talk, let go, and Claude answers. When it wants to do something that needs a yes, the request shows up on the watch and the phone with Allow and Deny.

How it uses Claude: a small program on your computer runs the normal `claude` command, signed in as you, so it counts against your own plan. The app never sees your login. You can set Claude to ask every time, use its auto mode, or go ahead.

How Claude helped build it: it wrote most of the code, in several sessions at once, each on its own part (watch, phone, relay, the program for the computer). I decided what it should do and tested on my own watch. What worked best was a written spec that every session reads first, and changing the shared message format in its own step before anything that uses it. What worked worst was believing "done" before it had run on a real watch.

The app costs nothing to try and is MIT licensed; you need a Claude plan or API key. Android and Wear OS only for now, early, and getting it onto the watch takes adb. It also works with ChatGPT, Grok and OpenClaw.

{link}

Happy to go into any part of it.
```

## r/SideProject

video: `launch`

Title:

```reddit-title
OpenComs - a walkie-talkie for the AI agents on your computer
```

```reddit
You hold your watch, ask, let go, and Claude, ChatGPT, Grok or OpenClaw answers out loud. The agents run on your own computer, with the plans you already have.

I made it because I kept walking back to my desk to ask one question.

Where it stands: it works on my own phone and watch, it's open source, and there's no store release yet. Setup on the computer is one command and a scan. Setup on the watch is still too hard, and that's what I'm working on.

I'd like feedback on two things. Does the video make clear what it does? And if you wouldn't use it, what's the reason?

{link}

Music: Favorite by Alexander Nakarada (shortened, volume changed)
https://creatorchords.com
Licensed under Creative Commons Attribution 4.0 International (CC BY 4.0)
https://creativecommons.org/licenses/by/4.0
```

## r/opensource

picture: `6-how-it-works`

Title:

```reddit-title
OpenComs: talk to AI agents on your own computer from a watch or phone (MIT)
```

```reddit
I'm the developer. OpenComs has four parts: an Android app, a Wear OS app, a Node program for your computer, and a relay that passes messages between them. All four are in one MIT licensed repository.

A few choices people here may care about:

- No vendor owns it. Each agent is an adapter, and the message format is written down so other clients can be built.
- The relay can't read messages between phone and computer. It can see when they're sent and how big they are. You can run your own with Docker or on Cloudflare.
- It starts each AI company's own tool, signed in by you, and never asks for your password.
- One exception to the encryption: if you connect an outside agent through the relay's MCP address, the relay handles that text. The README of the relay lists the cases.

The AI models behind it are mostly not open, of course. Support for local ones is written and hasn't been tried properly yet, so if you run Ollama or LM Studio, a bug report would help a lot.

Contributor guide and code: {link}
```

## r/selfhosted, New Project Megathread

no picture

```reddit
**OpenComs** (MIT): talk to AI agents on your own computer from an Android phone or a Wear OS watch.

A Node program runs next to your agents and connects out to a relay, and so does the phone. The relay only holds encrypted messages between the two. You can host it yourself with one Docker container behind HTTPS, or keep everything on your own network with `npx opencoms --local`.

Works today with OpenClaw, Claude, ChatGPT and Grok. Early test version, and I'm the developer. The parts I'd most like tested are the self-hosted relay and the setup guide.

{link}
```

Where the rules come from: [okara.ai](https://okara.ai/blog/subreddits-that-allow-self-promotion), [rankhog.com on r/ClaudeAI](https://rankhog.com/subreddits/claudeai), [threadotter.com on r/WearOS](https://www.threadotter.com/subreddit-rules/wearos).
