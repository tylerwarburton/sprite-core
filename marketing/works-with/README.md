# Works with

One picture with everything OpenComs connects to, grouped by how you connect it. `npm install`, then `node make.js`: 1920 x 1080 and 1080 x 1350 at double size in `out/`, and the same with letters in `out/letters/` for contests that forbid other companies' logos. It needs the free [Inter](https://rsms.me/inter/) font.

[list.json](list.json) is the list to use everywhere (website, press kit, posts). It comes from the code: `packages/bridge/src/adapters/index.ts`, `Vendors.kt` and the voices in the phone app.

- `works: true`: somebody got a real answer, or heard the voice, on a real phone or watch.
- `works: false`: built, but nobody has confirmed a real answer yet. The picture says "In testing". Change it here after the first real answer.
- Under `more`: no logo in [characters/logos](../../characters/logos/logos.json) yet, so only the name.

Not in it: Gemini plans and Microsoft Copilot, which other apps may not use, and API keys for Claude, ChatGPT and Grok, which work like Gemini's.

Before anything is public, each logo needs its owner's permission.
