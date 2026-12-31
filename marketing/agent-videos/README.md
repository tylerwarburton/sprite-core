# A video for each agent

One 20 second story per agent, on the watch and the phone, in that agent's colour. Two shapes: tall (1080 x 1920, for Shorts, TikTok and Reels) and wide (1920 x 1080). `square` works too. The finished videos are too big for the repository.

| Video | What happens | On the plan slide |
|---|---|---|
| `claude` | "Sort my Downloads folder." Claude shows the command it wants to run, one tap on Allow, done. | Pro, Max or Team, through Claude Code |
| `chatgpt` | Hands full in the kitchen: a short answer on the watch, one tap, the whole recipe on the phone. | Plus or Pro |
| `grok` | Two questions about the Moon, one after the other, answered out loud. | X, SuperGrok or Cursor |
| `openclaw` | OpenClaw writes first, with a question about a backup. One tap on Yes. | Your computer or your server |
| `codex` | "Fix the failing login test." The watch shows the step it is on and a Stop button. The person walks off, and the watch buzzes when it's done. | Plus or Pro, through Codex |

**Held:** OpenCode, Kimi Code, Hermes Agent, Ollama and LM Studio haven't answered from a real account or install yet. Their 16 second story is ready in `src/films/held.js`, and `all` leaves them out. Make one after its first real answer. OpenCode, Kimi Code, Ollama and LM Studio also need a logo in `characters/logos/` first.

## Make them

Needs Node 22, Python 3 with numpy, ffmpeg, the Inter Display font, and Playwright with Chromium.

```bash
npm install && (cd ../app-screens && npm install)
npm run still -- claude tall 1,4,9.5                              # pictures at those seconds, in out/stills/
npm run video -- all tall,wide --track favorite.mp3               # every video, in out/
npm run sound -- all tall,wide --track favorite.mp3               # only new sound under them
```

About a minute and a half each on four cores. Every video also comes as `-effects.mp4`: voices and sound effects without music, for YouTube Shorts and TikTok, where the track is added from the platform's own library. `--letters` leaves the logos out. The music's credit line is in [short-videos/README.md](../short-videos/README.md).

## Change them

- `src/films/`: one file per agent, with its words, moments and sounds.
- `src/story.js`: what they share, such as a question and its answer, or where the watch and phone stand.
- `src/devices.js`: the watch, phone and hand from `../kit`, with the app drawn by `../app-screens`.
- `voices/`: spoken lines, made with [Kokoro](https://huggingface.co/hexgrad/Kokoro-82M) (Apache-2.0), the app's free voice: `am_michael` asks, `af_heart` answers. No AI company's own voice.
- `sound.py`: puts voices, effects and music together. The music steps back while someone speaks.

## Rules

What we may claim is in [../README.md](../README.md). Each closing card says who didn't make this and that waiting times are shortened. All questions and answers are made up. Ask each logo's owner before posting, and the project's owner before anything goes out.
