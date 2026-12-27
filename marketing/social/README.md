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

1. **The link works.** `{link}` stands for one address: the website, or the repository once its front page shows OpenComs. Today the `main` branch shows an older project, so don't send anyone there yet.
2. **You tried what the post says.** Posts about a feature carry a "Hold until" line if it still has to be seen working on a real phone or watch. Strike the line out once it has.
3. **It sounds like you, and it's true.** The numbers and bugs come from the project's notes. The small scenes (walking back to the desk, the kitchen, the line for coffee) and the reasons you built it are guesses: swap in what really happened. Change any word you wouldn't say. Reddit and Hacker News notice, and Hacker News doesn't allow generated text at all.

## Pictures and videos

| Name in the posts | File |
|---|---|
| `card: ...` | [cards/](cards/), 1080 x 1350, fits every feed |
| `picture: ...` | The marketing pictures `1-hero` to `6-how-it-works`, `social-wide`, `social-square` |
| `video: tour` | The 28-second animated video (1920 x 1080). Use the launch video instead once it's finished |
| `film: ...` | Something to film on your own wrist. The post says what |

A real wrist beats an animation wherever people can ask "does it work?": Reddit, Hacker News, X replies. The animations fit Instagram, LinkedIn and YouTube.

Always add the picture description (alt text). Each card's text is in [cards/cards.json](cards/cards.json), together with its description.

## House rules

- The name is **OpenComs**, with one m.
- Say it's an early test version for **Android phones and Wear OS watches**. No store release, no iPhone, no Apple Watch.
- Lead with people who own a Wear OS watch and use Claude, ChatGPT or Grok. Then people whose coding agents wait for an OK.
- Name Claude, ChatGPT, Grok and OpenClaw as things it works with. It uses Claude Code, the ChatGPT plan and Grok Build on your computer. It isn't your claude.ai chats, ChatGPT's dots or Grok Bot. Don't tag the companies or use their logos, and don't hint that they're behind it.
- Don't write "first", "only", "best", user numbers, or a speed figure without what it was measured on.
- Don't write "fully private", "fully encrypted" or "never leaves your computer". The true line: messages between your phone and your computer are encrypted, and the agents run on your computer.
- Don't write that agents "always" ask first. Some can't, and you can switch asking off.
- Leave out until someone has seen them work on real devices: urgent calls, the recorder on the watch, GitHub Copilot, Hermes, Ollama, LM Studio.
- Say "open source", not "free": the AI plans cost money. Where a community asks whether it's free to try, say the app costs nothing.
- Don't ask for upvotes, anywhere.
- When filming, cover the setup code, notifications, names and email addresses.

## Check the lengths

```bash
node marketing/social/check.mjs
```

It counts every post against its site's limit and looks for the phrases above. Limits were checked in December 2026.
