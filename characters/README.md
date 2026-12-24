# characters

Agent badges for OpenComs (SPEC.md §5). Every AI shows up under its **own name** in its own colours, with animated
states. There are no invented characters. In the apps a badge shows the vendor's **official logo**
on its own disc, and otherwise our own monogram on the brand colour. See [Logos](#logos). OpenComs is not affiliated with any of these vendors; names are used only to
identify the service you connected.

| id | Shown as | Vendor | `fronts` keys (index.json) |
|---|---|---|---|
| `claude` | Claude | Anthropic | claude, claude-code |
| `chatgpt` | ChatGPT | OpenAI | openai, chatgpt |
| `codex` | Codex | OpenAI | codex |
| `gemini` | Gemini | Google | gemini |
| `grok` | Grok | xAI | grok |
| `openrouter` | OpenRouter | OpenRouter | openrouter |
| `openclaw` | OpenClaw | OpenClaw | openclaw |
| `hermes` | Hermes | Nous Research | hermes |
| `copilot` | Copilot | Microsoft | copilot |
| `agent` | Agent | (any) | any, computer, custom (the default) |

## Logos

![app badges](previews/badges-app.png)
![watch](previews/badges-watch.png)

`logos/vendor-kits/<vendor>/` holds each company's official logo files exactly as downloaded from its own brand page or
site (zips unpacked), with `SOURCES.txt` listing every URL. `logos/logos.json` picks the file each badge uses, the disc colour behind it
and how it fits, and records the owner, the brand terms and what they say. `python3 tools/logos.py` renders each file
unchanged (Chromium) onto a 256 px round badge face, `logo_<id>.png` in `apps/android/ui`, which both apps use, and writes `BrandMarks.kt` and
`LogoRes.kt` (and `FaceRes.kt` for the watch). The tests fail if anything generated is stale or an agent has neither a logo nor a reason under `none`.

| Badge | File | Vendor's published rules allow it |
|---|---|---|
| Claude | Anthropic's `claude-logo.svg` | No: licensed for the Sign in with Claude button only |
| ChatGPT | OpenAI Blossom, white on black | No: OpenAI asks for written permission |
| Codex | OpenAI Blossom, black on white (Codex has no own icon) | No: as above |
| Gemini | Gemini spark from gemini.google | No: Google prefers the name in text |
| Grok | grok.com site icon (xAI's brand zip has no Grok mark) | Partly: marks may refer to Grok, "exactly as provided" |
| OpenRouter | Grape glyph from the brand zip | Yes |
| OpenClaw | openclaw.ai mascot | No licence published |
| Hermes | Hermes Agent app icon (NousResearch repo) | No licence published |
| GitHub Copilot | GitHub Invertocat, white | Yes, for "integrates with GitHub" |
| ElevenLabs (voices, not an AI) | ElevenLabs symbol, black on white | Not stated: the page has usage rules but no permission for other apps |

The project owner approved showing all of them on Dec 22 2026. `cleared: false` marks need the vendor's OK before a
Play Store listing or marketing use. To change one, edit `logos.json`, run `python3 tools/logos.py` (needs node and
Playwright), run the tests.

## Files per agent

`<id>/character.json` (schema/character.schema.json): name, vendor, accent colour, the moods the AI may use, and `behavior`,
the reply style the bridge adds to every message. The bridge ships these files. The phone and watch draw the badge and its
animated states themselves (`AiBadge.kt` in `apps/android/ui`).

## Commands

```
python3 tools/logos.py              # render the logos and write the Kotlin (needs node and Playwright)
node --test test/*.test.js          # validates every character and logo
```

## Adding an agent

1. Copy a `<id>/character.json` and change it. Add the id and its `fronts` keys to `index.json`.
2. Add the vendor's official mark to `logos/logos.json` (or a reason under `none`) and run `tools/logos.py`.
3. Add its name and colour to `Brands.kt` in `apps/android/protocol`.
4. Run the tests.
