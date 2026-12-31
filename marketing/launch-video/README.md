# Launch video

The main OpenComs video: 36 seconds, 1920 x 1080, 60 frames a second, with music and a spoken question and answer. It is made with code, so a changed screen, word or time is a small edit and a new render.

The watches, phone and hand come from [`../kit`](../kit), the app on their screens from [`../app-screens`](../app-screens). When the app changes, change it there and render again.

## Script

| Time | On screen | You see |
|---|---|---|
| 0:00 | Your AI agents live on your computer. **You don't.** | A laptop, four agents at work. They jump out of it. |
| 0:03 | **OpenComs.** All your agents, on your wrist. | The agents land in a watch. |
| 0:06 | **Hold. Ask. Let go.** It answers out loud. | A finger holds the watch. You hear the question and the answer. |
| 0:12 | One dial. All your agents. | A finger pushes the ring round: Claude, ChatGPT, Grok, OpenClaw. |
| 0:16 | They can **ask first**. You say yes or no, right on your wrist. | The watch buzzes and shows the email with Deny and Allow. A tap on Allow. |
| 0:21 | They message you when it's **done**. Or when they need an answer. | Messages arrive on a phone, close up, and on the watch. |
| 0:25 | Record **a meeting**. Star the part that matters. | A tap on record, a tap on Highlight. |
| 0:28 | One command. One scan. You're connected. Works with the plans you already pay for. | `npx opencoms`, a QR code, the phone. |
| 0:32 | **OpenComs.** Open source. Android and Wear OS, early test version. `npx opencoms` | Three watches going through the agents. |

`--scene=tap` swaps the scene at 0:25: Answer **in one tap.** OpenClaw asks whether to book a hotel, a tap on Yes, "Booked." Yes and No on the watch are built but not tried on a real watch yet.

Only things the app can do. The email, the calendar and the messages are made up, and the QR code opens nothing.

## Make it

Needs Node 22, Playwright with Chromium, ffmpeg, Python 3 with numpy and scipy, and the fonts [Inter](https://rsms.me/inter/) and JetBrains Mono.

```bash
(cd ../app-screens && npm install) && npm install
./render.sh opencoms-launch.mp4              # with the agents' logos
./render.sh letters.mp4 --cast=letters       # real names, letters instead of logos
./render.sh neutral.mp4 --cast=neutral       # Home, Work, News and Mail agents: no brands at all, for contests
./render.sh tall.mp4 --shape=tall             # upright, 1080 x 1920, for phones
./render.sh no-music.mp4 --track=none         # only the sounds and voices
./render.sh one-tap.mp4 --scene=tap           # "Answer in one tap" in place of the recorder scene
npm run build && node shoot.js still /tmp/look 11.8 31.5    # single pictures, to check a change
```

| To change | Look in |
|---|---|
| When something happens (picture and sound together) | `timeline.json`, in seconds. Scenes start on a bar of the music, which is 2 seconds long |
| Words and movement | `src/film.js`, one block per scene. `by(wide, upright)` holds what differs between the two shapes |
| Which agents, and their colours | `src/agents.js` |
| Example messages and requests | `src/screens.js` |
| Sounds, and how loud the music is when | `audio/music.py` (`--track=none` keeps the sounds and voices and leaves the music out) |
| The music track | `audio/tracks.json`: the file, its speed, and the second its drums come in, which plays with the logo |

## Rights

- The music is ["Favorite" by Alexander Nakarada](https://creatorchords.com/music/favorite/) (`audio/favorite.mp3`, its first 90 seconds). The composer's site gives it under CC BY 4.0: free for any use, ads and contests too, if you name the composer. Put this in the description wherever the video is posted:

  > Music: Favorite by Alexander Nakarada (shortened, volume changed)\
  > https://creatorchords.com\
  > Licensed under Creative Commons Attribution 4.0 International (CC BY 4.0)\
  > https://creativecommons.org/licenses/by/4.0

  The credit has to be in the description from the start: the composer's label scans YouTube, Facebook and Instagram and claims videos without it. For YouTube Shorts and TikTok the composer asks people to pick the track from the platform's own music library ([the terms](https://creatorchords.com/licensing-info/)).

  It was also on freepd.com, a CC0 (public domain) site that closed in 2025, and this file came from [a copy of it](https://github.com/SoundSafari/CC0-1.0-Music). The credit is the safe way to meet both.
- The sounds are made by `audio/music.py`. Nothing is sampled.
- The two voices are [Kokoro](https://huggingface.co/hexgrad/Kokoro-82M) (Apache-2.0), the free voice the phone app offers: `am_michael` asks, `af_heart` answers. They aren't any AI company's own voice.
- The agents' names and logos belong to their companies. `characters/logos/logos.json` says what each allows; several want to be asked before their logo is used in marketing. The version with letters avoids the logos, the neutral one the names too.
- The finished videos are too big for the repository. They are kept with the project's files.
