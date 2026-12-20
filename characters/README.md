# characters

The OpenComs starter cast and the character format (SPEC.md §5). Every character is original art, drawn by code in
`tools/generate.py`, so anyone can tweak or add one and re-render.

![lineup](previews/lineup.png)

| id | Name | Fronts (default agent) | Personality | Voice preset |
|---|---|---|---|---|
| `pip` | Pip | any (default) | Warm, encouraging guide for first run | `bright-friendly` |
| `sage` | Sage | claude | Calm, thoughtful, candid sprout | `warm-calm` |
| `spark` | Spark | openai (ChatGPT / Codex) | Quick, upbeat planner with a spark antenna | `quick-upbeat` |
| `jinx` | Jinx | grok | Mischievous cosmic cat, witty but useful | `sly-playful` |
| `atlas` | Atlas | openrouter | Little planet with two moons, knows every route | `steady-guide` |
| `pinch` | Pinch | openclaw | Scrappy crab who grabs tasks with both claws | `scrappy-doer` |

Any character can front any agent; `fronts` is only the default pairing (`index.json` → `fronts`).

![cast](previews/cast.png)

## Files per character

```
<id>/character.json   metadata, behavior prompt, voice, sprite layout (schema: schema/character.schema.json)
<id>/sprites.png      RGBA sheet, 8 columns x 8 rows of 128x128 frames, one row per emotion (~300 KB)
<id>/headshot.png     192x192 on the accent disc: carousel, notifications' large icon, phone inbox
<id>/icon.png         96x96 white silhouette for Android notification small icons
```

Rows, in order: `idle, listening, thinking, talking, happy, sad, surprised, focused`. Each row declares its own
`fps` and `loop` (`surprised` plays once then holds the last frame). Frames are drawn on a transparent background,
centred with headroom for effects, so they sit on a round black watch face at any size. Suggested mapping from
protocol `status` to emotion: received → `listening`, thinking → `thinking`, working → `focused`, done → `happy`,
error → `sad`; reply playback uses `talking` plus each segment's `emotion`.

## Voices

`voices/presets.json` holds on-device TTS presets. `voiceId` is the preferred Google TTS voice; players try
`fallbacks`, then any installed voice matching `locale` + `gender`, then the engine default, and always apply
`rate` and `pitch`, which is what keeps a character recognisable on Samsung TTS too. `cloud` is `null` for the whole
cast: a user can opt into a cloud voice later. No preset imitates a real person or any official assistant voice.

## Commands

```
python3 tools/generate.py [id...]   # re-render sheets, headshots, icons (needs Pillow)
python3 tools/preview.py [outdir]   # cast.png, lineup.png and an animated watch GIF per character
node --test test/*.test.js          # validates every character against the spec
```

## Adding a character

Add a `Design` entry in `tools/generate.py` (colours, body shape, accessory functions), run the generator, write
`<id>/character.json` (copy one, pick a voice preset), add the id to `index.json`, run the tests.
