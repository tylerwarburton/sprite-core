# The website

Keep it short: big words and pictures, no small text that says the same again.

One page, plain HTML, CSS and JavaScript, no build step. Open `index.html` in a browser. It belongs at https://opencoms.app. Serve `index.html`, `site.css`, `site.js`, `fonts/`, `img/`, `logos/` and `media/`, nothing else.

## Swap things

| What | Where |
|---|---|
| Launch video | `media/launch.mp4` (16:9, up to 4 MB) and its still, `media/launch.webp`. From [`../launch-video`](../launch-video), the version with letters. No video: delete the `<figure>` in `index.html`. |
| Short films behind the play buttons | `media/approve.mp4`, `messages.mp4`, `record.mp4`, `setup.mp4` (9:16, up to 1.5 MB), from [`../feature-demos`](../feature-demos) (`node render.js approve messages record setup --tall --logos cleared`). They load only when someone plays them. |
| Watches | `img/dial-body.webp` and `img/dial-ring.webp` (the big one, its ring turns), `img/slim.webp`, `img/pebble.webp`. `tools/watches.py` draws them with the [3D kit](../kit), and `img/phone.webp`, the phone. |
| Agents on the big watch's dial | `order` in `site.js`. Each needs `face`, `ask`, `say` and `ring` in the list above it, and a `--field-` color for the page in `site.css`. |
| What the watches and phone show | `site.js`. The screens are drawn by the page, so they stay sharp. |
| Agents and sample conversations | the list at the top of `site.js` |
| Tester sign-ups | the `<form>` in `index.html`. It sends to a Google Form, "Test OpenComs early", that only the owner can open. The `entry.` numbers are that form's questions, and a choice has to match its words exactly, so change both together and send one through afterwards. The server's Content-Security-Policy must allow it: `form-action https://docs.google.com`, or the button does nothing. To stop sign-ups, unpublish the form there and delete the section here. Never put the answers in this repository. |
| Real logos or letters | `LOGOS` at the top of `site.js`: `all` (the live site), `cleared` or `letters`. |

`tools/share.mjs` makes the picture shown with a link to the site again. To make a video small enough:

```bash
ffmpeg -i big.mp4 -vf scale=1280:-2 -r 30 -crf 28 -preset slow -pix_fmt yuv420p -c:a aac -b:a 80k -movflags +faststart media/launch.mp4   # short films: scale=540:-2, -crf 27
```

## The videos page

`ads/` is a page of its own, https://opencoms.app/ads/, with every finished video. `ads/#turn-to-set` shows one video by itself and starts it, so each has a link to send. Where the browser won't start sound, it plays muted with a "Tap for sound" button. The page isn't linked from the front page and asks search engines to stay away.

```bash
python3 tools/ads.py <campaign folder>     # the folder with plan/videos.py and masters/; fills ads/media/ and ads/list.json
```

One video's page is the video and three buttons: Download, Copy link, All videos. Keep it that bare. To show a video on another site, frame `ads/embed.html#turn-to-set`: only the video, with one line of music credit under it, starting muted where the other site doesn't allow sound:

```html
<iframe src="https://opencoms.app/ads/embed.html#turn-to-set" width="360" height="666" style="border:0;max-width:100%" allow="autoplay; fullscreen" allowfullscreen></iframe>   <!-- wide videos: 640 by 386 -->
```

The downloaded files carry the music credit in their details. The server has to let other sites frame `ads/embed.html` (and only that page).

Serve `ads/` with the rest. The videos show logos whose owners haven't all said yes, so `ads/media/` and `ads/list.json` are made at publishing time and stay out of this repository. A better video keeps its name and so its link: run the tool again and upload. The list marks each video, so visitors get the new one. After a change to `ads.css` or `ads.js`, raise the `?v=` number in `ads/index.html`.

## Rules for the public site

- The live site shows every agent's logo, by the owner's decision of December 31, 2026. Not every vendor has said yes, so the finished videos, `media/launch.webp` and `img/share.jpg` with those logos stay out of this repository: the ones here have letters, and the ones with logos replace them when the site is uploaded. If a vendor asks for its logo to go, take `logo` out of its line in `site.js` and swap its videos.
- After a change to `site.js`, a video or the share picture, raise their `?v=` numbers in `index.html` and `site.js` (the same for `site.css`), or returning visitors keep the old ones.
- If the address changes, change it in the head of `index.html`, or link previews stay empty.
- If the repository or its branch has moved, change the GitHub links in `index.html`.
- Try the claims again on a real watch, above all Allow and Deny.

`pnpm --filter @opencoms/website test` checks files, links, logos and wording. The fonts are [Archivo](https://github.com/Omnibus-Type/Archivo) for headlines and [Inter](https://rsms.me/inter/), SIL Open Font License 1.1, see `fonts/OFL.txt`. The music in the videos is "Favorite" by Alexander Nakarada, CC BY 4.0: keep its credit in the footer.
