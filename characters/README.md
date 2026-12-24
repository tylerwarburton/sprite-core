# characters

Agent badges for OpenComs (SPEC.md §5). Every AI shows up under its **own name** in its own colours, with animated
states. There are no invented characters. In the apps a badge shows the vendor's **official logo**
on its own disc, and otherwise our own monogram on the brand colour. See [Logos](#logos). OpenComs is not affiliated with any of these vendors; names are used only to
identify the service you connected.

![lineup](previews/lineup.png)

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

![states](previews/cast.png)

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

```
<id>/character.json   name, vendor, badge colours, behavior prompt, voice, sprite layout (schema/character.schema.json)
<id>/sprites.png      RGBA sheet, 8 columns x 8 rows of 128x128 frames, one row per state
<id>/headshot.png     192x192 round badge: carousel, notification large icon, phone lists
<id>/icon.png         96x96 white disc with the initial cut out, for the notification small icon
```

Rows, in order: `idle` (soft glow), `listening` (rings), `thinking` (spinning arc + dots), `talking` (waveform),
`happy` (glow + sparkles), `sad` (dimmed, red "!": use for errors), `surprised` (pop, plays once), `focused`
(dashed ring: use for working). Each state declares `row`, `frames`, `fps`, `loop`. Suggested status mapping:
received → listening, thinking → thinking, working → focused, done → happy, error → sad; reply playback → talking.

## Voices

`voices/presets.json` holds neutral on-device TTS presets. Players try `voiceId`, then `fallbacks`, then any installed
voice matching `locale` + `gender`, then the engine default, and always apply `rate` and `pitch`. `cloud` is `null`.
No preset imitates a real person or any vendor's own assistant voice.

## Commands

```
python3 tools/generate.py [id...]   # re-render sheets, headshots, icons (needs Pillow)
python3 tools/preview.py [outdir]   # cast.png, lineup.png and an animated watch GIF per agent
node --test test/*.test.js          # validates every badge against the spec
```

## Adding an agent

Add a `Badge` in `tools/generate.py` (name and colours), run it, write `<id>/character.json` (copy one), add the id
and its `fronts` keys to `index.json`, run the tests.
