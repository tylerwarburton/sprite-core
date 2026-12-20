# characters

Agent badges for OpenComs (SPEC.md §5). Every AI shows up under its **own name** in its own colours, with animated
states. There are no invented characters. Badges are drawn by code (`tools/generate.py`): a colour disc with the
product name, no vendor logos or marks. OpenComs is not affiliated with any of these vendors; names are used only to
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
