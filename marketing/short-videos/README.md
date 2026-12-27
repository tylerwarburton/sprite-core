# Short videos

Seven clips of 6 to 9 seconds for social posts. One idea each, in three shapes: wide (1920 x 1080), square (1080 x 1080) and tall (1080 x 1920, clear of the parts that TikTok, Reels and Shorts cover). The finished videos are too big for the repository, so they are made from this folder.

| Video | Seconds | What happens | Words |
|---|---|---|---|
| `dial` | 8 | A finger turns the dial. Each click brings another agent and its colour. | Turn the dial. / Grok, Gemini, OpenClaw… / One watch. All your agents. |
| `talk` | 9 | Hold, ask about today's calendar, let go, hear the answer. | Hold. Ask. Let go. / No typing. No phone in hand. |
| `allow` | 8 | The watch buzzes: an agent wants to send an email. One tap on Allow. | Your agent wants to send an email. / It asks first. / You say yes. It gets sent. |
| `inbox` | 9 | A big job goes in, the sky goes from day to night, the answer arrives. | Give it a big job. / Go live your life. / It messages you when it's done. |
| `record` | 8 | Tap to record, tap to mark a moment. The closing card says that the recorder is experimental. | Tap. It's recording. / Tap to mark the good part. / Phone stays in your pocket. |
| `setup` | 8 | The command, the code, the scan, connected. | One command. One scan. You're connected. |
| `spin` | 6 | A loop. The watch spins and comes back with the next agent. | The agents' names |

## Make them

Needs Node 22, Python 3 with numpy, ffmpeg, the Inter Display font, and Playwright with Chromium (`npm install -g playwright && npx playwright install chromium`).

```bash
npm install && (cd ../app-screens && npm install)
npm run still -- dial tall 1,2.5,4            # pictures at those seconds, in out/stills/
npm run video -- all wide,square,tall         # every video, in out/
npm run video -- all wide,square,tall --letters
```

To change only the music, `npm run sound -- all wide,square,tall --track song.mp3 --from 12.5` puts a track, from its second 12.5, under the finished videos in `out/`. The sound effects stay, and the pictures aren't drawn again. Run it once more with `--letters`. The finished videos use "Favorite" with `--from 26.125`. `spin` is a loop: start it on a beat of a track at 120 beats a minute, so the end meets the start. Keep the track's license next to where you got it, not in this folder.

Put this credit in the description from the start wherever one of the finished videos is posted. YouTube, Facebook and Instagram claim the video without it.

```text
Music: Favorite by Alexander Nakarada (shortened, volume changed)
https://creatorchords.com
Licensed under Creative Commons Attribution 4.0 International (CC BY 4.0)
https://creativecommons.org/licenses/by/4.0
```

For YouTube Shorts and TikTok, the composer asks you to add the track from the platform's own music library. `npm run sound -- all tall --track none` makes versions with only the sound effects for that (`-effects-only.mp4`).

They run at 60 frames a second and take about a minute each to make. `--fps 30` is quicker.

`--letters` shows letters instead of the agents' logos. Use it wherever other companies' logos aren't allowed, such as the Twilio and Nebius contests. Ask before posting the version with logos: most of their owners want to be asked first (`characters/logos/logos.json`).

## Change them

- `src/films/`: one file per video. A video is a function of the time, and lists its own sounds.
- `src/stage.js`: the three shapes, moving words, backgrounds, closing card.
- `src/devices.js`: puts the watch, phone and finger from `../kit` in the picture.
- `src/laptop.js`: the laptop of the setup video, which the kit doesn't have.
- `src/screens.js`: which moments of the app are shown. The app itself is drawn by `../app-screens`.
- `music.py`: makes the music and sounds from nothing, so there is no license to clear.

Show only what the app does today, and leave out "first" and "only". What we may claim is in `../README.md`. Nothing here gets posted without the owner's yes.
