# Feature demos

One short video for each feature: this is the screen, the dial turns, this is the next screen, a finger taps a button. The app is drawn live by [app-screens](../app-screens/README.md) on the devices of the [3D kit](../kit/README.md).

| Demo | Shows | Seconds |
|---|---|---|
| `talk` | Hold, ask, let go, the answer | 14 |
| `switch` | One turn of the dial for each agent | 13 |
| `approve` | An agent asks to send an email; read it, allow it | 14 |
| `record` | Record, mark, stop, read it on the phone. Says "Experimental" | 18.5 |
| `update` | One tap on the phone, one on the watch | 16 |
| `setup` | From Get started to a hello on the watch | 29 |
| `messages` | Who left something, tap to hear it | 14 |
| `pictures` | Send a picture, get a table back, then a file, and open it | 25 |
| `modes` | Ask, Auto, Full auto and its warning, on the phone; one request on the watch | 26.4 |
| `voices` | Pick a voice by ear, then hear three agents. Soft notes stand in for the voices | 25.4 |
| `models` | Another model, less thinking, a quick question, and back | 25 |
| `screens` | A screen the agent built: open it, tap a line, turn the dial, send it back. Not tried on a real watch yet, and the agent's "Interactive screens" switch is off at first | 16.5 |

## Make them

Needs Node, ffmpeg and python3 with numpy. The first time: `npm install`, and `npx playwright install chromium` (or set `CHROMIUM` to a browser you have).

```bash
node render.js                         # all of them, into dist/
node render.js talk switch --tall      # two of them, upright, 1080 x 1920
node render.js talk --stills 2,5.5     # only pictures at these seconds, to look at a change quickly
```

`--sound` puts new sound under videos that are already in the folder, in seconds instead of minutes. `--effects` leaves the music out.

`--logos all` (the default) shows every agent's real logo, as the project owner wants. Many owners still have to agree before a video goes public. `letters` shows none, for contests that forbid other companies' marks (Twilio, Nebius), and `cleared` only the allowed ones. `--kit file` tries other devices with the same calls.

## Change them

- The app changed: change its function in `app-screens`, then render again. A button that is gone stops the render, so a finger never taps nothing.
- Words, times, camera: `demos/<name>.js`. Times are seconds. `captions` = [from, to, words, small words]; `moves` = what the finger does; `sounds` = what is heard when.
- `stage.js` holds the camera, finger, words and ending; `steps.js` turning the dial and talking; `sound.py` makes every effect from nothing and puts them over `music.m4a`.
- Music: 34 seconds of "Favorite". Its composer asks for a credit. YouTube, Facebook and Instagram claim a video without one, so have these lines in the description from the start:

  ```
  Music: Favorite by Alexander Nakarada (shortened, volume changed)
  https://creatorchords.com
  Licensed under Creative Commons Attribution 4.0 International (CC BY 4.0)
  https://creativecommons.org/licenses/by/4.0
  ```

  For YouTube Shorts and TikTok the composer asks you to add the track from the platform's own library. Upload a version with only the effects there: `node render.js --tall --effects`.

  Another track: replace the file and set `BEAT` in `sound.py`, the second where its beat starts.
- A new demo: a file in `demos/`, and a line in `player.js`.

Everything on screen is made up. The code on the laptop only looks like a QR code. Videos aren't kept in git.
