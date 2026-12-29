# Social posts

Drafts, ready to copy. Nothing here has been posted. The owner posts, or says yes to each post first.

| File | What's in it |
|---|---|
| [short-brags.md](short-brags.md) | 25 one- and two-line posts that fit anywhere |
| [x.md](x.md) | X: launch post, launch thread, feature posts |
| [build-in-public.md](build-in-public.md) | True stories from building it, each in a short and a long version |
| [linkedin.md](linkedin.md) | LinkedIn, and Facebook |
| [reddit.md](reddit.md) | One post per community, with its rules |
| [threads-bluesky-mastodon.md](threads-bluesky-mastodon.md) | Threads, Bluesky, Mastodon |
| [instagram.md](instagram.md) | Instagram: carousels, single pictures, stories |
| [short-video.md](short-video.md) | TikTok, Reels and Shorts: hook, shots, caption |
| [youtube.md](youtube.md) | YouTube titles, descriptions, community posts |
| [launch-sites.md](launch-sites.md) | Hacker News facts, Discord and forums |
| [replies.md](replies.md) | Answers to the comments we expect |

When to post what is decided in the launch plan, not here.

## Before the first post

1. **The link works.** `{link}` stands for one address: the website, or https://github.com/tylerwarburton/OpenComs, whose front page shows OpenComs.
2. **You tried what the post says.** Posts about a feature carry a "Hold until" line if it still has to be seen working on a real phone or watch. Strike the line out once it has.
3. **It sounds like you, and it's true.** The numbers and bugs come from the project's notes. The small scenes (walking back to the desk, the kitchen, the line for coffee) and the reasons you built it are guesses: swap in what really happened. Change any word you wouldn't say. Reddit and Hacker News notice, and Hacker News doesn't allow generated text at all.

## Pictures and videos

| Name in the posts | File |
|---|---|
| `card: ...` | 1080 x 1350, fits every feed. Made by [cards/make.mjs](cards/make.mjs), see below |
| `picture: 1-talk` to `7-setup`, `post-wide`, `post-square` | The scenes with the 3D watch and phone, made in [store/](../store/README.md) |
| `picture: works-with-wide`, `works-with-tall` | Everything OpenComs works with, and what is still in testing |
| `picture: all-devices` | The 3D watches and a phone together, from [kit/](../kit/README.md) |
| `picture: 6-how-it-works` | The drawing of watch, phone, relay and computer |
| `video: launch` | The finished launch video, `opencoms-launch.mp4`, made in [launch-video/](../launch-video/README.md). It shows Allow and the inbox, so hold it until both have worked on your real watch and phone |
| `clip: ...` | A finished short clip, made in [short-videos/](../short-videos/README.md), in wide, square and tall. "effects only" is the version without music, which needs no credit |
| `film: ...` | Something to film on your own wrist. The post says what |

A real wrist beats an animation wherever people can ask "does it work?": Reddit, Hacker News, X replies. The animations fit Instagram, LinkedIn and YouTube.

**Music credit.** The finished videos and clips use music that asks for a credit wherever they're posted. Every post with one of them has these lines in it. On X, Bluesky and Threads they go in the reply right under it.

> Music: Favorite by Alexander Nakarada (shortened, volume changed)\
> https://creatorchords.com\
> Licensed under Creative Commons Attribution 4.0 International (CC BY 4.0)\
> https://creativecommons.org/licenses/by/4.0

- YouTube, Facebook and Instagram: the lines have to be there **when the video goes up**. The composer's label looks for them and claims videos without them.
- TikTok and YouTube Shorts: the composer asks people to add the track from the platform's own music library. Post the version with only the sound effects there, add "Favorite" in the app, and leave the lines out.

Videos you film yourself don't need them, unless you put that music under them.

Always add the picture description (alt text). Each card's text is in [cards/cards.json](cards/cards.json), together with its description.

### Making the cards

```bash
(cd marketing/app-screens && npm install)     # once
node marketing/social/cards/make.mjs out/     # every agent with its own logo
```

The finished cards aren't in this public folder: most logo owners want to say yes before their logo is used in marketing. [logos.json](../../characters/logos/logos.json) records who has. Until then, a card with a logo isn't posted. For contests that forbid other companies' logos, add `--logos letters`.

## House rules

- The name is **OpenComs**, with one m.
- Say it's an early test version for **Android phones and Wear OS watches**. No store release, no iPhone, no Apple Watch.
- Lead with people who own a Wear OS watch and use Claude, ChatGPT or Grok. Then people whose coding agents wait for an OK.
- Name Claude, ChatGPT, Grok and OpenClaw as things it works with. It uses Claude Code, the ChatGPT plan and Grok Build on your computer. It isn't your claude.ai chats, ChatGPT's dots or Grok Bot. Don't tag the companies, and don't hint that they're behind it.
- Don't write "first", "only", "best", user numbers, or a speed figure without what it was measured on.
- Don't write "fully private", "fully encrypted" or "never leaves your computer". The true line: messages between your phone and your computer are encrypted, and the agents run on your computer.
- Don't write that agents "always" ask first. Some can't, and you can switch asking off.
- Working today: Claude, ChatGPT, Codex, Grok, OpenClaw. "In testing": GitHub Copilot (always the full name), Gemini, OpenRouter, Hermes Agent, Ollama, LM Studio. Never list those six without saying so.
- Where logos show and the picture doesn't say it, add if there's room: "Product names and logos belong to their owners. OpenComs is not affiliated with or endorsed by them."
- Leave out until someone has seen them work on real devices: urgent calls, the recorder on the watch.
- Say "open source", not "free": the AI plans cost money. Where a community asks whether it's free to try, say the app costs nothing.
- Don't ask for upvotes, anywhere.
- When filming, cover the setup code, notifications, names and email addresses.

## Check the lengths

```bash
node marketing/social/check.mjs
```

It counts every post against its site's limit and looks for the phrases above. Limits were checked in December 2026.
