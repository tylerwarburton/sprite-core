# Store pictures

Makes the phone pictures, watch pictures and the wide banner for the store listing from the app's real screens. When the app changes, run it again and the whole set is new.

1. Push a branch. Its build takes the screens (`StorePicturesTest.kt` in the phone and watch apps, with made-up chats, once with the agents' logos and once with letters) and prints them in its log.
2. `npm install`, and once `npx playwright install chromium`. You also need `ffmpeg`, the `gh` command and the free [Inter](https://rsms.me/inter/) font.
3. `node screens.js <CI run id>` takes the screens, `python3 devices.py` puts them on the 3D devices (needs `pip install bpy pillow`, about a minute a picture), and `node make.js` adds the words. The pictures land in `out/logos/`: `phone/`, `watch/` and the banner for the store, `wide/` for contest galleries and posts, and `overview.png` with the store set on one sheet.

Words, colors and which device stands where: `pictures.json`. `"extra": true` keeps a picture out of the store set and makes only its wide version. Chats: the two tests. The devices come from [the 3D kit](../kit/README.md).

**Logos or letters:** the logos are the default. Add `--letters` to `devices.py` and `make.js` for a set without company logos, in `out/letters/`. Use it for contests that forbid other companies' logos, and anywhere an owner hasn't agreed: publishing the logos needs their permission.

## Google Play's rules

From [Google's page](https://support.google.com/googleplay/android-developer/answer/9866151), December 2026.

- **Phone:** 2 to 8 pictures. Ours are 1080 x 1920. Words take up at most a fifth of the picture.
- **Watch:** square, 384 px or more, only the app itself: no words, no watch around it, nothing see-through. So `out/logos/watch` is the plain screens.
- **Banner:** 1024 x 500, no devices in it, and not the app icon again.
- Nowhere: "best", "new", "free", "download now", other companies' logos without their OK, a store's badge.
- Each picture needs a description of at most 140 characters (`alt` in `pictures.json`).

The App Store wants iPhone and Apple Watch screens, so it gets its own set when those apps exist.
