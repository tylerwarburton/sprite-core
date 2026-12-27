# 3D kit

Watches, phones and a hand for pictures and videos, as three.js modules. The app is drawn live on their screens.

```js
import * as THREE from 'three';                     // 0.170
import { loadKit, makeWatch, makePhone, makeFinger, studio } from '../kit/kit.js';

await loadKit('../kit/models/');                    // once
studio(scene, renderer);                            // light and reflections; the background stays yours (or transparent)

const watch = makeWatch({ model: 'classic' });      // a THREE.Group, in centimetres, facing +Z, up is +Y
scene.add(watch);
watch.setScreen(ctx => drawWatch(ctx, state));      // 900 x 900 canvas; or an image, or another canvas. Call it for every frame
watch.setDial(angle);                               // radians, clockwise
watch.pressButton(0, 1);                            // button 0 top, 1 middle, 2 bottom; 0 = out, 1 = in

const phone = makePhone({ model: 'slab' });         // the same, with a 1080 x 2340 canvas
const finger = makeFinger();
scene.add(finger);
finger.touch(watch, u, v, lift);                    // u, v from the top left, 0 to 1. lift in cm: 0 touches
finger.turn(watch, angle, lift);                    // on the edge of the dial, at the angle it has turned to
```

`swipe(t)`, `between(a, b, k)` and `strokes(t)` move it the way a person does. The finger leads and the arm follows by itself:

```js
const s = swipe(t);                                 // down, along, off again: about 0.9 seconds
finger.touch(watch, s.u, s.v, s.lift);              // s.moved, 0 to 1, moves the page along
const d = strokes(t, { count: 3, by: .8 });         // push the dial, lift, go back, push again
watch.setDial(d.dial); finger.turn(watch, d.angle, d.lift);
```

`between` is the way back from one swipe to the next. `hand/scene.js` shows all of it in 10 seconds: `node shoot.js hand 1.2 5.3 8.5`. A lift above about 1.4 takes the hand out of the picture past the lower edge.

Nothing keeps time by itself, so the same calls always give the same picture. Logos or letters is a choice of whoever draws the screen.

The hand moves with the device: call `touch` or `turn` after the device for every frame, and its tip stays where it was. `drawWatch` and `drawPhone` of [app-screens](../app-screens/README.md) give back where the buttons are, as `[u, v]`. The phone's status bar comes from the kit (`clock: null` leaves it out).

Options: `makeWatch({ model, metal, band })`, `makePhone({ model, frame, back, clock })`, `makeFinger({ skin, sleeve, size })`. Metals: `silver`, `graphite`, `black`, `gold` or any color. `WATCHES` and `PHONES` list the models.

| Model | What it is | Moves |
|---|---|---|
| `classic` | Rounded square case, ring around the screen | `setDial` turns the ring, three side buttons |
| `slim` | Thin and round | two side buttons, no dial: swipe with `touch` |
| `pebble` | A drop of glass | `setDial` rolls the crown, one side button |
| `slab` | Flat phone | |
| `flip` | Folding phone | `setFold(0)` is open, `setFold(1.5)` a right angle |

`node shoot.js lineup 1 2` shows them all. `finger.turn` works on `classic` and `pebble`.
 `backdrop(color, { floor })` is a colored wall and floor that catches shadows. Without it the background is transparent.

## Try it

`npm install`, then `npm run example`: pictures in `example/out/`. `example/scene.js` is a good start for a film of your own, and `node shoot.js <your folder> <seconds...>` takes pictures of it. Each folder needs `three` 0.170, the same copy as the kit.

## Lifelike stills

`kit.py` makes the same devices in Blender, with real light. Slower (half a minute for a picture), better for posters:

```python
import kit                                   # pip install bpy
kit.studio(1600, 1000, clear=True)           # clear: see-through background. Else kit.backdrop('#FFCA25')
w = kit.classic('screen.png')                # a square picture of the app. Also slim, pebble, phone, flip
w.rotation_euler = (.12, 0, .42)
kit.save('out.png')
```

`python3 all-devices.py` makes one picture of the four shapes with the app's screens from [store/](../store/README.md), `--letters` the same without company logos.

`python3 export.py` turns the devices into `models/` for three.js. Change a shape in `kit.py`, never in the models. `python3 export.py finger` does only the hand.

The hand's shape (`hand.npz`) is from the [MakeHuman](https://static.makehumancommunity.org/oldsite/faq/what_changed_regarding_the_license_in_2020.html) base mesh, which is CC0. Its skin, folds, nails and poses are ours, in `hand.py`.

## Rules

- The devices are our own designs. No maker's name, logo or model name on them or in a caption, and no Apple Watch or iPhone lookalikes.
- The app's agents: real logos in our own pictures. Letters in contests that forbid other companies' logos. Before anything is public, each logo needs its owner's permission.
