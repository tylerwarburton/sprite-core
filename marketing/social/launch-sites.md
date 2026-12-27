# Hacker News, Product Hunt, Discord and forums

## Hacker News

**Write this one yourself.** The [guidelines](https://news.ycombinator.com/newsguidelines.html) forbid generated and AI-edited text in posts and comments, so there's no draft here on purpose, only facts to write from.

[Show HN](https://news.ycombinator.com/showhn.html) needs something people can try, ideally without signing up. A page to look at doesn't count. Link to the repository, and be around for the comments. Don't ask anyone to vote or comment. New features and new versions usually don't count as a second Show HN, so wait until installing on the watch is easy.

Title, starting with "Show HN:", plain, no exclamation mark: the name and what it does.

Answer these in your own words, in three short paragraphs:

- What made you want it? One real moment.
- How does it work? Facts: a Node program starts each vendor's own command line tool, signed in as the user. It and the phone connect outwards to a relay. X25519 and XChaCha20-Poly1305 between phone and computer. The watch goes through the phone.
- What's hard or unsolved? Facts: Codex went from 34 to 4.4 seconds on a simple question (one test, one computer). Grok's tool can't ask for permission, so it can't change anything until you allow it. The relay sees text only from outside agents that connect to its MCP address.
- What's missing? Facts: Android and Wear OS only, the computer has to be on, the watch install needs adb, tested on Galaxy watches.

## Product Hunt

The name, tagline and description are in `marketing/launch/`.

## Discord and forums

For a project channel where sharing is welcome. Say it's yours, once per server.

```discord
Hi! I'm building OpenComs, an open source app to talk to your agents from an Android phone or a Wear OS watch. You run `npx opencoms` next to your agent, scan a code, and it's on your phone. It works with OpenClaw, Claude, ChatGPT and Grok. It's early, and I'd love to know what breaks for you: {link}
```
