# Articles

Four drafts for a blog, DEV or Medium. **Nothing here is published, and nothing goes out without Tyler's yes.**

| Article | For | Before it goes out |
|---|---|---|
| [Your AI agents belong on your wrist](agents-on-your-wrist.md) | Anyone who uses AI agents | Deny and Allow (on one screen since app 0.1.900) were tried once each on a real wrist. Tyler may fill in the marked opening. |
| [One app, many AI agents](many-agents-one-app.md) | Developers | Tyler's yes |
| [How a relay can deliver your agent's messages without reading them](encrypted-relay.md) | Developers, security readers | Tyler is fine with naming the limits. People had time to update to `opencoms` 0.1.18 and app 0.1.900, both out since December 27, because the article describes a gap that older versions still have. |
| [Put Claude, ChatGPT or Grok on your Wear OS watch](getting-started.md) | People who want to try it | Follow it once from start to finish on a clean phone and computer |

## Where each one may go

Rules read on December 26, 2026. Read them again before posting.

- **Your own blog:** all four, as they are.
- **Medium:** all four. AI help must be named [within the first two paragraphs](https://help.medium.com/hc/en-us/articles/22576852947223-Artificial-Intelligence-AI-content-policy), which the Medium version does. No paywall.
- **DEV:** AI help must be named, which the last line does. DEV [doesn't want articles that promote a business](https://dev.to/devteam/guidelines-for-ai-assisted-articles-on-dev-17n6), so the relay and "One app, many AI agents" articles fit best.
- **Hacker News:** the [guidelines](https://news.ycombinator.com/newsguidelines.html) say "Please don't put generated text in HN posts." Tyler has to write the post and every comment by hand, and ask nobody for votes. Linking an AI-drafted article is a risk too: link the repository instead.

## How to post

- `node make-posts.mjs <article.md> <commit> <folder>` makes a version to paste for Medium (`.medium.html`) and one for DEV (`.dev.md`), with full addresses for pictures and links. The commit is one that is on GitHub and has the pictures.
- **Medium:** open the `.medium.html` in a browser, select all, copy, and paste into a new story. If a picture doesn't come along, upload it from `images/`, the GIFs too (Medium takes up to 25 MB) and write under it that it was made with the help of AI.
- **DEV:** paste the whole `.dev.md` into the editor. `published: false` keeps it a draft. If Medium has it first, add `canonical_url: <the Medium address>` at the top.
- **Videos:** neither site takes a video file. Both play GIFs, which is why the moving pictures are GIFs, and both show a YouTube video: paste its link on a line of its own in Medium, or `{% embed <link> %}` in DEV.
- The links go to this repository's current address. Change them if it moves.
- The status, version and limits are from December 27, 2026. Check them on the day.

The pictures show the app's screens with made-up messages. `make-pictures.mjs` draws them, also the moving ones. No company's logo is in them, because most owners have to agree before one goes public. `--logos all` draws the same with logos.

## How they are written

Read each one aloud before it goes out, and cut what you wouldn't say to a colleague. What we look for:

- The first three sentences say who it's for and what they get. No warm-up.
- Real things from the code, a test or a number, instead of praise.
- No "it's not X, it's Y", no one-line moral at the end of a section, no lists of three for the rhythm, no bold on every other phrase.
- Headings and pictures alone should tell the story, because many people only skim.

From [How to write blog posts that developers read](https://refactoringenglish.com/excerpts/write-blog-posts-developers-read/) and the [humanizer](https://github.com/blader/humanizer) list, which builds on Wikipedia's "Signs of AI writing".
