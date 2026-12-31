# The app's screens, drawn live

The watch and phone app as plain functions: a state goes in, a picture comes out on a canvas. No screenshots, so words can appear, pages slide, lists scroll and buttons light up. The same state always gives the same picture. Sizes, colours and words come from the Kotlin files named above each function. When the app changes, change that function.

```js
import { loadScreens } from '../app-screens/lib.js';
import { drawWatch } from '../app-screens/watch.js';
import { drawPhone } from '../app-screens/phone.js';

await loadScreens({ root: '/' });          // where the repository's root is served; needs fonts.css on the page
const spots = drawWatch(ctx, state, { logos: 'all' });   // a square canvas
drawPhone(ctx, state, { logos: 'letters' });                // 360 x 780, such as 1080 x 2340. The top 34 of 780 is for the status bar
```

`logos` says whose logo is shown. Agents without one get letters.

- `'cleared'` (the default): only logos whose owners allow it (`cleared` in `characters/logos/logos.json`). For anything public.
- `'letters'`: none. For the contests that forbid other companies' marks (Twilio, Nebius) and for store pictures.
- `'all'`: every logo. For drafts the project owner looks at, until the owners said yes.

Keep logos flat on the screen: don't tilt, animate or recolour one by itself. Moving the whole device is fine.

Both return where things to tap are, as `{ allow: [u, v] }` with 0 to 1 from the top left. That's what a finger needs. `press: { allow: 1 }` in any state lights a button up. `t` is the time in seconds, for what moves by itself.

Fonts: put `<meta charset="utf-8">` and `fonts.css` on the page, and run `npm install` here once.

## Watch

Agents: `claude chatgpt codex gemini grok copilot openrouter openclaw hermes ollama lmstudio`, or `{ kind: 'openclaw', name: 'Mail' }`.

| State | Shows |
|---|---|
| `{ pages: [...], page: 0.4 }` | The pages you turn through with the dial. Between two numbers it slides |
| page `{ agent: 'claude' }` | Its logo, "Hold to talk to Claude" |
| `… listening: true, level: 0.5` | Holding: the ring follows your voice. `released: true` = let go, `byButton: true` = started with a side button |
| `… stage: 'you', said, saidShown: 12` | Your words, the first 12 characters. Without `listening`: sent, and thinking |
| `… stage: 'wait'` | Thinking, without words yet |
| `… stage: 'reply', reply, scroll, more, phone` | The answer. `scroll` 0 to 1 |
| `… from: 'logo', k: 0.5` | Halfway from one stage to the next. It takes 0.35 s in the app |
| page `{ type: 'recorder' }`, `{ type: 'settings', version, offer, busy }` | |
| page `{ type: 'messages', from: [{ agent, count, shown }] }` | The first page while messages wait. |
| `… stage: 'reply', choices: ['Yes', 'No'], later: true` | Up to two answers to tap (`yes`, `no`), and Later (`later`) |
| `… stage: 'you' or 'wait', job: { done, total, time }` | A job that takes long: the step it is on, a ring around the edge, Stop (`stop`) |
| `… open: 'Dinner'` | The answer came with a screen to fill in: one button with its name (`open`) |
| `… screen: { turn: { label, value, under, n, lit, done } }` | One value under the dial, with `less`, `more` and `set` |
| `… screen: { title, parts, buttons, scroll, shown }` | The page an agent built. A part is `{ label, value }` (`value0`, …), `{ tick, on }` (`tick0`, …) or `{ label, percent }`. The first button is `send` |
| `count`, `replied: { agent, shown }`, `volume: 0.6` | On top of a page |
| `ask: { from, title, to, about, text, scroll, shown }` | A request, with `allow` and `deny` always in place. A long one ends in "Read all" (`read`); with `scroll` above 0, or `reading: true`, all of it moves behind the buttons. `agent` = whose logo, if not the page's. `badge: false` leaves it out |
| `recording: { seconds, marks, paused, stopping, dim }` | The recording screen |
| `asleep: { agent, note }` | The wrist is turned away |

## Phone

`{ screen, … }`, and `from: { screen, … }, k: 0.5` for the change from another screen (0.22 s in the app).

`welcome`, `pick` (`picked: { claude: 1 }`), `first`, `connect`, `command`, `scan` (`busy`), `scanner` (`camera(ctx, w, h)` draws what it sees, `found`), `linking` (`title`), `connected`, `mode`, `watch` (`watch`: its name, `sent`), `home` (`chat`, `typing`, `ask`), `settings` (`agents`, `scroll`), `agent` (`model`, `thinking`, `mode`, `confirm`), `tune` (`list`, `on`), `voice` (`voices`), `voicePick` (`with`, `voices`, `on`, `scroll`), `document` (`name`, `title`, `list`), `inbox` (`days`), `updates` (`parts`, `button`, `loading`), `recorder` (`list`), `recording` (`lines`). The fields are above each function in `phone.js`. A chat message can carry `screen: { parts, buttons }`, the page an agent built: parts are `{ title }`, `{ label, value, slide }`, `{ label, pick: [...], on }`, `{ tick, on }` and `{ label, percent }`. `shown` 0 to 1 lets a row or bubble appear.

It follows the new look of pull request 150, and the chat's top row of `HomeTop.kt` and `AgentPicker.kt`: the menu, then the agents, with the chosen one's name.

## Sample words

Everything on screen is made up, and no name belongs to a real agent or person: "What's left on my calendar today?", "Two things left today: a dentist visit at 3, and dinner with Sam at 7.", an email to sam@example.com about Saturday's drive.
