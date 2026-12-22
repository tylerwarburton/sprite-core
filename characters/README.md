# characters

Agent badges for OpenComs (SPEC.md §5). Every AI shows up under its **own name** in its own colours, with animated
states. There are no invented characters. In the apps a badge shows the vendor's **official mark** where
the vendor allows apps to show it, and otherwise our own monogram on the brand colour. See [Logos](#logos). OpenComs is not affiliated with any of these vendors; names are used only to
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

`logos/` holds official marks, unchanged, and `logos/logos.json` records for each one the owner, where the file came
from, the brand rule that allows it, and the disc colour it sits on. `pending` lists every vendor whose mark we may not
show yet and why. `python3 tools/logos.py` turns the marks into `apps/android/protocol/.../BrandMarks.kt` (the apps
draw the SVG path data directly, so phone and watch need no image files); the tests fail if that file is stale or if a
brand has neither a mark nor a pending note.

| Brand | Mark | Status |
|---|---|---|
| GitHub Copilot | GitHub mark | Shown. GitHub allows its logo to say a project integrates with GitHub. |
| Grok | Grok logo | Allowed by xAI's brand rules; file still to be added. |
| OpenRouter | OpenRouter glyph | Allowed by openrouter.ai/brand; file still to be added. |
| ChatGPT, Codex | | Needs OpenAI's written permission. |
| Claude | | Anthropic licenses its logo only for the official "Sign in with Claude" button. |
| Gemini | | Google asks apps to name Gemini in words. |
| OpenClaw, Hermes | | No logo licence published. |

To add a mark once its owner allows it: drop the official SVG in `logos/` unchanged, add it under `marks` with its
`terms` link and remove the brand from `pending`, run `python3 tools/logos.py`, run the tests.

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
