# The website

One page, plain HTML, CSS and JavaScript, no build step. Open `index.html` in a browser. It isn't online yet: the owner decides when and where.

## Swap things

| What | Where |
|---|---|
| Launch video | `media/launch.mp4` (16:9, up to 4 MB) and its still, `media/launch.webp`. From [`../launch-video`](../launch-video), the version with letters. No video: delete the `<figure>` in `index.html`. |
| Short films behind the play buttons | `media/approve.mp4`, `messages.mp4`, `record.mp4`, `setup.mp4` (9:16, up to 1.5 MB), from [`../feature-demos`](../feature-demos) (`node render.js approve messages record setup --tall`). They load only when someone plays them. |
| Watches | `img/dial-body.webp` and `img/dial-ring.webp` (the big one, its ring turns), `img/slim.webp`, `img/pebble.webp`. `tools/watches.py` draws them with the [3D kit](../kit). |
| What the watches and phone show | `site.js`. The screens are drawn by the page, so they stay sharp. |
| Agents and sample conversations | the list at the top of `site.js` |
| Real logos or letters | `LOGOS` at the top of `site.js`: `cleared` (the default), `all` or `letters`. Ollama, LM Studio and Kokoro have no official logo file here, so a line of text names them. |

`tools/share.mjs` makes the picture shown with a link to the site again. To make a video small enough:

```bash
ffmpeg -i big.mp4 -vf scale=1280:-2 -r 30 -crf 28 -preset slow -pix_fmt yuv420p -c:a aac -b:a 80k -movflags +faststart media/launch.mp4   # short films: scale=540:-2, -crf 27
```

## Before it goes online

- Leave `LOGOS` on `cleared`. The version with every logo, videos included, is a private preview and stays out of this repository until the logo owners agree. When a vendor says yes, set `cleared: true` in `characters/logos/logos.json`, add `ok:1` to its line in `site.js`, make its videos again, and run `tools/share.mjs` for a new preview picture.
- Put the site's full address in front of `img/share.jpg` in `index.html`, or link previews stay empty.
- If the repository or its branch has moved, change the GitHub links in `index.html`.
- Try the claims again on a real watch, above all Allow and Deny.

`pnpm --filter @opencoms/website test` checks files, links, logos and wording. The font is [Inter](https://rsms.me/inter/), SIL Open Font License 1.1, see `fonts/OFL.txt`. The music in the videos is "Favorite" by Alexander Nakarada, CC BY 4.0: keep its credit in the footer.
